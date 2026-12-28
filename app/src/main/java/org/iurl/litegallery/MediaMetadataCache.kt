package org.iurl.litegallery

import android.util.LruCache

object MediaMetadataCache {
    private const val MAX_ENTRIES = 1_000
    // Reuse the existing path string. A numeric ID alone can match a different
    // collection, volume or replacement file. Never use the cache as authorization.
    private val cache = LruCache<String, MediaItem>(MAX_ENTRIES)

    @Volatile
    internal var generation = 0L
        private set

    @Synchronized
    internal fun putIfCurrent(skeleton: MediaItemSkeleton, item: MediaItem, expectedGeneration: Long): Boolean {
        if (generation != expectedGeneration || !item.matches(skeleton)) return false
        cache.put(item.path, item)
        return true
    }

    @Synchronized
    fun get(skeleton: MediaItemSkeleton): MediaItem? {
        if (skeleton.id <= MediaItem.NO_MEDIASTORE_ID) return null
        return cache.get(skeleton.path)?.takeIf { it.matches(skeleton) }
    }

    @Synchronized
    fun remove(skeleton: MediaItemSkeleton) {
        if (get(skeleton) != null) cache.remove(skeleton.path)
    }

    @Synchronized
    fun rename(before: MediaItemSkeleton, after: MediaItemSkeleton) {
        val item = get(before) ?: return
        cache.remove(before.path)
        if (before.isVideo != after.isVideo || after.id <= MediaItem.NO_MEDIASTORE_ID) return
        cache.put(after.path, item.copy(id = after.id, name = after.name, path = after.path))
    }

    @Synchronized
    fun clear() {
        generation++
        cache.evictAll()
    }

    private fun MediaItem.matches(row: MediaItemSkeleton) =
        id > MediaItem.NO_MEDIASTORE_ID && id == row.id && path == row.path &&
            isVideo == row.isVideo && dateModified == row.dateModified &&
            (row.size <= 0 || row.size == size)
}
