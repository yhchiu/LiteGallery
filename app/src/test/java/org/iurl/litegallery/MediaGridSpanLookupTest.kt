package org.iurl.litegallery

import androidx.recyclerview.widget.GridLayoutManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaGridSpanLookupTest {
    private val photo = MediaItemSkeleton(1, "/album/1.jpg", "1.jpg", 1, 1, false)

    @Test
    fun matchesGridLayoutManagerAcrossHeadersAndListChanges() {
        var items: List<FolderDisplayItem>? = null
        val lookup = MediaGridSpanLookup(3) { items }
        val reference = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) =
                if (items?.get(position) is FolderDisplayItem.Header) 3 else 1
        }
        fun verify() {
            for (i in 0 until (items?.size ?: 30)) {
                assertEquals(reference.getSpanSize(i), lookup.getSpanSize(i))
                assertEquals(reference.getSpanIndex(i, 3), lookup.getSpanIndex(i, 3))
                assertEquals(reference.getSpanGroupIndex(i, 3), lookup.getSpanGroupIndex(i, 3))
            }
        }
        verify()
        for (counts in listOf(listOf(4, 1, 3, 2, 9), listOf(2, 16, 1))) {
            items = buildList {
                counts.forEachIndexed { group, count ->
                    add(FolderDisplayItem.Header("g$group", "title", count))
                    repeat(count) { add(FolderDisplayItem.Media(photo, it)) }
                }
            }
            verify()
        }
        items = null
        verify()
    }

    @Test
    fun jumpToLastRowOnlyReadsTheGroupHeaders() {
        var reads = 0
        val items = object : AbstractList<FolderDisplayItem>() {
            override val size = 100_002
            override fun get(index: Int): FolderDisplayItem {
                reads++
                return if (index == 0 || index == 50_001) {
                    FolderDisplayItem.Header("$index", "group", 50_000)
                } else FolderDisplayItem.Media(photo, index)
            }
        }
        val lookup = MediaGridSpanLookup(3) { items }
        assertEquals(1, lookup.getSpanIndex(100_001, 3))
        assertEquals(33_335, lookup.getSpanGroupIndex(100_001, 3))
        assertTrue("Read $reads items on jump", reads <= 2)
    }
}
