package org.iurl.litegallery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** IO only, API 30+. There is deliberately no delete or direct-write fallback. */
internal class MediaTrashExecutor(context: Context) {
    private val app = context.applicationContext
    private val db = MediaIndexDatabase.getInstance(app)
    private val index = MediaIndexRepository(app, db)
    private val journal = MediaChangeCoordinator(db)

    class Session(
        val original: MediaIndexRepository.MediaStoreCheckpoint,
        val published: Long,
        var favorites: Long,
        var generation: Long = original.generation
    )

    class Request(val batch: TrashBatch, val sender: IntentSender)

    data class Outcome(
        val moved: Int,
        val unchanged: Int,
        val unknown: Int,
        val remaining: Int,
        val nextGeneration: Long? = null
    )

    /** The first pass is read-only. A single unverified row invalidates the confirmation. */
    suspend fun inspect(state: MediaSelection, progress: suspend (Int) -> Unit): Session {
        val scope = state.scope
        val stamp = index.readMediaStoreCheckpoint()
        require(state.count > 0 && !scope.access.mustRefresh && stamp.reusable &&
            stamp.version?.startsWith("${scope.access.name}:external_primary=") == true)
        val session = Session(stamp, scope.publishedRevision, scope.favoriteRevision ?: db.favoriteRevision.get())
        checkCurrent(session)
        var count = 0
        state.forEachBatch(LIMIT) { rows ->
            currentCoroutineContext().ensureActive()
            verify(rows)
            count += rows.size
            progress(count)
        }
        checkCurrent(session)
        check(count == state.count)
        return session
    }

    // Keep the original index fixed, even after earlier batches have moved into the trash.
    // The owning screen defers its normal resume sync until the last request settles.
    private suspend fun checkCurrent(session: Session) {
        val stamp = session.original
        val stored = checkNotNull(db.mediaIndexDao().getSyncState(stamp.volumeName))
        val current = index.readMediaStoreCheckpoint()
        check(stored.version == stamp.version && stored.generation == stamp.generation)
        check(current == stamp.copy(generation = session.generation))
        check(session.published == index.publishedRevision && session.favorites == db.favoriteRevision.get())
    }

    private suspend fun verify(rows: List<MediaItemSkeleton>): List<MediaIndexEntity> {
        require(rows.size in 1..LIMIT)
        val byPath = db.mediaIndexDao().findByPaths(rows.map { it.path }).associateBy { it.path }
        val entries = rows.map { row ->
            check(row.id > 0 && row.path.startsWith('/') && row.size > 0 && row.dateModified > 0 && !row.isRemote)
            checkNotNull(byPath[row.path]).also {
                check(it.generationAdded > 0 && it.toMediaItemSkeleton() == row)
            }
        }
        check(BatchActionRunner.verifyPrimary(app.contentResolver, entries).size == rows.size)
        return entries
    }

    /** Called in a non-cancellable Prepare -> Launch section. An unlaunched request is rolled back. */
    suspend fun prepare(
        session: Session, state: MediaSelection, rows: List<MediaItemSkeleton>, previous: Int
    ): Request = FavoriteEdits.writer.withLock {
        checkCurrent(session)
        val version = checkNotNull(session.original.version).substringAfter("external_primary=")
        val keys = verify(rows).map {
            FavoriteIdentity(MediaStore.VOLUME_EXTERNAL_PRIMARY, version, it.mediaType, it.mediaStoreId,
                it.generationAdded, it.sizeBytes, it.dateModifiedMs)
        }
        val batch = TrashBatch(UUID.randomUUID().toString(), keys, state.scope.access,
            session.generation, state.count, previous)
        val uris = keys.map { ContentUris.withAppendedId(collection(it.mediaType), it.mediaStoreId) }
        val sender = MediaStore.createTrashRequest(app.contentResolver, uris, true).intentSender
        checkCurrent(session)
        val tracked = journal.prepareTrashBatch(batch.request, keys, state.scope.albumId)
        if (tracked) session.favorites++
        try {
            checkCurrent(session)
            Request(batch, sender)
        } catch (e: Exception) {
            if (tracked) abandon(batch)
            throw e
        }
    }

    /** Use only if the request was never handed to Android. */
    suspend fun abandon(batch: TrashBatch) {
        journal.settleTrashBatch(batch.request, batch.keys.associateWith { false })
    }

    /** Even RESULT_OK is only a signal to query. A denied second batch must never issue a third. */
    suspend fun settle(batch: TrashBatch, approved: Boolean, session: Session?): Outcome {
        val stamp = index.readMediaStoreCheckpoint()
        check(stamp.reusable && stamp.version == batch.source)
        val more = approved && session != null && batch.previous + batch.keys.size < batch.total
        val stable = more && awaitStableGeneration(stamp)
        val observed = readBack(batch)
        val after = index.readMediaStoreCheckpoint()
        check(after.reusable && after.version == batch.source)
        FavoriteEdits.writer.withLock {
            if (journal.settleTrashBatch(batch.request, observed.mapValues { it.value.trashed })) {
                if (session != null) session.favorites++
            }
        }
        // A provider that cannot return a delta must not prevent settlement of this batch.
        val verified = stable && observed.size == batch.keys.size && observed.values.all { it.trashed } &&
            try {
                onlyRequestedChanges(batch) && index.readMediaStoreCheckpoint() == after
            } catch (_: RuntimeException) {
                false
            }
        val outcome = summarize(batch, approved, observed, after.generation, verified)
        if (BuildConfig.DEBUG) android.util.Log.d("BatchTrash", "approved=$approved result=$outcome " +
            "delta=${after.generation - batch.generation}")
        if (outcome.nextGeneration != null && session != null) session.generation = outcome.nextGeneration
        return outcome
    }

    // MediaProvider may commit the move, return RESULT_OK and then publish several more
    // generations while it rescans the same files. Only wait between confirmed batches.
    private suspend fun awaitStableGeneration(start: MediaIndexRepository.MediaStoreCheckpoint): Boolean {
        var previous = start
        var quiet = 0
        repeat(12) {
            delay(150)
            val next = index.readMediaStoreCheckpoint()
            if (!next.reusable || next.version != start.version) return false
            quiet = if (next == previous) quiet + 1 else 0
            if (quiet >= 2) return true
            previous = next
        }
        return false
    }

    /** Check the provider delta, including pending and trashed files. Never enumerate the library. */
    private fun onlyRequestedChanges(batch: TrashBatch): Boolean {
        val remaining = batch.keys.associateBy { it.mediaStoreId }.toMutableMap()
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, MediaColumns.GENERATION_MODIFIED + " > ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(batch.generation.toString()))
            putInt(ContentResolver.QUERY_ARG_LIMIT, batch.keys.size + 1)
        }
        val columns = arrayOf(MediaColumns._ID, MediaColumns.GENERATION_ADDED, MediaColumns.IS_TRASHED)
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val cursor = app.contentResolver.query(files, columns, args, null) ?: return false
        cursor.use {
            while (it.moveToNext()) {
                val key = remaining.remove(it.getLong(0)) ?: return false
                if (it.getLong(1) != key.generationAdded || it.getInt(2) != 1) return false
            }
        }
        return remaining.isEmpty()
    }

    data class Observed(val trashed: Boolean, val modified: Long)

    /** Include trashed rows and verify the original key. The path itself changes in the trash. */
    private fun readBack(batch: TrashBatch): Map<FavoriteIdentity, Observed> {
        val result = HashMap<FavoriteIdentity, Observed>()
        for ((type, items) in batch.keys.groupBy { it.mediaType }) {
            val expected = items.associateBy { it.mediaStoreId }
            val ids = expected.keys.map(Long::toString).toTypedArray()
            val args = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                    MediaColumns._ID + " IN (" + ids.joinToString(",") { "?" } + ")")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, ids)
            }
            val columns = arrayOf(MediaColumns._ID, MediaColumns.VOLUME_NAME, MediaColumns.GENERATION_ADDED,
                MediaColumns.SIZE, MediaColumns.DATE_MODIFIED, MediaColumns.IS_TRASHED, MediaColumns.GENERATION_MODIFIED)
            checkNotNull(app.contentResolver.query(collection(type), columns, args, null)).use { cursor ->
                while (cursor.moveToNext()) {
                    if (columns.indices.any(cursor::isNull)) continue
                    val key = expected[cursor.getLong(0)] ?: continue
                    if (cursor.getString(1) != key.volumeName || cursor.getLong(2) != key.generationAdded ||
                        cursor.getLong(3) != key.sizeBytes || cursor.getLong(4) * 1000L != key.dateModifiedMs) continue
                    check(result.put(key, Observed(cursor.getInt(5) == 1, cursor.getLong(6))) == null)
                }
            }
        }
        return result
    }

    companion object {
        const val LIMIT = 100

        private fun collection(type: String) = if (type == MEDIA_INDEX_TYPE_VIDEO) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        fun summarize(
            batch: TrashBatch, approved: Boolean, observed: Map<FavoriteIdentity, Observed>,
            generation: Long, onlyRequestedChanges: Boolean
        ): Outcome {
            val rows = batch.keys.mapNotNull(observed::get)
            val moved = rows.count { it.trashed }
            val remaining = batch.total - batch.previous - batch.keys.size
            val attributed = onlyRequestedChanges && rows.all {
                it.modified > batch.generation && it.modified <= generation
            }
            val next = generation.takeIf { approved && remaining > 0 && moved == batch.keys.size && attributed }
            return Outcome(batch.previous + moved, rows.size - moved, batch.keys.size - rows.size, remaining, next)
        }
    }
}
