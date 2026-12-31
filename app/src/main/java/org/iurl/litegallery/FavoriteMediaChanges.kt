package org.iurl.litegallery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.iurl.litegallery.MediaChangeCoordinator.Outcome

/** IO-only bridge between one explicit file operation and its Room journal. */
internal class FavoriteMediaChanges private constructor(
    private val context: Context,
    private val db: MediaIndexDatabase
) {
    private val journal = MediaChangeCoordinator(db)
    private val index = MediaIndexRepository(context, db)

    companion object {
        const val SAVED_REQUEST = "pending_favorite_request"

        suspend fun open(context: Context): FavoriteMediaChanges? {
            if (Build.VERSION.SDK_INT < 30 || !MediaIndexDatabase.hasDatabaseFile(context)) return null
            val db = MediaIndexDatabase.getInstance(context)
            if (!db.favoriteDao().hasEntries() && !db.albumDao().hasAlbums()) return null
            return FavoriteMediaChanges(context.applicationContext, db)
        }

        suspend fun finishRequest(context: Context, request: String?, approved: Boolean) {
            if (request == null) return
            withContext(NonCancellable + Dispatchers.IO) {
                safely {
                    val db = MediaIndexDatabase.getInstance(context)
                    FavoriteMediaChanges(context.applicationContext, db).settle(request, approved)
                }
            }
        }

        /** Run only on explicit access to the collection. Never retry a file action. */
        suspend fun recover(context: Context, db: MediaIndexDatabase) {
            FavoriteMediaChanges(context.applicationContext, db).settle(null, false)
        }

        // The file operation already completed. Leave the journal intact if a follow-up fails.
        private suspend fun safely(block: suspend () -> Unit) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                android.util.Log.w("FavoriteChanges", "Could not settle file change")
            }
        }
    }

    private fun version(video: Boolean): String? {
        val stamp = index.readMediaStoreCheckpoint()
        if (!stamp.reusable || stamp.volumeName != "external") return null
        val value = stamp.version ?: return null
        val scope = value.substringBefore(':')
        if (scope != "MEDIA" && scope != "ALL_FILES" && scope != (if (video) "VIDEOS" else "IMAGES")) return null
        val prefix = "$scope:external_primary="
        return value.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf { it.isNotBlank() }
    }

    private fun type(video: Boolean) = if (video) MEDIA_INDEX_TYPE_VIDEO else MEDIA_INDEX_TYPE_IMAGE

    suspend fun prepare(item: MediaItem, ref: MediaRef, action: MediaChangeAction): PendingMediaChange? {
        if (item.id <= 0 || ref.volume != "external_primary" || !item.path.startsWith('/')) return null
        val version = version(item.isVideo) ?: return null
        val added = ref.generationAdded ?: return null
        val saved = journal.tracked(FavoriteIdentity("external_primary", version, type(item.isVideo),
            item.id, added, item.size, item.dateModified)) ?: return null
        check(item.id == ref.id && item.isVideo == ref.isVideo && item.size == saved.identity.sizeBytes &&
            item.dateModified == saved.identity.dateModifiedMs)
        check(read(saved.identity) == Outcome.Observed(saved.identity, trashed = false))
        return journal.prepare(saved.identity, action)
    }

    // The trash screen uses aggregate external URIs. Verify the actual volume and generation
    // before assigning a favorite, and avoid a Room lookup for every non-favorite in a batch.
    suspend fun trashCandidates(uris: List<Uri>): Map<Uri, List<FavoriteIdentity>> {
        require(uris.size <= FavoriteRepository.WINDOW)
        val result = mutableMapOf<Uri, List<FavoriteIdentity>>()
        for (video in listOf(false, true)) {
            val root = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val ids = uris.mapNotNull { uri ->
                val id = uri.lastPathSegment?.toLongOrNull() ?: return@mapNotNull null
                id.takeIf { it > 0 && ContentUris.withAppendedId(root, it) == uri }
            }
            if (ids.isEmpty()) continue
            val version = version(video) ?: continue
            val rows = db.mediaChangeDao().candidates(version, type(video), ids) +
                if (db.albumDao().hasAlbums()) db.albumDao().memberships(version, type(video), ids)
                    .map { it.entry } else emptyList()
            for ((id, entries) in rows.groupBy { it.identity.mediaStoreId }) {
                result[ContentUris.withAppendedId(root, id)] = entries.map { it.identity }.distinct()
            }
        }
        return result
    }

    suspend fun prepareTrash(keys: List<FavoriteIdentity>, restore: Boolean): PendingMediaChange? {
        val live = read(keys.first()) ?: error("Missing trash item")
        check(live.trashed)
        check(live.identity in keys) { "Trash identity changed" }
        return journal.prepare(live.identity,
            if (restore) MediaChangeAction.RESTORE else MediaChangeAction.PURGE)
    }

    /** Null means a successful query returned no row. Errors never count as deletion. */
    private fun read(key: FavoriteIdentity): Outcome.Observed? {
        check(Build.VERSION.SDK_INT >= 30)
        val video = key.mediaType == MEDIA_INDEX_TYPE_VIDEO
        check(key.volumeName == "external_primary" && version(video) == key.sourceVersion)
        val base = if (video) MediaStore.Video.Media.getContentUri(key.volumeName)
            else MediaStore.Images.Media.getContentUri(key.volumeName)
        // A purged item URI can throw SecurityException even for the former owner.
        // Query the selected ID on its volume so an empty cursor is distinct from denial.
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaColumns._ID} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(key.mediaStoreId.toString()))
        }
        val columns = arrayOf(MediaColumns._ID, MediaColumns.VOLUME_NAME, MediaColumns.GENERATION_ADDED,
            MediaColumns.SIZE, MediaColumns.DATE_MODIFIED, MediaColumns.IS_TRASHED)
        val row = checkNotNull(context.contentResolver.query(base, columns, args, null)).use {
            if (!it.moveToFirst()) return@use null
            check(it.count == 1 && it.getLong(0) == key.mediaStoreId && it.getString(1) == key.volumeName)
            check(columns.indices.none(it::isNull))
            Outcome.Observed(key.copy(generationAdded = it.getLong(2), sizeBytes = it.getLong(3),
                dateModifiedMs = it.getLong(4) * 1000L), it.getInt(5) == 1)
        }
        check(version(video) == key.sourceVersion)
        return row
    }

    suspend fun attach(changes: List<PendingMediaChange>) = journal.attach(changes)

    suspend fun cancel(change: PendingMediaChange) = safely { journal.resolve(change, Outcome.Cancelled) }

    suspend fun completed(change: PendingMediaChange) = safely {
        when (change.action) {
            MediaChangeAction.DELETE, MediaChangeAction.PURGE -> journal.resolve(change, Outcome.Deleted)
            else -> verify(change, approved = true)
        }
    }

    suspend fun renamed(change: PendingMediaChange, item: MediaItem, sameFile: () -> Boolean): Long? {
        var id: Long? = null
        safely {
            val target = MediaRefResolver.resolveFile(context.contentResolver, item.copy(id = 0)) ?: return@safely
            val key = change.source.copy(mediaStoreId = target.id, generationAdded = target.generationAdded ?: return@safely)
            if (target.volume != key.volumeName || target.isVideo != item.isVideo) return@safely
            val live = read(key) ?: return@safely
            if (live.identity != key || live.trashed || (key != change.source && !sameFile())) return@safely
            val outcome = Outcome.Renamed(key, item.getFile().parent ?: return@safely)
            if (journal.resolve(change, outcome)) id = key.mediaStoreId
        }
        return id
    }

    private suspend fun verify(change: PendingMediaChange, approved: Boolean) {
        val row = read(change.source)
        if (row == null) {
            // The system must have confirmed this exact delete request. A missing row alone
            // may just be unmounted or outside the current grant.
            if (approved && change.requestId != null &&
                (change.action == MediaChangeAction.DELETE || change.action == MediaChangeAction.PURGE)) {
                journal.resolve(change, Outcome.Deleted)
            }
            return
        }
        if (approved && change.action == MediaChangeAction.TRASH && !row.trashed) return
        if (approved && change.action == MediaChangeAction.RESTORE && row.trashed) return
        journal.resolve(change, row)
    }

    private suspend fun settle(request: String?, approved: Boolean) {
        val dao = db.mediaChangeDao()
        var after = ""
        while (true) {
            val batch = if (request == null) dao.unresolved(after) else dao.awaiting(request, after)
            if (batch.isEmpty()) return
            for (change in batch) {
                if (request == null && MediaChangeCoordinator.currentProcess(change)) continue
                safely {
                    if (request != null && !approved) cancel(change)
                    else verify(change, approved)
                }
            }
            after = batch.last().operationId
        }
    }
}
