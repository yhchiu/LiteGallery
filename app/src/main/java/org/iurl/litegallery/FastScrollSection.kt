package org.iurl.litegallery

data class FastScrollSection(
    val adapterPosition: Int,
    val title: String
)

object FastScrollSectionIndex {
    fun titleForPosition(sections: List<FastScrollSection>, position: Int): String? {
        return sections.getOrNull(sectionIndex(sections, position))?.title
    }

    internal fun sectionIndex(sections: List<FastScrollSection>, position: Int): Int {
        if (position < 0 || sections.isEmpty()) return -1

        var low = 0
        var high = sections.lastIndex
        var resultIndex = -1

        while (low <= high) {
            val mid = (low + high).ushr(1)
            if (sections[mid].adapterPosition <= position) {
                resultIndex = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }

        return resultIndex
    }
}
