package org.iurl.litegallery

import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** Main-thread queue shared by the folder and search grids. Only visible rows and
 * the existing prefetch window request details. Combine binds from one layout pass. */
internal class MediaMetadataRequests(
    private val scope: CoroutineScope,
    private val read: suspend (List<String>) -> List<MediaItem>,
    private val onLoaded: (MediaItem, Int) -> Unit
) {
    private class Request(val row: MediaItemSkeleton, var position: Int)
    private val pending = linkedMapOf<String, Request>()
    private var worker: Job? = null
    private var generation = MediaMetadataCache.generation

    fun prefetch(grid: RecyclerView, mode: MediaAdapter.ViewMode, stats: FolderDisplayStats?) {
        if (!MediaMetadataPolicy.needsPrefetchWindow(stats, mode)) return
        val layout = grid.layoutManager as? LinearLayoutManager ?: return
        val first = layout.findFirstVisibleItemPosition()
        val last = layout.findLastVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION || last == RecyclerView.NO_POSITION) return
        val adapter = grid.adapter ?: return
        val from = (first - 20).coerceAtLeast(0)
        val to = (last + 50).coerceAtMost(adapter.itemCount - 1)
        for (i in from..to) {
            val item = adapter.metadataRow(i)
            if (item != null && MediaMetadataPolicy.needsPrefetch(item, mode)) request(item, i)
        }
    }

    fun request(row: MediaItemSkeleton, position: Int = RecyclerView.NO_POSITION) {
        if (row.id <= MediaItem.NO_MEDIASTORE_ID || row.path.isBlank() || row.isRemote) return
        if (generation != MediaMetadataCache.generation) clear()
        if (MediaMetadataCache.get(row) != null) return
        // Keep the most recent windows even if a fast fling outruns Room.
        if (pending.size >= MAX_PENDING && row.path !in pending) pending.remove(pending.keys.first())
        val existing = pending[row.path]
        if (existing != null && existing.row == row) existing.position = position
        else pending[row.path] = Request(row, position)
        if (worker?.isActive == true) return
        worker = scope.launch {
            yield()
            while (pending.isNotEmpty()) {
                val batch = pending.entries.take(BATCH_SIZE).associate { it.key to it.value }
                val expected = generation
                val items = try {
                    read(batch.keys.toList())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Details are optional. Keep the baseline row, allow a later rebind.
                    emptyList()
                }
                ensureActive()
                if (expected != MediaMetadataCache.generation) {
                    pending.clear()
                    return@launch
                }
                val byPath = items.associateBy { it.path }
                for ((path, request) in batch) {
                    if (pending[path] !== request) continue
                    pending.remove(path)
                    val item = byPath[path] ?: continue
                    if (MediaMetadataCache.putIfCurrent(request.row, item, expected)) {
                        onLoaded(item, request.position)
                    }
                }
            }
        }
    }

    private companion object {
        const val BATCH_SIZE = 128
        const val MAX_PENDING = 4 * BATCH_SIZE
    }

    fun clear() {
        worker?.cancel()
        worker = null
        pending.clear()
        generation = MediaMetadataCache.generation
    }
}

private fun RecyclerView.Adapter<*>.metadataRow(position: Int): MediaItemSkeleton? = when (this) {
    is GroupedMediaAdapter -> (currentList.getOrNull(position) as? FolderDisplayItem.Media)?.skeleton
    is MediaAdapter -> currentList.getOrNull(position)
    else -> null
}

/** A position hint avoids building a path index over the entire album for one video. */
internal fun RecyclerView.Adapter<*>.notifyMetadataLoaded(item: MediaItem, position: Int) {
    fun matches(index: Int): Boolean {
        val row = metadataRow(index) ?: return false
        return row.path == item.path && row.id == item.id && row.isVideo == item.isVideo
    }
    val target = if (matches(position)) position else {
        // Sorting, filters or insertion of headers can move a row during the read.
        val moved = when (this) {
            is GroupedMediaAdapter -> positionOf(item.path, item.id)
            is MediaAdapter -> positionOf(item.path, item.id)
            else -> return
        }
        if (!matches(moved)) return
        moved
    }
    notifyItemChanged(target, MediaAdapter.PAYLOAD_META_LOADED)
}
