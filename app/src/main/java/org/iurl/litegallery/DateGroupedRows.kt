package org.iurl.litegallery

import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * Date headers are the only insertions into the immutable, date-sorted source.
 * Keep one slot per adapter position and create a media row only when requested.
 * Both the grid and AsyncListDiffer can read a submitted list.
 */
internal class DateGroupedRows(
    private val items: List<MediaItemSkeleton>,
    private val sections: List<FastScrollSection>,
    headers: List<FolderDisplayItem.Header>
) : AbstractList<FolderDisplayItem>(), RandomAccess {
    override val size = items.size + sections.size
    private val rows = AtomicReferenceArray<FolderDisplayItem>(size)

    init {
        headers.forEachIndexed { index, header ->
            rows.set(sections[index].adapterPosition, header)
        }
    }

    override fun get(index: Int): FolderDisplayItem {
        rows.get(index)?.let { return it }
        val section = FastScrollSectionIndex.sectionIndex(sections, index)
        val mediaIndex = index - section - 1
        val row = FolderDisplayItem.Media(items[mediaIndex], mediaIndex)
        rows.set(index, row)
        return row
    }
}
