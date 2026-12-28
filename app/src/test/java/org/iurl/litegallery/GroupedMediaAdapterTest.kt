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
class GroupedMediaAdapterTest {

    @Test
    fun metadataHintReadsOneRowEvenInALargeGroupAndRechecksIdentityAfterReordering() {
        val adapter = GroupedMediaAdapter(onMediaClick = { _, _ -> })
        val target = media(7, "a")
        val changes = mutableListOf<Int>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                changes.add(positionStart)
            }
        })
        var reads = 0
        val rows = object : AbstractList<FolderDisplayItem>() {
            override val size = 100_001
            override fun get(index: Int): FolderDisplayItem {
                reads++
                check(index == 99_999)
                return target
            }
        }
        adapter.submitList(rows, bypassDiff = true)
        val item = target.skeleton.toMediaItem()
        adapter.notifyMetadataLoaded(item, 99_999)
        assertEquals(1, reads)
        adapter.submitList(listOf(header("Today"), media(3, "b"), target), bypassDiff = true)
        adapter.notifyMetadataLoaded(item, 1)
        adapter.notifyMetadataLoaded(item.copy(path = "/other/a.jpg"), 2)
        adapter.notifyMetadataLoaded(item.copy(isVideo = !item.isVideo), 2)
        assertEquals(listOf(99_999, 2), changes)
    }

    @Test
    fun releasingADestroyedGridDropsItsListAndLookupIndex() {
        val grouped = GroupedMediaAdapter(onMediaClick = { _, _ -> })
        val flat = MediaAdapter(onMediaClick = { _, _ -> })
        val row = media(1, "a")
        grouped.submitList(listOf(header("Today"), row), bypassDiff = true)
        flat.submitList(listOf(row.skeleton))
        assertEquals(1, grouped.positionOf(path("a"), 1))
        assertEquals(0, flat.positionOf(path("a"), 1))
        grouped.releaseItems()
        flat.releaseItems()
        assertEquals(0, grouped.itemCount)
        assertEquals(0, flat.itemCount)
        assertEquals(RecyclerView.NO_POSITION, grouped.positionOf(path("a"), 1))
        assertEquals(RecyclerView.NO_POSITION, flat.positionOf(path("a"), 1))
    }

    @Test
    fun positionOfCountsHeaders() {
        val adapter = GroupedMediaAdapter(onMediaClick = { _, _ -> })
        adapter.submitList(
            listOf(
                header("Today"),
                media(1, "a"),
                media(2, "b"),
                header("Yesterday"),
                media(3, "c")
            ),
            bypassDiff = true
        )

        assertEquals(1, adapter.positionOf(path("a"), 1))
        assertEquals(2, adapter.positionOf(path("b"), 2))
        assertEquals(4, adapter.positionOf(path("c"), 3))
        assertEquals(RecyclerView.NO_POSITION, adapter.positionOf(path("missing"), 99))
    }

    @Test
    fun positionOfRebuildsIndexForNewList() {
        val adapter = GroupedMediaAdapter(onMediaClick = { _, _ -> })
        adapter.submitList(listOf(header("Today"), media(1, "a")), bypassDiff = true)
        assertEquals(1, adapter.positionOf(path("a"), 1))

        adapter.submitList(listOf(header("Today"), media(2, "b"), media(1, "a")), bypassDiff = true)

        assertEquals(1, adapter.positionOf(path("b"), 2))
        assertEquals(2, adapter.positionOf(path("a"), 1))
    }

    @Test
    fun positionOfFallsBackToIdWhenPathIsUnknown() {
        val adapter = GroupedMediaAdapter(onMediaClick = { _, _ -> })
        adapter.submitList(listOf(header("Today"), media(1, "a")), bypassDiff = true)

        assertEquals(1, adapter.positionOf("content://media/a", 1))
    }

    @Test
    fun positionOfIsConstantTimeOnFiftyThousandItems() {
        val adapter = GroupedMediaAdapter(onMediaClick = { _, _ -> })
        val items = ArrayList<FolderDisplayItem>(LARGE_FOLDER + LARGE_FOLDER / 100)
        for (i in 0 until LARGE_FOLDER) {
            if (i % 100 == 0) items.add(header("Day ${i / 100}"))
            items.add(media(1_000_000L + i, "IMG_$i"))
        }
        adapter.submitList(items, bypassDiff = true)

        val started = System.nanoTime()
        for (position in items.indices.reversed()) {
            val item = items[position] as? FolderDisplayItem.Media ?: continue
            assertEquals(position, adapter.positionOf(item.skeleton.path, item.skeleton.id))
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("50k lookups took $elapsedMs ms", elapsedMs < 1_000)
    }

    private fun header(title: String) = FolderDisplayItem.Header(key = title, title = title, count = 0)

    private fun media(id: Long, name: String) = FolderDisplayItem.Media(
        skeleton = MediaItemSkeleton(
            id = id,
            path = path(name),
            name = "$name.jpg",
            dateModified = id,
            size = 1L,
            isVideo = false
        ),
        mediaIndex = 0
    )

    private fun path(name: String): String = "/media/$name.jpg"

    private companion object {
        const val LARGE_FOLDER = 50_000
    }
}
