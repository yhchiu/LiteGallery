package org.iurl.litegallery

import java.math.BigInteger
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class MediaSelectionTest {
    private fun row(i: Int, size: Long) =
        MediaItemSkeleton(i + 1L, "/a/$i", "$i.jpg", 1000, size, false)

    private fun scope(items: List<MediaItemSkeleton>): SelectionScope {
        val labels = FolderDisplayLabels("?", "?", "photo", "video", "other") { it.toString() }
        val result = FolderDisplayBuilder.build(items, "date_desc", FolderGroupBy.NONE, labels)
        return SelectionScope(result.sortedMediaItems, result.stats, 1, LocalMediaAccess.MEDIA, 2L)
    }

    @Test fun exhaustiveAndRandomActionsAgreeWithAnExplicitSet() {
        val source = scope(listOf(0L, -1L, 5_000_000_000L, 1L, 37L, 91L).mapIndexed(::row))
        val selection = MediaSelection(source)
        val expected = mutableSetOf<Int>()
        fun checkState() {
            val selected = expected.sorted().map { source.items[it] }
            assertEquals(expected.size, selection.count)
            assertEquals(expected.size == source.items.size, selection.isAllSelected)
            assertEquals(selected.count { it.size <= 0 }, selection.unknownSizeCount)
            assertEquals(selected.sumOf { it.size.coerceAtLeast(0L) }, selection.knownBytes)
            for (i in source.items.indices) assertEquals(i in expected, selection.contains(i))
            assertEquals(selected, selection.selectedItems(expected.size))
            if (expected.isNotEmpty()) assertNull(selection.selectedItems(expected.size - 1))
        }
        fun all(on: Boolean) {
            selection.selectAll(on)
            expected.clear()
            if (on) expected.addAll(source.items.indices)
            checkState()
        }
        fun toggle(i: Int) {
            selection.toggle(i)
            if (!expected.add(i)) expected.remove(i)
            checkState()
        }
        for (mask in 0 until (1 shl source.items.size)) {
            for (on in listOf(false, true)) {
                all(on)
                for (i in source.items.indices) if (mask and (1 shl i) != 0) toggle(i)
            }
        }
        val random = Random(71)
        repeat(3000) {
            when (val action = random.nextInt(-2, source.items.size)) {
                -2 -> all(false)
                -1 -> all(true)
                else -> toggle(action)
            }
        }
    }

    @Test fun handlesOverflowAndRecoversExactSizesWhenExcluding() {
        val source = scope(listOf(Long.MAX_VALUE, 11L, Long.MAX_VALUE, 0L).mapIndexed(::row))
        val selection = MediaSelection(source)
        val total = BigInteger.valueOf(Long.MAX_VALUE) * BigInteger.TWO + BigInteger.valueOf(11)
        selection.selectAll(true)
        assertEquals(total, selection.oversizedTotal)
        assertEquals(Long.MAX_VALUE, selection.knownBytes)
        source.items.indices.filter { source.items[it].size == Long.MAX_VALUE }.forEach(selection::toggle)
        assertEquals(11L, selection.knownBytes)
        assertNull(selection.oversizedTotal)
        assertEquals(1, selection.unknownSizeCount)
        selection.selectAll(false)
        source.items.indices.filter { source.items[it].size > 0 }.forEach(selection::toggle)
        assertEquals(total, selection.oversizedTotal)
    }

    @Test fun selectAllNeverEnumeratesOrCopiesTheResult() {
        var reads = 0
        val rows = object : AbstractList<MediaItemSkeleton>() {
            override val size = 100_000
            override fun get(index: Int): MediaItemSkeleton {
                reads++
                return row(index, 100_000)
            }
        }
        val stats = FolderDisplayStats(rows.size, 10_000_000_000, 0)
        val source = SelectionScope(rows, stats, 4, LocalMediaAccess.IMAGES, 3)
        val selection = MediaSelection(source)
        repeat(100) {
            selection.selectAll(true)
            assertTrue(selection.contains(99_999))
            assertEquals(10_000_000_000, selection.knownBytes)
            assertNull(selection.selectedItems(100))
            selection.selectAll(false)
        }
        assertEquals(0, reads)
        selection.selectAll(true)
        selection.toggle(84_000)
        assertEquals(1, reads)
        assertEquals(99_999, selection.count)
        assertEquals(9_999_900_000, selection.knownBytes)
        assertFalse(selection.contains(84_000))
        assertFalse(selection.contains(-1))
        assertFalse(selection.contains(100_000))
    }

    @Test fun sameContentsDoNotAuthorizeANewSnapshot() {
        val a = scope(listOf(row(0, 10)))
        assertTrue(a.matches(a))
        assertFalse(a.matches(scope(a.items.toList())))
        assertFalse(a.matches(SelectionScope(a.items, a.stats, 2, a.access, 2)))
        assertFalse(a.matches(SelectionScope(a.items, a.stats, 1, LocalMediaAccess.LIMITED, 2)))
        assertFalse(a.matches(SelectionScope(a.items, a.stats, 1, a.access, 3)))
        assertFalse(a.matches(SelectionScope(a.items, a.stats, 1, a.access, 2, 3)))
    }
}
