package org.iurl.litegallery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import kotlinx.coroutines.currentCoroutineContext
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
        check(stored.version == stamp.version && stored.generation == stamp.generation)
        check(index.readMediaStoreCheckpoint() == stamp.copy(generation = session.generation))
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
        val tracked = journal.prepareTrashBatch(batch.request, keys)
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
    suspend fun settle(batch: TrashBatch, approved: Boolean, session: Session?): Outcome =
        FavoriteEdits.writer.withLock {
            val stamp = index.readMediaStoreCheckpoint()
            check(stamp.reusable && stamp.version == batch.source)
            val observed = readBack(batch)
            val after = index.readMediaStoreCheckpoint()
            check(after.reusable && after.version == batch.source)
            if (journal.settleTrashBatch(batch.request, observed.mapValues { it.value.trashed })) {
                if (session != null) session.favorites++
            }
            val outcome = summarize(batch, approved, observed, after.generation)
            if (outcome.nextGeneration != null && session != null) session.generation = outcome.nextGeneration
            outcome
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
            batch: TrashBatch, approved: Boolean, observed: Map<FavoriteIdentity, Observed>, generation: Long
        ): Outcome {
            val rows = batch.keys.mapNotNull(observed::get)
            val moved = rows.count { it.trashed }
            val remaining = batch.total - batch.previous - batch.keys.size
            // Never authorize another request across an unexplained generation gap.
            val delta = generation - batch.generation
            val attributed = delta in 1..rows.size.toLong() &&
                rows.all { it.modified > batch.generation && it.modified <= generation } &&
                rows.map { it.modified }.distinct().size.toLong() == delta
            val next = generation.takeIf { approved && moved == batch.keys.size && attributed }
            return Outcome(batch.previous + moved, rows.size - moved, batch.keys.size - rows.size, remaining, next)
        }
    }
}
