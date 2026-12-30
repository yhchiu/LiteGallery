package org.iurl.litegallery

import androidx.recyclerview.widget.GridLayoutManager
import java.lang.ref.WeakReference

/**
 * Jump to a grid row without walking every preceding photo. A grouped display
 * always starts with a header, whose count tells us where the next one is.
 */
internal class MediaGridSpanLookup(
    private val columns: Int,
    private val groupedItems: () -> List<FolderDisplayItem>?
) : GridLayoutManager.SpanSizeLookup() {
    private data class Header(val position: Int, val row: Int)

    // A detached RecyclerView can keep its layout manager after the adapter and
    // album snapshot are released. Only the identity of the current list is needed.
    private var indexedList: WeakReference<List<FolderDisplayItem>>? = null
    private val headers = ArrayList<Header>()

    override fun getSpanSize(position: Int): Int =
        if (groupedItems()?.getOrNull(position) is FolderDisplayItem.Header) columns else 1

    override fun getSpanIndex(position: Int, spanCount: Int): Int {
        val header = section(position) ?: return position % spanCount
        if (position == header.position) return 0
        return (position - header.position - 1) % spanCount
    }

    override fun getSpanGroupIndex(adapterPosition: Int, spanCount: Int): Int {
        val header = section(adapterPosition) ?: return adapterPosition / spanCount
        if (adapterPosition == header.position) return header.row
        return header.row + 1 + (adapterPosition - header.position - 1) / spanCount
    }

    // A section starts after exactly 'index' full-width headers, even
    // when the preceding grid row was partial.
    private fun headerTop(index: Int, mediaHeight: Int, headerHeight: Int) =
        (headers[index].row - index) * mediaHeight + index * headerHeight

    fun rowTop(position: Int, mediaHeight: Int, headerHeight: Int): Int {
        val index = headerIndex(position)
        if (index < 0) return position / columns * mediaHeight
        val header = headers[index]
        val top = headerTop(index, mediaHeight, headerHeight)
        if (position == header.position) return top
        return top + headerHeight + (position - header.position - 1) / columns * mediaHeight
    }

    fun targetAt(offset: Int, mediaHeight: Int, headerHeight: Int): FolderScrollTarget {
        var start = 0
        var remaining = offset
        if (ensureHeaders()) {
            var low = 0
            var high = headers.size
            while (low < high) {
                val mid = (low + high).ushr(1)
                val top = headerTop(mid, mediaHeight, headerHeight)
                if (top <= offset) low = mid + 1 else high = mid
            }
            val index = low - 1
            val header = headers[index]
            remaining -= headerTop(index, mediaHeight, headerHeight)
            if (remaining < headerHeight) return FolderScrollTarget(header.position, -remaining)
            remaining -= headerHeight
            start = header.position + 1
        }
        return FolderScrollTarget(start + remaining / mediaHeight * columns, -(remaining % mediaHeight))
    }

    private fun section(position: Int): Header? = headers.getOrNull(headerIndex(position))

    private fun headerIndex(position: Int): Int {
        if (!ensureHeaders()) return -1
        val index = headers.binarySearch { it.position.compareTo(position) }
        return if (index >= 0) index else -index - 2
    }

    private fun ensureHeaders(): Boolean {
        val list = groupedItems() ?: return false
        // AsyncListDiffer exposes a new immutable list on every commit.
        if (indexedList?.get() !== list) {
            headers.clear()
            indexedList = WeakReference(list)
            var start = 0
            var row = 0
            while (start < list.size) {
                val header = list[start] as FolderDisplayItem.Header
                headers.add(Header(start, row))
                start += 1 + header.count
                row += 1 + (header.count + columns - 1) / columns
            }
        }
        return headers.isNotEmpty()
    }
}
