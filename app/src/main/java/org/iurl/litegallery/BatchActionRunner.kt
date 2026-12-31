package org.iurl.litegallery

import android.content.ContentResolver
import android.content.Context
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One explicit target per operation. Successes from earlier transactions survive cancellation. */
internal class BatchActionRunner(
    private val db: MediaIndexDatabase,
    private val favorites: FavoriteRepository,
    private val verify: (List<MediaIndexEntity>) -> Set<String>
) {
    data class Progress(val changed: Int = 0, val unchanged: Int = 0, val skipped: Int = 0) {
        val processed get() = changed + unchanged + skipped
        operator fun plus(next: Progress) = Progress(changed + next.changed,
            unchanged + next.unchanged, skipped + next.skipped)
    }

    @Volatile var progress = Progress()
        private set

    suspend fun favorites(
        state: MediaSelection,
        selected: Boolean,
        report: suspend (Progress) -> Unit
    ) = change(state, selected, null, report)

    suspend fun change(
        state: MediaSelection, selected: Boolean, album: VirtualAlbum?, report: suspend (Progress) -> Unit
    ) = withContext(Dispatchers.IO) {
        var revision = if (album == null) state.scope.favoriteRevision ?: db.favoriteRevision.get()
            else state.scope.albumRevision ?: db.albumRevision.get()
        val now = System.currentTimeMillis()
        state.forEachBatch(LIMIT) { rows ->
            currentCoroutineContext().ensureActive()
            FavoriteEdits.writer.withLock {
                val result = favorites.setBatch(rows, state.scope, selected, revision, now, verify, album)
                if (result.changed > 0) revision++
                progress += result
            }
            report(progress)
        }
    }

    companion object {
        const val LIMIT = 100

        fun create(context: Context): BatchActionRunner {
            val app = context.applicationContext
            return BatchActionRunner(MediaIndexDatabase.getInstance(app), FavoriteRepository.create(app)) {
                verifyPrimary(app.contentResolver, it)
            }
        }

        /** At most one query per media type per batch, always on the verified primary volume. */
        internal fun verifyPrimary(resolver: ContentResolver, rows: List<MediaIndexEntity>): Set<String> {
            val verified = HashSet<String>()
            for ((type, items) in rows.groupBy { it.mediaType }) {
                val uri = if (type == MEDIA_INDEX_TYPE_VIDEO) {
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val byId = items.associateBy { it.mediaStoreId }
                val args = byId.keys.map { it.toString() }.toTypedArray()
                val where = MediaColumns._ID + " IN (" + args.joinToString(",") { "?" } + ")"
                val columns = arrayOf(MediaColumns._ID, MediaColumns.DATA, MediaColumns.DATE_MODIFIED,
                    MediaColumns.SIZE, MediaColumns.GENERATION_ADDED, MediaColumns.IS_PENDING,
                    MediaColumns.IS_TRASHED, MediaColumns.VOLUME_NAME)
                checkNotNull(resolver.query(uri, columns, where, args, null)).use { cursor ->
                    while (cursor.moveToNext()) {
                        val row = byId[cursor.getLong(0)] ?: continue
                        if (row.path == cursor.getString(1) && row.dateModifiedMs / 1000L == cursor.getLong(2) &&
                            row.sizeBytes == cursor.getLong(3) && row.generationAdded == cursor.getLong(4) &&
                            !cursor.isNull(5) && cursor.getInt(5) == 0 && !cursor.isNull(6) && cursor.getInt(6) == 0 &&
                            cursor.getString(7) == MediaStore.VOLUME_EXTERNAL_PRIMARY) {
                            verified.add(row.path)
                        }
                    }
                }
            }
            return verified
        }
    }
}
