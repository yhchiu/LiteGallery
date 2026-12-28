package org.iurl.litegallery

import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaAdapterTest {

    @Test
    fun streamedPreviewSharesOneBufferAndReplacingItDoesNotClearTheSnapshot() {
        val adapter = MediaAdapter(onMediaClick = { _, _ -> })
        val page = arrayListOf(item("a"))
        val inserted = mutableListOf<Pair<Int, Int>>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                inserted.add(positionStart to itemCount)
            }
        })
        adapter.showFolderPreview(page)
        assertEquals(0, adapter.positionOf(path("a"), item("a").id))
        val rows = adapter.appendFolderPage(page, listOf(item("b"), item("c")), true)
        assertTrue(page === rows && rows === adapter.currentList)
        assertEquals(listOf(1 to 2), inserted)
        assertEquals(2, adapter.positionOf(path("c"), item("c").id))
        adapter.submitList(rows)
        adapter.removeSkeletonPaths(setOf(path("c")))
        adapter.submitList(emptyList())
        assertEquals(listOf(item("a"), item("b"), item("c")), rows)
        assertEquals(0, adapter.itemCount)
    }

    @Test
    fun finalOrHiddenDeltasDetachFromTheDisplayedPrefixAndRestartDoesNotMixResults() {
        val adapter = MediaAdapter(onMediaClick = { _, _ -> })
        val first = arrayListOf(item("a"))
        adapter.showFolderPreview(first)
        val hidden = adapter.appendFolderPage(first, listOf(item("b")), false)
        assertEquals(listOf(item("a")), adapter.currentList)
        val other = arrayListOf(item("other"))
        adapter.showFolderPreview(other)
        val complete = adapter.appendFolderPage(hidden, listOf(item("c")), false)
        assertTrue(hidden === complete)
        assertEquals(listOf(item("a"), item("b"), item("c")), complete)
        assertEquals(listOf(item("other")), adapter.currentList)
        adapter.releaseItems()
        assertEquals(1, other.size)
        assertEquals(1, first.size)
    }

    @Test
    fun selectionPayloadUsesMaintainedPathIndexAfterListMutations() {
        val adapter = MediaAdapter(onMediaClick = { _, _ -> })
        val changedPositions = mutableListOf<Int>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                repeat(itemCount) { offset ->
                    changedPositions.add(positionStart + offset)
                }
            }
        })

        adapter.submitList(listOf(item("a"), item("b")))
        adapter.appendSkeletons(listOf(item("c")))
        adapter.renameSkeleton(path("b"), item("renamed"))
        adapter.removeSkeletonPaths(setOf(path("a")))

        changedPositions.clear()
        adapter.notifySelectionChanged(listOf(path("renamed"), path("c"), path("missing")))

        assertEquals(listOf(0, 1), changedPositions)
    }

    @Test
    fun positionOfFollowsListMutations() {
        val adapter = MediaAdapter(onMediaClick = { _, _ -> })
        adapter.submitList(listOf(item("a"), item("b")))
        adapter.appendSkeletons(listOf(item("c")))
        adapter.renameSkeleton(path("b"), item("renamed").copy(id = item("b").id))
        adapter.removeSkeletonPaths(setOf(path("a")))

        assertEquals(0, adapter.positionOf(path("renamed"), item("b").id))
        assertEquals(1, adapter.positionOf(path("c"), item("c").id))
        assertEquals(RecyclerView.NO_POSITION, adapter.positionOf(path("a"), item("a").id))
    }

    @Test
    fun positionOfFallsBackToIdWhenPathBelongsToAnotherItem() {
        val adapter = MediaAdapter(onMediaClick = { _, _ -> })
        adapter.submitList(listOf(item("a"), item("b")))

        // Same id as "b", but a path the list does not know (e.g. content:// vs file path).
        assertEquals(1, adapter.positionOf("content://media/b", item("b").id))
        // Known path, but the id at that position is different: still searched by id.
        assertEquals(1, adapter.positionOf(path("a"), item("b").id))
    }

    @Test
    fun positionOfIsConstantTimeOnFiftyThousandItems() {
        val adapter = MediaAdapter(onMediaClick = { _, _ -> })
        val items = largeList(LARGE_FOLDER)
        adapter.submitList(items)

        // A linear scan would compare 50k x 50k = 2.5 billion ids here (several seconds);
        // the path index answers each lookup directly.
        val started = System.nanoTime()
        for (i in items.indices.reversed()) {
            assertEquals(i, adapter.positionOf(items[i].path, items[i].id))
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("50k lookups took $elapsedMs ms", elapsedMs < 1_000)
    }

    private fun largeList(count: Int): List<MediaItemSkeleton> =
        List(count) { i ->
            MediaItemSkeleton(
                id = 1_000_000L + i,
                path = "/storage/emulated/0/DCIM/Camera/IMG_$i.jpg",
                name = "IMG_$i.jpg",
                dateModified = i.toLong(),
                size = 1L,
                isVideo = false
            )
        }

    private fun item(name: String): MediaItemSkeleton =
        MediaItemSkeleton(
            id = name.hashCode().toLong(),
            path = path(name),
            name = "$name.jpg",
            dateModified = 1L,
            size = 1L,
            isVideo = false
        )

    private fun path(name: String): String = "/media/$name.jpg"

    private companion object {
        const val LARGE_FOLDER = 50_000
    }
}
