package org.iurl.litegallery

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** Only a complete Room read under a reusable checkpoint can produce this stamp. */
data class FolderIndexStamp(val version: String?, val generation: Long, val revision: Long)

sealed class LoadEvent {
    data class FirstScreen(val items: List<MediaItemSkeleton>) : LoadEvent()
    data class Progress(
        val deltaItems: List<MediaItemSkeleton>,
        val totalLoaded: Int,
        val isFinal: Boolean,
        val stamp: FolderIndexStamp? = null
    ) : LoadEvent()
    data class Failed(val error: Throwable) : LoadEvent()
}

object FolderMediaRepository {
    private const val MAX_SNAPSHOTS = 2
    private const val SNAPSHOT_TTL_MS = 5 * 60 * 1000L

    internal data class PendingViewer(
        val folder: String, val target: MediaItemSkeleton, val load: Job,
        val recovery: ViewerSearchRecovery? = null
    )
    private var pendingViewer: PendingViewer? = null

    // Search snapshots are per operation. A name hash can collide or point to an
    // obsolete result after a refresh. A virtual folder must never be scanned.
    private const val SEARCH_PREFIX = "search://"
    private const val FAVORITES_PREFIX = "search://favorites/"
    private const val MANUAL_PREFIX = "search://manual/"
    internal fun newManualAlbumKey() = MANUAL_PREFIX + java.util.UUID.randomUUID()
    internal fun isCollectionKey(path: String?) =
        isFavoritesKey(path) || path?.startsWith(MANUAL_PREFIX) == true
    internal fun newFavoritesKey() = FAVORITES_PREFIX + java.util.UUID.randomUUID()
    internal fun isFavoritesKey(path: String?) = path?.startsWith(FAVORITES_PREFIX) == true
    internal fun newSearchKey() = SEARCH_PREFIX + java.util.UUID.randomUUID()
    internal fun isSearchKey(path: String) = path.startsWith(SEARCH_PREFIX)

    /** One-shot handoff. A finished load already has a complete snapshot for the viewer. */
    @Synchronized
    internal fun handOffWhileLoading(
        folder: String, target: MediaItemSkeleton, load: Job, recovery: ViewerSearchRecovery? = null
    ) {
        snapshots.remove(folder)
        val pending = PendingViewer(folder, target, load, recovery)
        pendingViewer = pending
        load.invokeOnCompletion {
            synchronized(this) {
                if (pendingViewer === pending) pendingViewer = null
            }
        }
    }

    @Synchronized
    internal fun takePendingViewer(folder: String, path: String?): PendingViewer? {
        val pending = pendingViewer ?: return null
        if (pending.folder != folder || pending.target.path != path) return null
        pendingViewer = null
        return pending
    }

    data class Snapshot(
        val folderPath: String,
        val items: List<MediaItem>,
        val includesDeferredMetadata: Boolean,
        val sortOrder: String?,
        val groupBy: FolderGroupBy?,
        val cachedAtMs: Long = System.currentTimeMillis()
    )

    data class SkeletonSnapshot(
        val folderPath: String,
        val items: List<MediaItemSkeleton>,
        val isComplete: Boolean,
        val sortOrder: String?,
        val groupBy: FolderGroupBy?,
        val cachedAtMs: Long = System.currentTimeMillis(),
        val stamp: FolderIndexStamp? = null
    ) {
        internal fun reusableFor(path: String, expected: FolderIndexStamp, count: Int) =
            folderPath == path && isComplete && sortOrder == "date_desc" &&
                stamp == expected && items.size == count && count > 0

        internal fun matchesGrid(displayed: List<MediaItemSkeleton>, sort: String, group: FolderGroupBy) =
            isComplete && items === displayed && sortOrder == sort && groupBy == group
    }

    private val snapshots = object : LinkedHashMap<String, Snapshot>(MAX_SNAPSHOTS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Snapshot>?): Boolean {
            return size > MAX_SNAPSHOTS
        }
    }

    private val skeletonSnapshots = object : LinkedHashMap<String, SkeletonSnapshot>(MAX_SNAPSHOTS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SkeletonSnapshot>?): Boolean {
            return size > MAX_SNAPSHOTS
        }
    }

    @Synchronized
    fun put(
        folderPath: String,
        items: List<MediaItem>,
        includesDeferredMetadata: Boolean = false,
        sortOrder: String? = null,
        groupBy: FolderGroupBy? = null
    ) {
        if (folderPath.isBlank()) return
        val nowMs = System.currentTimeMillis()
        removeExpiredSnapshots(nowMs)
        snapshots[folderPath] = Snapshot(
            folderPath = folderPath,
            items = items,
            includesDeferredMetadata = includesDeferredMetadata,
            sortOrder = sortOrder,
            groupBy = groupBy,
            cachedAtMs = nowMs
        )
    }

    @Synchronized
    fun putSkeleton(
        folderPath: String,
        items: List<MediaItemSkeleton>,
        isComplete: Boolean = true,
        sortOrder: String? = null,
        groupBy: FolderGroupBy? = null,
        stamp: FolderIndexStamp? = null
    ) {
        if (folderPath.isBlank()) return
        val nowMs = System.currentTimeMillis()
        removeExpiredSkeletonSnapshots(nowMs)
        skeletonSnapshots[folderPath] = SkeletonSnapshot(
            folderPath = folderPath,
            items = items,
            isComplete = isComplete,
            stamp = stamp.takeIf { isComplete && sortOrder == "date_desc" },
            sortOrder = sortOrder,
            groupBy = groupBy,
            cachedAtMs = nowMs
        )
    }

    /**
     * Hands the viewer the complete list it should page through: stores [items] as a fresh,
     * complete skeleton snapshot and drops the full [Snapshot] (which the viewer would prefer,
     * and which may come from an older rescan in another order). Stores a reference: O(1).
     */
    @Synchronized
    fun handOffToViewer(
        folderPath: String,
        items: List<MediaItemSkeleton>,
        sortOrder: String? = null,
        groupBy: FolderGroupBy? = null
    ) {
        if (folderPath.isBlank()) return
        snapshots.remove(folderPath)
        val stamp = getCompleteSkeleton(folderPath)?.takeIf { it.items === items }?.stamp
        putSkeleton(folderPath, items, isComplete = true, sortOrder = sortOrder, groupBy = groupBy, stamp = stamp)
    }

    @Synchronized
    fun get(folderPath: String, targetPath: String? = null): Snapshot? {
        val nowMs = System.currentTimeMillis()
        val snapshot = snapshots[folderPath] ?: return null
        if (snapshot.isExpired(nowMs)) {
            snapshots.remove(folderPath)
            return null
        }
        if (!targetPath.isNullOrBlank() && snapshot.items.none { it.path == targetPath }) {
            return null
        }
        return snapshot
    }

    @Synchronized
    fun getSkeleton(folderPath: String): SkeletonSnapshot? {
        val nowMs = System.currentTimeMillis()
        val snapshot = skeletonSnapshots[folderPath] ?: return null
        if (nowMs - snapshot.cachedAtMs > SNAPSHOT_TTL_MS) {
            skeletonSnapshots.remove(folderPath)
            return null
        }
        return snapshot
    }

    @Synchronized
    fun getCompleteSkeleton(folderPath: String, targetPath: String? = null): SkeletonSnapshot? {
        val snapshot = getSkeleton(folderPath) ?: return null
        if (!snapshot.isComplete) return null
        if (!targetPath.isNullOrBlank() && snapshot.items.none { it.path == targetPath }) return null
        return snapshot
    }

    @Synchronized
    fun replaceItems(folderPath: String?, items: List<MediaItem>) {
        if (folderPath.isNullOrBlank()) return
        val existing = snapshots[folderPath]
        if (existing != null) {
            put(
                folderPath = folderPath,
                items = items,
                includesDeferredMetadata = existing.includesDeferredMetadata,
                sortOrder = existing.sortOrder,
                groupBy = existing.groupBy
            )
        }
        val existingSkeleton = skeletonSnapshots[folderPath]
        if (existingSkeleton != null) {
            putSkeleton(
                folderPath = folderPath,
                items = items.map {
                    MediaItemSkeleton(
                        id = it.id,
                        path = it.path,
                        name = it.name,
                        dateModified = it.dateModified,
                        size = it.size,
                        isVideo = it.isVideo
                    )
                },
                isComplete = existingSkeleton.isComplete,
                sortOrder = existingSkeleton.sortOrder,
                groupBy = existingSkeleton.groupBy
            )
        }
    }

    /**
     * Removes the item at [path] from both snapshots of [folderPath]. The viewer calls this for
     * every deleted photo: the lists are copied (an array copy) but no item is recreated, unlike
     * [replaceItems], which rebuilds every skeleton. A snapshot that does not hold [path] is out
     * of step with the viewer and is dropped, so the viewer reloads the folder next time.
     */
    @Synchronized
    fun removeItem(folderPath: String?, path: String) {
        if (folderPath.isNullOrBlank()) return
        val nowMs = System.currentTimeMillis()
        snapshots[folderPath]?.let { snapshot ->
            val index = snapshot.items.indexOfFirst { it.path == path }
            when {
                index < 0 || snapshot.items.size == 1 -> snapshots.remove(folderPath)
                else -> snapshots[folderPath] = snapshot.copy(
                    items = ArrayList(snapshot.items).apply { removeAt(index) },
                    cachedAtMs = nowMs
                )
            }
        }
        skeletonSnapshots[folderPath]?.let { snapshot ->
            val index = snapshot.items.indexOfFirst { it.path == path }
            when {
                index < 0 || snapshot.items.size == 1 -> skeletonSnapshots.remove(folderPath)
                else -> skeletonSnapshots[folderPath] = snapshot.copy(
                    stamp = null,
                    items = ArrayList(snapshot.items).apply { removeAt(index) },
                    cachedAtMs = nowMs
                )
            }
        }
    }

    /**
     * Replaces the item at [oldPath] with [item] (renamed, or with more metadata) in both
     * snapshots of [folderPath], without recreating the other items. A snapshot that does not
     * hold [oldPath] is dropped, as in [removeItem].
     */
    @Synchronized
    fun replaceItem(folderPath: String?, oldPath: String, item: MediaItem) {
        if (folderPath.isNullOrBlank()) return
        val nowMs = System.currentTimeMillis()
        snapshots[folderPath]?.let { snapshot ->
            val index = snapshot.items.indexOfFirst { it.path == oldPath }
            if (index < 0) {
                snapshots.remove(folderPath)
            } else {
                snapshots[folderPath] = snapshot.copy(
                    items = ArrayList(snapshot.items).apply { set(index, item) },
                    cachedAtMs = nowMs
                )
            }
        }
        skeletonSnapshots[folderPath]?.let { snapshot ->
            val index = snapshot.items.indexOfFirst { it.path == oldPath }
            if (index < 0) {
                skeletonSnapshots.remove(folderPath)
            } else {
                val skeleton = MediaItemSkeleton(
                    id = item.id,
                    path = item.path,
                    name = item.name,
                    dateModified = item.dateModified,
                    size = item.size,
                    isVideo = item.isVideo
                )
                skeletonSnapshots[folderPath] = snapshot.copy(
                    stamp = null,
                    items = ArrayList(snapshot.items).apply { set(index, skeleton) },
                    cachedAtMs = nowMs
                )
            }
        }
    }

    @Synchronized
    fun replaceSkeletonItems(
        folderPath: String?,
        items: List<MediaItemSkeleton>,
        isComplete: Boolean? = null
    ) {
        if (folderPath.isNullOrBlank()) return
        val existing = skeletonSnapshots[folderPath]
        putSkeleton(
            folderPath = folderPath,
            items = items,
            isComplete = isComplete ?: existing?.isComplete ?: true,
            sortOrder = existing?.sortOrder,
            groupBy = existing?.groupBy
        )
    }

    @Synchronized
    fun invalidate(folderPath: String?) {
        if (folderPath.isNullOrBlank()) return
        if (pendingViewer?.folder == folderPath) pendingViewer = null
        snapshots.remove(folderPath)
        skeletonSnapshots.remove(folderPath)
    }

    @Synchronized
    fun clear() {
        pendingViewer = null
        snapshots.clear()
        skeletonSnapshots.clear()
    }

    fun loadFolderStreamed(context: Context, folderPath: String, useIndex: Boolean = true): Flow<LoadEvent> = flow {
        try {
            val source = MediaSourceRegistry.forPath(folderPath)
            if (source != null) {
                source.scanFolderStreamed(context, folderPath).collect { emit(it) }
            } else {
                val mediaScanner = MediaScanner(context)
                mediaScanner.scanMediaInFolderStreamed(folderPath, useIndex).collect { emit(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(LoadEvent.Failed(e))
        }
    }.flowOn(Dispatchers.IO)

    private fun removeExpiredSnapshots(nowMs: Long) {
        val iterator = snapshots.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.isExpired(nowMs)) {
                iterator.remove()
            }
        }
    }

    private fun removeExpiredSkeletonSnapshots(nowMs: Long) {
        val iterator = skeletonSnapshots.entries.iterator()
        while (iterator.hasNext()) {
            if (nowMs - iterator.next().value.cachedAtMs > SNAPSHOT_TTL_MS) {
                iterator.remove()
            }
        }
    }

    private fun Snapshot.isExpired(nowMs: Long): Boolean {
        return nowMs - cachedAtMs > SNAPSHOT_TTL_MS
    }
}
