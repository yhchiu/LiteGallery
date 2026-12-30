package org.iurl.litegallery

internal data class FolderGridLayout(
    val sortOrder: String,
    val groupBy: FolderGroupBy,
    val viewMode: MediaAdapter.ViewMode,
    val spanCount: Int,
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int
) {
    fun valid() = widthPx > 0 && heightPx > 0 && spanCount > 0 && densityDpi > 0 &&
        when (sortOrder) {
            "date_desc", "date_asc", "name_asc", "name_desc", "size_desc", "size_asc" -> true
            else -> false
        }

    fun accepts(offset: Int) = offset > -heightPx && offset < heightPx
}

internal data class FolderScrollTarget(val adapterPosition: Int, val offsetPx: Int)

/** A short-lived view of an existing display. Never retained by a pending write. */
internal class FolderPositionGrid private constructor(
    val stamp: FolderIndexStamp,
    val display: FolderDisplayResult,
    val layout: FolderGridLayout
) {
    companion object {
        // Use the actual final page. The viewer cache deliberately drops stamps for other sorts.
        fun from(
            page: LoadEvent.Progress,
            display: FolderDisplayResult,
            layout: FolderGridLayout,
            filtered: Boolean
        ): FolderPositionGrid? {
            val stamp = page.stamp ?: return null
            if (filtered || !page.isFinal || page.totalLoaded <= 0 ||
                page.totalLoaded != display.sortedMediaItems.size || stamp.generation < 0 ||
                stamp.version.isNullOrBlank() || !layout.valid() ||
                display.isGrouped != (layout.groupBy != FolderGroupBy.NONE)) return null
            return FolderPositionGrid(stamp, display, layout)
        }
    }
}

internal object FolderAnchorResolver {
    fun mediaAt(display: FolderDisplayResult, position: Int): MediaItemSkeleton? =
        if (!display.isGrouped) display.sortedMediaItems.getOrNull(position)
        else (display.displayItems.getOrNull(position) as? FolderDisplayItem.Media)?.skeleton

    /** The hint is an adapter position, never a media index. Run the fallback off the UI thread. */
    fun resolve(
        grid: FolderPositionGrid,
        saved: FolderPosition,
        verified: MediaItemSkeleton,
        ensureActive: () -> Unit
    ): FolderScrollTarget? {
        val layout = grid.layout
        if (saved.sortOrder != layout.sortOrder || saved.groupBy != layout.groupBy.preferenceValue) return null
        val display = grid.display
        val position = if (mediaAt(display, saved.adapterHint) == verified) saved.adapterHint
            else find(grid, verified, ensureActive) ?: return null
        val offset = if (saved.viewMode == layout.viewMode.name && saved.spanCount == layout.spanCount &&
            saved.densityDpi == layout.densityDpi && saved.widthPx == layout.widthPx &&
            layout.accepts(saved.offsetPx)) saved.offsetPx else 0
        return FolderScrollTarget(position, offset)
    }

    private fun find(
        grid: FolderPositionGrid, target: MediaItemSkeleton, ensureActive: () -> Unit
    ): Int? {
        val display = grid.display
        // Other groupings can reorder even adjacent media. Their rows are already materialized.
        if (display.isGrouped && display.displayItems !is DateGroupedRows) {
            val rows = display.displayItems
            for (i in rows.indices) {
                if (i % 512 == 0) ensureActive()
                val row = rows[i] as? FolderDisplayItem.Media ?: continue
                if (row.skeleton.id == target.id && row.skeleton == target) return i
            }
            return null
        }
        val items = display.sortedMediaItems
        val sort = grid.layout.sortOrder
        val byDate = items is RandomAccess && (sort == "date_desc" || sort == "date_asc")
        val start = if (byDate) firstDateCandidate(items, target.dateModified, sort == "date_desc") else 0
        for (i in start until items.size) {
            if ((i - start) % 512 == 0) ensureActive()
            val item = items[i]
            if (byDate && item.dateModified != target.dateModified) break
            if (item.id != target.id || item != target) continue
            if (!display.isGrouped) return i
            // Section k starts at media index (header position - k). Count preceding headers
            // without dereferencing the lazy date rows between the hint and the target.
            val sections = display.fastScrollSections
            var low = 0
            var high = sections.size
            while (low < high) {
                val mid = (low + high).ushr(1)
                if (sections[mid].adapterPosition - mid <= i) low = mid + 1 else high = mid
            }
            return (i + low).takeIf { mediaAt(display, it) == target }
        }
        return null
    }

    // The builder guarantees monotone dates, but photos and videos can share a timestamp.
    // Find the first possible match without assuming an ID order within a timestamp.
    private fun firstDateCandidate(items: List<MediaItemSkeleton>, date: Long, descending: Boolean): Int {
        var low = 0
        var high = items.size
        while (low < high) {
            val mid = (low + high).ushr(1)
            val value = items[mid].dateModified
            val before = if (descending) value > date else value < date
            if (before) low = mid + 1 else high = mid
        }
        return low
    }
}
