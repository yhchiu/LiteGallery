package org.iurl.litegallery

import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaViewerAdapterTest {

    @Test
    fun expandingTheFirstPageKeepsTheSelectedPhotoBoundAtItsNewPosition() {
        val adapter = MediaViewerAdapter(onMediaClick = {})
        adapter.submitList(listOf(item("b")))
        adapter.setActivePosition(0)
        val inserts = mutableListOf<Pair<Int, Int>>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                inserts.add(positionStart to itemCount)
            }
            override fun onChanged() = error("The current page should stay bound")
        })
        adapter.expandAroundTarget(ViewerMediaList.fromItems(listOf(item("a"), item("b"), item("c"))), 1)
        assertEquals(listOf(0 to 1, 2 to 1), inserts)
        assertEquals(1, adapter.getActivePositionForTest())
        assertEquals("b.jpg", adapter.getItem(1).name)
    }

    @Test
    fun removeItemAtFiresTargetedRemovalAndAdjustsActivePosition() {
        val adapter = MediaViewerAdapter(onMediaClick = {})
        val removedEvents = mutableListOf<Pair<Int, Int>>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                removedEvents.add(positionStart to itemCount)
            }
        })

        var commitRan = false
        adapter.submitList(listOf(item("a"), item("b"), item("c"))) { commitRan = true }
        assertEquals(true, commitRan)

        adapter.setActivePosition(2)
        adapter.removeItemAt(0)

        assertEquals(listOf(0 to 1), removedEvents)
        assertEquals(2, adapter.itemCount)
        assertEquals(listOf("b.jpg", "c.jpg"), adapter.currentList.map { it.name })
        assertEquals(1, adapter.getActivePositionForTest())

        adapter.removeItemAt(1)
        assertEquals(RecyclerView.NO_POSITION, adapter.getActivePositionForTest())
    }

    @Test
    fun updateItemAtFiresTargetedChangeWithoutReplacingWholeList() {
        val adapter = MediaViewerAdapter(onMediaClick = {})
        val changedEvents = mutableListOf<Pair<Int, Int>>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                changedEvents.add(positionStart to itemCount)
            }
        })

        adapter.submitList(listOf(item("a"), item("b")))
        changedEvents.clear()

        val renamed = item("renamed")
        adapter.updateItemAt(1, renamed)

        assertEquals(listOf(1 to 1), changedEvents)
        assertEquals("renamed.jpg", adapter.getItem(1).name)
    }

    @Test
    fun firstContentReadyListenerFiresAtMostOnce() {
        val adapter = MediaViewerAdapter(onMediaClick = {})
        var count = 0
        adapter.setOnFirstContentReadyListener { count++ }

        adapter.notifyFirstContentReady()
        adapter.notifyFirstContentReady()

        assertEquals(1, count)
    }

    private fun item(name: String) = MediaItem(
        id = name.hashCode().toLong(),
        name = "$name.jpg",
        path = "/photos/$name.jpg",
        dateModified = 1L,
        size = 100L,
        mimeType = "image/jpeg"
    )
}
