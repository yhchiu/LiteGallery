package org.iurl.litegallery

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.util.RandomAccess

class FolderAnchorResolverTest {
    private val labels = FolderDisplayLabels("?", "?", "photo", "video", "other") { it.toString() }
    private val stamp = FolderIndexStamp("MEDIA:external_primary=test", 99, 0)
    private val layout = FolderGridLayout("date_desc", FolderGroupBy.DATE, MediaAdapter.ViewMode.GRID,
        3, 720, 1040, 320)

    private fun item(i: Int) = MediaItemSkeleton(i + 1L, "/test/$i", "${'a' + i % 5}-$i",
        (1_700_000_000L - i * 86_400L) * 1000L, (i * 31L) % 101, i % 2 == 0)

    private fun makeGrid(items: List<MediaItemSkeleton>, format: FolderGridLayout): FolderPositionGrid {
        val page = LoadEvent.Progress(emptyList(), items.size, true, stamp)
        val result = FolderDisplayBuilder.build(items, format.sortOrder, format.groupBy, labels)
        return checkNotNull(FolderPositionGrid.from(page, result, format, filtered = false))
    }

    private fun saved(target: MediaItemSkeleton, format: FolderGridLayout, hint: Int) =
        FolderPosition("/test", checkNotNull(stamp.version), if (target.isVideo) "video" else "image",
            target.id, 10, hint, -28, format.sortOrder, format.groupBy.preferenceValue, "GRID", 3, 720, 320, 100)

    @Test
    fun hintsAndShiftedRowsMatchTheActualAdapterAcrossAllSortsAndGroups() {
        val items = List(119, ::item)
        for (sort in listOf("date_desc", "date_asc", "name_asc", "name_desc", "size_asc", "size_desc")) {
            for (group in FolderGroupBy.entries) {
                val format = layout.copy(sortOrder = sort, groupBy = group)
                val grid = makeGrid(items, format)
                val display = grid.display
                val size = if (display.isGrouped) display.displayItems.size else items.size
                val seen = mutableSetOf<Long>()
                for (i in 0 until size) {
                    val target = FolderAnchorResolver.mediaAt(display, i) ?: continue
                    assertTrue(seen.add(target.id))
                    val expected = FolderScrollTarget(i, -28)
                    val exact = saved(target, format, i)
                    assertEquals(expected, FolderAnchorResolver.resolve(grid, exact, target) { error("hint missed") })
                    val shifted = exact.copy(adapterHint = (i + 7) % size)
                    assertEquals(expected, FolderAnchorResolver.resolve(grid, shifted, target) {})
                }
                assertEquals(items.size, seen.size)
            }
        }
    }

    @Test
    fun dateLookupAvoidsMaterializingSkippedRowsAndCanBeCancelled() {
        val size = 100_000
        val data = List(size) { item(it).copy(dateModified = 1_700_000_000_000L - it * 3_600_000L) }
        var reads = 0
        val tracked = object : AbstractList<MediaItemSkeleton>(), RandomAccess {
            override val size = data.size
            override fun get(index: Int): MediaItemSkeleton {
                reads++
                return data[index]
            }
        }
        val grid = makeGrid(tracked, layout)
        assertTrue(grid.display.displayItems is DateGroupedRows)
        val target = data.last()
        val stale = saved(target, layout, 0)
        reads = 0
        val restored = FolderAnchorResolver.resolve(grid, stale, target) {}
        assertEquals(FolderScrollTarget(grid.display.displayItems.lastIndex, -28), restored)
        assertTrue(reads in size..size + 1) // Only the skeleton scan and the final lazy row.
        reads = 0
        assertThrows(CancellationException::class.java) {
            FolderAnchorResolver.resolve(grid, stale, target) {
                if (reads >= 512) throw CancellationException()
            }
        }
        assertEquals(512, reads)
    }
}
