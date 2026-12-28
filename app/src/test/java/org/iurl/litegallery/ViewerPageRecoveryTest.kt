package org.iurl.litegallery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ViewerPageRecoveryTest {
    private val first = MediaItemSkeleton(10, "/album/z.jpg", "z.jpg", 2, 11, false)
    private val second = MediaItemSkeleton(11, "/album/a.jpg", "a.jpg", 1, 13, false)

    @Test
    fun replacementFirstScreenDropsTentativeRowsAndRestoresOrderLazily() = runBlocking {
        val pages = flowOf(
            LoadEvent.FirstScreen(listOf(first.copy(id = 9))),
            LoadEvent.Progress(listOf(second), 2, false),
            LoadEvent.FirstScreen(listOf(first)),
            LoadEvent.Progress(listOf(second), 2, true)
        )
        val restored = checkNotNull(pages.readViewerPages("name_asc") { it.last().id == first.id })
        assertEquals(2, restored.size)
        assertEquals(second.path, restored.pathAt(0))
        assertEquals(first.path, restored.pathAt(1))
        assertEquals(0, restored.materializedCacheSize())
    }

    @Test
    fun incompleteEmptyAndInvalidatedResultsAreNeverAttached() = runBlocking {
        val start = LoadEvent.FirstScreen(listOf(first))
        val end = LoadEvent.Progress(emptyList(), 1, true)
        assertNull(flowOf(start).readViewerPages("date_desc") { true })
        assertNull(flowOf(start, end.copy(totalLoaded = 2)).readViewerPages("date_desc") { true })
        assertNull(flowOf(start, end).readViewerPages("date_desc") { false })
        assertNull(flowOf(start, end, LoadEvent.FirstScreen(listOf(second))).readViewerPages("date_desc") { true })
        assertNull(flowOf(LoadEvent.FirstScreen(emptyList()), end.copy(totalLoaded = 0))
            .readViewerPages("date_desc") { true })
    }

    @Test
    fun cancellationPropagatesWithoutPublishingTheFirstPage() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                flowOf(LoadEvent.FirstScreen(listOf(first)), LoadEvent.Failed(CancellationException()))
                    .readViewerPages("date_desc") { true }
            }
        }
    }
}
