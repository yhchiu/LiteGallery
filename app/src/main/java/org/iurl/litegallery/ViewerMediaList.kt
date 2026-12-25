package org.iurl.litegallery

/**
 * Random-access [List] of [MediaItem]s for the viewer that keeps [MediaItemSkeleton] entries
 * lightweight until individual pages are actually read.
 *
 * Opening a 50,000-item folder from a skeleton snapshot copies only object references instead of
 * allocating 50,000 full [MediaItem] instances (10-20 MB). Recently accessed skeletons are cached
 * in a small bounded LRU so repeated reads on the visible page avoid reconverting, while memory
 * stays bounded regardless of how far the user swipes.
 */
class ViewerMediaList private constructor(
    private val entries: ArrayList<Any>
) : AbstractList<MediaItem>(), RandomAccess {

    private val materializedCache = object : LinkedHashMap<String, MediaItem>(
        CACHE_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MediaItem>?): Boolean {
            return size > CACHE_CAPACITY
        }
    }

    override val size: Int
        get() = entries.size

    override fun get(index: Int): MediaItem {
        return when (val entry = entries[index]) {
            is MediaItem -> entry
            is MediaItemSkeleton -> materialize(entry)
            else -> throw IllegalStateException("Unexpected viewer list entry: ${entry::class.java}")
        }
    }

    /** Reads the item path at [index] without materializing a skeleton into a [MediaItem]. */
    fun pathAt(index: Int): String {
        return when (val entry = entries[index]) {
            is MediaItem -> entry.path
            is MediaItemSkeleton -> entry.path
            else -> throw IllegalStateException("Unexpected viewer list entry: ${entry::class.java}")
        }
    }

    /** Finds [path] by exact match without materializing any skeleton entries. */
    fun indexOfPathDirect(path: String): Int {
        for (i in 0 until entries.size) {
            if (pathAt(i) == path) return i
        }
        return -1
    }

    /** Replaces the entry at [index] with a materialized [item] in O(1). */
    fun setAt(index: Int, item: MediaItem) {
        val oldPath = pathAt(index)
        entries[index] = item
        synchronized(materializedCache) {
            materializedCache.remove(oldPath)
            materializedCache.remove(item.path)
        }
    }

    /** Removes the entry at [index] without recreating any other elements. */
    fun removeAt(index: Int): MediaItem {
        val removed = entries.removeAt(index)
        return when (removed) {
            is MediaItem -> {
                synchronized(materializedCache) { materializedCache.remove(removed.path) }
                removed
            }
            is MediaItemSkeleton -> {
                val item = materialize(removed)
                synchronized(materializedCache) { materializedCache.remove(removed.path) }
                item
            }
            else -> throw IllegalStateException("Unexpected viewer list entry: ${removed::class.java}")
        }
    }

    /** Copies the backing reference array without materializing skeleton entries. */
    fun shallowCopy(): ViewerMediaList = ViewerMediaList(ArrayList(entries))

    internal fun materializedCacheSize(): Int = synchronized(materializedCache) { materializedCache.size }

    private fun materialize(skeleton: MediaItemSkeleton): MediaItem {
        synchronized(materializedCache) {
            materializedCache[skeleton.path]?.let { cached ->
                if (cached.id == skeleton.id &&
                    cached.dateModified == skeleton.dateModified &&
                    cached.size == skeleton.size &&
                    cached.name == skeleton.name
                ) {
                    return cached
                }
            }
        }
        val created = skeleton.toMediaItem()
        synchronized(materializedCache) {
            materializedCache[skeleton.path] = created
        }
        return created
    }

    companion object {
        private const val CACHE_CAPACITY = 64

        fun empty(): ViewerMediaList = ViewerMediaList(ArrayList(0))

        fun fromSkeletons(skeletons: List<MediaItemSkeleton>): ViewerMediaList =
            ViewerMediaList(ArrayList<Any>(skeletons))

        fun fromItems(items: List<MediaItem>): ViewerMediaList =
            if (items is ViewerMediaList) items.shallowCopy() else ViewerMediaList(ArrayList<Any>(items))
    }
}
