package org.iurl.litegallery

import android.content.Context
import android.database.Cursor
import android.provider.MediaStore.MediaColumns
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** On-demand only. Never use a preference to discover a folder or open an image. */
internal class FolderCoverStore(
    private val database: MediaIndexDatabase,
    private val source: FolderCoverSource
) {
    constructor(context: Context, database: MediaIndexDatabase) :
        this(database, MediaStoreCoverSource(context, database))

    private val preferences = database.folderPreferenceDao()
    private val index = database.mediaIndexDao()

    private fun eligible(folder: MediaFolder) =
        !folder.indexing && HomeFolderPreferences.eligible(folder.path)

    suspend fun select(folder: MediaFolder, image: MediaItemSkeleton): Boolean = withContext(Dispatchers.IO) {
        if (!eligible(folder) || image.id <= 0 || image.isVideo || image.isRemote) return@withContext false
        val old = preferences.preference(folder.path)
        if (old?.hidden == true) return@withContext false
        val snapshot = readSource(setOf(image.id)) ?: return@withContext false
        val row = snapshot.rows[image.id] ?: return@withContext false
        if (row.folder != folder.path || image != row.image || !stillCurrent(snapshot)) return@withContext false
        database.withTransaction {
            if (!published(snapshot) || !row.matches(index.findByPaths(listOf(image.path)).singleOrNull())) {
                return@withTransaction false
            }
            preferences.changeCover(folder.path, old?.coverRef, row.ref.encode())
        }
    }

    // Reset also works for a corrupt or currently inaccessible image.
    suspend fun reset(folder: MediaFolder): Boolean = withContext(Dispatchers.IO) {
        if (!eligible(folder)) return@withContext false
        val old = preferences.preference(folder.path)?.coverRef ?: return@withContext true
        preferences.changeCover(folder.path, old, null)
    }

    /** Missing keys mean "use the authorized automatic cover". Never return a stored path.
     * Pass the current visible folders. Do not retain results across access or index changes. */
    suspend fun resolve(folders: List<MediaFolder>): Map<String, String> = withContext(Dispatchers.IO) {
        val requested = mutableMapOf<String, Long>()
        for (batch in folders.asSequence().chunked(BATCH)) {
            val keys = batch.filter(::eligible).map { it.path }
            if (keys.isEmpty()) continue
            for (choice in preferences.preferences(keys)) {
                if (choice.hidden) continue
                val ref = choice.coverRef?.let(FolderCoverRef::decode) ?: continue
                requested[choice.folderKey] = ref.id
            }
        }
        if (requested.isEmpty()) return@withContext emptyMap()
        val snapshot = readSource(requested.values.toSet()) ?: return@withContext emptyMap()
        val verified: Map<String, String> = database.withTransaction {
            if (!published(snapshot)) return@withTransaction emptyMap()
            val result = mutableMapOf<String, String>()
            for (batch in requested.keys.asSequence().chunked(BATCH)) {
                val paths = batch.mapNotNull { snapshot.rows[requested[it]]?.image?.path }
                if (paths.isEmpty()) continue
                val media = index.findByPaths(paths).associateBy { it.path }
                for (choice in preferences.preferences(batch)) {
                    val row = snapshot.rows[requested[choice.folderKey]] ?: continue
                    if (row.folder == choice.folderKey && !choice.hidden &&
                        choice.coverRef == row.ref.encode() && row.matches(media[row.image.path])) {
                        result[choice.folderKey] = row.image.path
                    }
                }
            }
            result
        }
        // A slow index transaction may have delayed the read past a permission change.
        if (verified.isNotEmpty() && stillCurrent(snapshot)) verified else emptyMap()
    }

    private class Row(val folder: String, val image: MediaItemSkeleton, val ref: FolderCoverRef) {
        fun matches(item: MediaIndexEntity?) = item != null && item.mediaType == MEDIA_INDEX_TYPE_IMAGE &&
            item.mimeType.startsWith("image/") && item.folderPath == folder &&
            item.generationAdded == ref.added && item.toMediaItemSkeleton() == image
    }

    private class Snapshot(
        val checkpoint: MediaIndexRepository.MediaStoreCheckpoint,
        val revision: Long,
        val rows: Map<Long, Row>
    )

    private suspend fun published(snapshot: Snapshot): Boolean {
        val checkpoint = snapshot.checkpoint
        val state = index.getSyncState(checkpoint.volumeName) ?: return false
        return state.version == checkpoint.version && state.generation == checkpoint.generation &&
            snapshot.revision == database.publishedRevision.get()
    }

    private inline fun <T> fromProvider(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        // Access may be withdrawn or a volume detached during a query.
        null
    }

    private fun stillCurrent(snapshot: Snapshot) =
        snapshot.checkpoint == fromProvider { source.checkpoint() } &&
            snapshot.revision == database.publishedRevision.get()

    // All provider calls happen outside Room. No fallback to a library scan.
    private suspend fun readSource(ids: Set<Long>): Snapshot? = fromProvider {
        val revision = database.publishedRevision.get()
        val start = source.checkpoint()?.takeIf { !it.version.isNullOrBlank() } ?: return@fromProvider null
        val versions = mutableMapOf<String, String>()
        val rows = mutableMapOf<Long, Row>()
        for (batch in ids.asSequence().chunked(BATCH)) {
            currentCoroutineContext().ensureActive()
            source.images(batch)?.use { cursor ->
                val columns = Columns(cursor)
                val remaining = batch.toMutableSet()
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(columns.id)
                    // An ambiguous aggregate ID cannot select either image. Other IDs remain usable.
                    if (!remaining.remove(id)) {
                        rows.remove(id)
                        continue
                    }
                    val row = columns.read(cursor, id, versions) ?: continue
                    rows[id] = row
                }
            } ?: return@fromProvider null
        }
        Snapshot(start, revision, rows)
    }

    private inner class Columns(cursor: Cursor) {
        val id = cursor.getColumnIndexOrThrow(MediaColumns._ID)
        private val volume = cursor.getColumnIndexOrThrow(MediaColumns.VOLUME_NAME)
        private val added = cursor.getColumnIndexOrThrow(MediaColumns.GENERATION_ADDED)
        private val data = cursor.getColumnIndex(MediaColumns.DATA)
        private val relative = cursor.getColumnIndex(MediaColumns.RELATIVE_PATH)
        private val name = cursor.getColumnIndexOrThrow(MediaColumns.DISPLAY_NAME)
        private val modified = cursor.getColumnIndexOrThrow(MediaColumns.DATE_MODIFIED)
        private val size = cursor.getColumnIndexOrThrow(MediaColumns.SIZE)
        private val mime = cursor.getColumnIndexOrThrow(MediaColumns.MIME_TYPE)
        private val pending = cursor.getColumnIndexOrThrow(MediaColumns.IS_PENDING)
        private val trashed = cursor.getColumnIndexOrThrow(MediaColumns.IS_TRASHED)

        fun read(cursor: Cursor, mediaId: Long, versions: MutableMap<String, String>): Row? {
            if (cursor.isNull(pending) || cursor.getInt(pending) != 0 ||
                cursor.isNull(trashed) || cursor.getInt(trashed) != 0 ||
                cursor.getString(mime)?.startsWith("image/") != true ||
                cursor.isNull(added) || cursor.isNull(size) || cursor.isNull(modified)) return null
            val fileName = cursor.getString(name) ?: return null
            if (fileName.isBlank() || fileName.startsWith(TrashBinStore.TRASH_FILE_PREFIX)) return null
            val path = MediaRefResolver.pathOrUri(cursor, data, id, false) ?: return null
            if (data >= 0 && !cursor.getString(data).isNullOrBlank() &&
                (!path.startsWith('/') || path.substringAfterLast('/') != fileName)) return null
            val folder = MediaRefResolver.folder(cursor, path, relative) ?: return null
            val concrete = cursor.getString(volume) ?: return null
            val version = versions.getOrPut(concrete) { source.version(concrete) ?: return null }
            val ref = FolderCoverRef.create(concrete, mediaId, cursor.getLong(added), version) ?: return null
            val image = MediaItemSkeleton(mediaId, path, fileName, cursor.getLong(modified) * 1000L,
                cursor.getLong(size), isVideo = false)
            return Row(folder, image, ref)
        }
    }

    private companion object {
        const val BATCH = 500
    }
}
