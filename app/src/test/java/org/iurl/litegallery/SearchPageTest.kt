package org.iurl.litegallery

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPageTest {
    private val labels = FolderDisplayLabels("?", "?", "photo", "video", "other") { it.toString() }
    private val first = MediaItemSkeleton(1L, "/z.jpg", "z.jpg", 2, 13, false)
    private val second = MediaItemSkeleton(2L, "/a.mp4", "a.mp4", 1, 17, true)
    private val start = LoadEvent.FirstScreen(listOf(first))
    private val end = LoadEvent.Progress(listOf(second), 2, true)

    @Test
    fun searchMatchesGeneralBuilderAcrossMonthsTiesUnknownDatesAndOrderChanges() {
        val day = 86_400_000L
        val ordered = listOf(
            first.copy(dateModified = 400 * day), second.copy(dateModified = 400 * day),
            first.copy(dateModified = 399 * day), second.copy(dateModified = 398 * day),
            second.copy(dateModified = 80 * day, size = -1), first.copy(dateModified = 0),
            second.copy(dateModified = -1)
        )
        for (items in listOf(ordered, ordered.reversed(), ordered + first, emptyList())) {
            for (sort in listOf("date_desc", "date_asc", "size_desc", "name_asc")) {
                for (group in FolderGroupBy.entries) {
                    val reference = FolderDisplayBuilder.build(items, sort, group, labels)
                    val actual = FolderDisplayBuilder.buildSearch(items, sort, group, labels) {}
                    assertEquals(reference, actual)
                    if (items === ordered && sort == "date_desc" && group == FolderGroupBy.NONE) {
                        assertSame(items, actual.sortedMediaItems)
                    }
                }
            }
        }
    }

    @Test
    fun flatDateSearchReadsEachRowOnceAndStillChecksCancellation() {
        var reads = 0
        val rows = object : AbstractList<MediaItemSkeleton>() {
            override val size = 10_000
            override fun get(index: Int): MediaItemSkeleton {
                reads++
                return first
            }
        }
        val result = FolderDisplayBuilder.buildSearch(rows, "date_desc", FolderGroupBy.NONE, labels) {}
        assertEquals(rows.size, reads)
        assertSame(rows, result.sortedMediaItems)
        assertEquals(FolderDisplayStats(rows.size, rows.size * first.size, 0), result.stats)
        reads = 0
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            FolderDisplayBuilder.buildSearch(rows, "date_desc", FolderGroupBy.NONE, labels) {
                if (reads > 0) throw kotlinx.coroutines.CancellationException("superseded search")
            }
        }
        assertTrue(reads in 1..512)
    }

    @Test
    fun retryReplacesTentativeRowsAndSharesTheFinalListWithTheFlatGrid() = runBlocking {
        val events = listOf(
            LoadEvent.FirstScreen(listOf(first.copy(id = 9))),
            LoadEvent.Progress(listOf(second), 2, false),
            start, end
        )
        val pages = flowOf(*events.toTypedArray()).prepareSearchPages("date_desc", FolderGroupBy.NONE, labels) { 11L }
            .toList()
        assertEquals(events, pages.map { it.event })
        pages.dropLast(1).forEach { assertNull(it.snapshot) }
        val snapshot = checkNotNull(pages.last().snapshot)
        val result = snapshot.displayFor("date_desc", FolderGroupBy.NONE)
        assertEquals(11L, snapshot.revision)
        assertEquals(listOf(first, second), snapshot.items)
        assertSame(snapshot.items, result.sortedMediaItems)
        assertEquals(FolderDisplayStats(2, 30L, 1), result.stats)
    }

    @Test
    fun changedDisplayOptionsRebuildFromTheSameRows() = runBlocking {
        val pages = flowOf(start, end).prepareSearchPages("date_desc", FolderGroupBy.NONE, labels) { 0L }
        val snapshot = checkNotNull(pages.toList().last().snapshot)
        val result = snapshot.displayFor("name_asc", FolderGroupBy.TYPE)
        assertTrue(result.isGrouped)
        assertEquals(listOf(second, first), result.sortedMediaItems)
        assertSame(snapshot.items, snapshot.displayFor("date_desc", FolderGroupBy.NONE).sortedMediaItems)
    }

    @Test
    fun failedOrInconsistentPagesCannotPublishACompleteSnapshot() {
        val failed = LoadEvent.Failed(IllegalStateException())
        val pages = runBlocking {
            flowOf(start, failed).prepareSearchPages("date_desc", FolderGroupBy.NONE, labels) { 0L }.toList()
        }
        assertSame(failed, pages.last().event)
        assertNull(pages.last().snapshot)
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                flowOf(start, end.copy(totalLoaded = 3))
                    .prepareSearchPages("date_desc", FolderGroupBy.NONE, labels) { 0L }.toList()
            }
        }
    }

    @Test
    fun firstPageIsAvailableBeforeCompletionAndCancellationStopsTheReader() = runBlocking {
        val stopped = CompletableDeferred<Unit>()
        val source = flow {
            try {
                emit(start)
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        withTimeout(5_000) {
            val firstPage = source.prepareSearchPages("date_desc", FolderGroupBy.NONE, labels) { 0L }.take(1).toList().single()
            assertSame(start, firstPage.event)
            assertNull(firstPage.snapshot)
            stopped.await()
        }
    }
}
