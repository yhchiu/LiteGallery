package org.iurl.litegallery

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
    private val onLoaded: (MediaItem) -> Unit
) {
    private val pending = linkedMapOf<String, MediaItemSkeleton>()
    private var worker: Job? = null
    private var generation = MediaMetadataCache.generation

    fun request(row: MediaItemSkeleton) {
        if (row.id <= MediaItem.NO_MEDIASTORE_ID || row.path.isBlank() || row.isRemote) return
        if (generation != MediaMetadataCache.generation) clear()
        if (MediaMetadataCache.get(row) != null) return
        // Keep the most recent windows even if a fast fling outruns Room.
        if (pending.size >= MAX_PENDING && row.path !in pending) pending.remove(pending.keys.first())
        pending[row.path] = row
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
                for ((path, row) in batch) {
                    if (pending[path] != row) continue
                    pending.remove(path)
                    val item = byPath[path] ?: continue
                    if (MediaMetadataCache.putIfCurrent(row, item, expected)) onLoaded(item)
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
