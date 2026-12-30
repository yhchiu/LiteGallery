package org.iurl.litegallery

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Opt-in only. Use one visit per folder opening. Neither a visit nor a draft holds a media list. */
internal class FolderPositionStore(
    private val db: MediaIndexDatabase,
    private val enabled: () -> Boolean,
    private val access: () -> LocalMediaAccess
) {
    private val dao get() = db.folderPositionDao()

    fun open(folder: String): Visit? {
        if (!enabled() || !folder.startsWith('/') || !HomeFolderPreferences.eligible(folder)) return null
        return Visit(folder).also { synchronized(visits) { visits[it] = Unit } }
    }

    // Clearing must also work after disabling the feature or losing permission.
    suspend fun clear(folder: String) = db.withTransaction {
        dao.clear(folder)
        invalidate(folder)
    }

    suspend fun clearAll() = db.withTransaction {
        dao.clearAll()
        invalidate(null)
    }

    private fun invalidate(folder: String?) = synchronized(visits) {
        for (visit in visits.keys) visit.discard(db, folder)
    }

    private data class Draft(
        val stamp: FolderIndexStamp,
        val count: Int,
        val image: MediaItemSkeleton,
        val layout: FolderGridLayout,
        val target: FolderScrollTarget
    )

    // Only a verified single-primary-volume load carries a reusable stamp. No provider query here.
    private fun current(stamp: FolderIndexStamp, video: Boolean? = null): Boolean {
        if (!enabled() || stamp.revision != db.publishedRevision.get()) return false
        val scope = access()
        if ((video == true && scope == LocalMediaAccess.IMAGES) ||
            (video == false && scope == LocalMediaAccess.VIDEOS)) return false
        val prefix = "${scope.name}:external_primary="
        return !scope.mustRefresh && stamp.version?.startsWith(prefix) == true && stamp.version.length > prefix.length
    }

    inner class Visit internal constructor(private val folder: String) {
        private val attempted = AtomicBoolean()
        private val pending = AtomicReference<Draft?>()
        @Volatile private var cancelled = false

        internal fun discard(database: MediaIndexDatabase, key: String?) {
            if (db === database && (key == null || folder == key)) {
                cancelRestore()
                pending.set(null)
            }
        }

        // Also call on user input, explicit navigation, restored instance state or a display change.
        fun cancelRestore() {
            cancelled = true
        }

        /** Called only after a user scroll settles. A leading header has its own height. */
        fun remember(
            grid: FolderPositionGrid, firstVisible: Int, lastVisible: Int, offset: (Int) -> Int?
        ): Boolean {
            cancelRestore()
            if (!enabled() || firstVisible < 0 || firstVisible > lastVisible) return false
            val display = grid.display
            val first = FolderAnchorResolver.mediaAt(display, firstVisible)
            val position = if (first == null && display.isGrouped && firstVisible < lastVisible)
                firstVisible + 1 else firstVisible
            val item = first ?: FolderAnchorResolver.mediaAt(display, position) ?: return false
            if (item.id <= 0 || item.isRemote) return false
            val px = offset(position)?.takeIf(grid.layout::accepts) ?: return false
            pending.set(Draft(grid.stamp, display.sortedMediaItems.size, item, grid.layout,
                FolderScrollTarget(position, px)))
            return true
        }

        private suspend fun published(stamp: FolderIndexStamp, count: Int): Boolean {
            val index = db.mediaIndexDao()
            val state = index.getSyncState("external") ?: return false
            return state.version == stamp.version && state.generation == stamp.generation &&
                db.publishedRevision.get() == stamp.revision && index.getFolder(folder)?.itemCount == count
        }

        /** Flush the latest candidate once on exit/background. A failed transaction can be retried. */
        suspend fun flush(): Boolean = withContext(Dispatchers.IO) {
            val draft = pending.get() ?: return@withContext false
            if (!current(draft.stamp, draft.image.isVideo)) return@withContext false
            val saved = db.withTransaction {
                if (pending.get() !== draft || !published(draft.stamp, draft.count)) return@withTransaction false
                val type = if (draft.image.isVideo) MEDIA_INDEX_TYPE_VIDEO else MEDIA_INDEX_TYPE_IMAGE
                val row = dao.publishedItem(folder, type, draft.image.id) ?: return@withTransaction false
                if (row.generationAdded <= 0 || row.toMediaItemSkeleton() != draft.image ||
                    !enabled() || pending.get() !== draft) return@withTransaction false
                val layout = draft.layout
                dao.save(FolderPosition(folder, checkNotNull(draft.stamp.version), type, row.mediaStoreId,
                    row.generationAdded, draft.target.adapterPosition, draft.target.offsetPx, layout.sortOrder,
                    layout.groupBy.preferenceValue, layout.viewMode.name, layout.spanCount, layout.widthPx,
                    layout.densityDpi, System.currentTimeMillis()))
                true
            }
            if (saved) pending.compareAndSet(draft, null)
            saved
        }

        suspend fun restore(grid: FolderPositionGrid): FolderScrollTarget? {
            if (cancelled || !attempted.compareAndSet(false, true)) return null
            val result = withContext(Dispatchers.IO) {
                if (!current(grid.stamp)) return@withContext null
                val match = dao.match(folder, checkNotNull(grid.stamp.version), grid.stamp.generation,
                    grid.display.sortedMediaItems.size) ?: return@withContext null
                if (cancelled) return@withContext null
                val context = currentCoroutineContext()
                val target = FolderAnchorResolver.resolve(grid, match.saved, match.item) {
                    context.ensureActive()
                }
                target?.takeIf { current(grid.stamp, match.item.isVideo) }
            }
            return result?.takeUnless { cancelled || grid.stamp.revision != db.publishedRevision.get() }
        }
    }

    private companion object {
        // Only active visits need invalidation. Keep no strong references to screens or folder keys.
        val visits = WeakHashMap<Visit, Unit>()
    }
}
