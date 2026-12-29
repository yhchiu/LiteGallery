package org.iurl.litegallery

/** A transient list of authorized folder references, created only for the order editor. */
internal class FolderOrderDraft(
    folders: List<MediaFolder>,
    val rules: HomeFolderRules,
    currentOrder: String
) {
    private val original: List<MediaFolder>
    private val items: MutableList<MediaFolder>
    private val moved = HashSet<String>()

    init {
        require(!rules.hiddenUnavailable && folders.none { it.indexing })
        val local = rules.visible(folders).filter { HomeFolderPreferences.eligible(it.path) }
        // Start the first edit from the familiar grid. Later edits resume the saved order.
        val order = if (local.any { it.path in rules.ranks }) HomeFolderSorter.SORT_CUSTOM else currentOrder
        original = HomeFolderSorter.sort(local, order, rules.pinned, rules.ranks)
        items = original.toMutableList()
    }

    val size: Int get() = items.size
    operator fun get(index: Int) = items[index]

    fun canMove(from: Int, to: Int) = from in items.indices && to in items.indices &&
        from != to && items[from].pinned == items[to].pinned

    fun move(from: Int, to: Int): Boolean {
        if (!canMove(from, to)) return false
        val item = items.removeAt(from)
        items.add(to, item)
        moved.add(item.path)
        return true
    }

    /** Run after confirmation on IO. Keep unchanged neighbors as anchors in each section. */
    fun changes(): List<FolderRankChange> {
        val split = items.indexOfFirst { !it.pinned }.let { if (it == -1) size else it }
        val result = ArrayList<FolderRankChange>()
        assignSection(0, split, result)
        assignSection(split, size, result)
        return result
    }

    private fun assignSection(start: Int, end: Int, result: MutableList<FolderRankChange>) {
        val changedOrder = (start until end).any { items[it].path != original[it].path }
        fun assign(i: Int, rank: Long) {
            val folder = items[i]
            val prior = rules.ranks[folder.path]
            if (rank != prior) result.add(FolderRankChange(folder.path, folder.pinned, prior, rank))
        }

        val mark = result.size
        var first = start
        var left = 0L
        for (i in start..end) {
            val right = if (i == end) Long.MAX_VALUE else {
                val path = items[i].path
                if (changedOrder && path in moved) continue
                rules.ranks[path] ?: continue
            }
            val count = i - first
            if (right < left || right - left <= count && count > 0) {
                // Tied neighbors or exhausted space. Rebalance only the affected section.
                result.subList(mark, result.size).clear()
                val step = Long.MAX_VALUE / (end - start + 1L)
                for (j in start until end) assign(j, step * (j - start + 1L))
                return
            }
            if (count > 0) {
                val step = (right - left) / (count + 1L)
                for (j in first until i) assign(j, left + step * (j - first + 1L))
            }
            left = right
            first = i + 1
        }
    }
}
