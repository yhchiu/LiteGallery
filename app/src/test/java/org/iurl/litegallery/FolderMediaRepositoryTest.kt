package org.iurl.litegallery

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.Job

class FolderMediaRepositoryTest {

    @Test fun manualAlbumGetsCollectionAccessChecksButDoesNotPruneUnstarredRows() {
        val manual = FolderMediaRepository.newManualAlbumKey()
        val starred = FolderMediaRepository.newFavoritesKey()
        assertTrue(FolderMediaRepository.isSearchKey(manual))
        assertTrue(FolderMediaRepository.isCollectionKey(manual))
        assertFalse(FolderMediaRepository.isFavoritesKey(manual))
        assertTrue(FolderMediaRepository.isCollectionKey(starred))
        assertTrue(FolderMediaRepository.isFavoritesKey(starred))
        assertFalse(FolderMediaRepository.isCollectionKey(FolderMediaRepository.newSearchKey()))
    }

    @After
    fun tearDown() {
        FolderMediaRepository.clear()
    }

    @Test
    fun refreshCanReuseOnlyTheDisplayedCompleteGridInItsOriginalOrderAndGrouping() {
        val grid = listOf(skeleton(), skeleton(2, "b.jpg", "/photos/b.jpg"))
        val snapshot = FolderMediaRepository.SkeletonSnapshot("/photos", grid, true, "date_desc", FolderGroupBy.DATE)
        assertTrue(snapshot.matchesGrid(grid, "date_desc", FolderGroupBy.DATE))
        assertFalse(snapshot.matchesGrid(grid.toList(), "date_desc", FolderGroupBy.DATE))
        assertFalse(snapshot.matchesGrid(grid, "name_asc", FolderGroupBy.DATE))
        assertFalse(snapshot.matchesGrid(grid, "date_desc", FolderGroupBy.NONE))
        assertFalse(snapshot.copy(isComplete = false).matchesGrid(grid, "date_desc", FolderGroupBy.DATE))
    }

    @Test
    fun onlyUnmodifiedCompleteSnapshotsFromTheSamePublishedSourceAreReusable() {
        val stamp = FolderIndexStamp("MEDIA:same", 12, 6)
        val grid = listOf(skeleton(), skeleton(2, "b.jpg", "/photos/b.jpg"))
        val current = FolderMediaRepository.SkeletonSnapshot("/photos", grid, true, "date_desc",
            FolderGroupBy.DATE, stamp = stamp)
        assertTrue(current.reusableFor("/photos", stamp, 2))
        assertFalse(current.reusableFor("/other", stamp, 2))
        assertFalse(current.reusableFor("/photos", stamp, 1))
        assertFalse(current.reusableFor("/photos", stamp.copy(version = "IMAGES:same"), 2))
        assertFalse(current.reusableFor("/photos", stamp.copy(generation = 13), 2))
        assertFalse(current.reusableFor("/photos", stamp.copy(revision = 7), 2))
        assertFalse(current.copy(isComplete = false).reusableFor("/photos", stamp, 2))
        assertFalse(current.copy(sortOrder = "name_asc").reusableFor("/photos", stamp, 2))
        assertFalse(current.copy(stamp = null).reusableFor("/photos", stamp, 2))
    }

    @Test
    fun viewerHandoffCanPreserveAStampButLocalEditsAndReplacementsCannot() {
        val stamp = FolderIndexStamp("MEDIA:same", 12, 6)
        val grid = listOf(skeleton(), skeleton(2, "b.jpg", "/photos/b.jpg"))
        fun save() = FolderMediaRepository.putSkeleton("/photos", grid, sortOrder = "date_desc", stamp = stamp)
        fun read() = checkNotNull(FolderMediaRepository.getCompleteSkeleton("/photos")).stamp
        save()
        FolderMediaRepository.handOffToViewer("/photos", grid, "date_desc")
        assertEquals(stamp, read())
        FolderMediaRepository.handOffToViewer("/photos", grid.toList(), "date_desc")
        assertNull(read())
        save()
        FolderMediaRepository.removeItem("/photos", grid.first().path)
        assertNull(read())
        save()
        FolderMediaRepository.replaceItem("/photos", grid.first().path, item())
        assertNull(read())
        save()
        FolderMediaRepository.replaceSkeletonItems("/photos", grid)
        assertNull(read())
    }

    @Test
    fun viewerGetsTheSelectedItemBeforeLoadCompletesWithoutPublishingPartialResults() {
        val load = Job()
        val target = skeleton()
        FolderMediaRepository.put("/photos", listOf(item()))
        FolderMediaRepository.handOffWhileLoading("/photos", target, load)
        assertNull(FolderMediaRepository.get("/photos"))
        assertNull(FolderMediaRepository.getCompleteSkeleton("/photos"))
        assertNull(FolderMediaRepository.takePendingViewer("/other", target.path))
        assertNull(FolderMediaRepository.takePendingViewer("/photos", "/photos/b.jpg"))
        val pending = requireNotNull(FolderMediaRepository.takePendingViewer("/photos", target.path))
        assertSame(target, pending.target)
        assertSame(load, pending.load)
        assertNull(FolderMediaRepository.takePendingViewer("/photos", target.path))
        load.complete()
        val canceled = Job()
        FolderMediaRepository.handOffWhileLoading("/photos", target, canceled)
        canceled.cancel()
        assertNull(FolderMediaRepository.takePendingViewer("/photos", target.path))
    }

    @Test
    fun filteredViewerDoesNotOverwriteAlbumOrReuseAnotherSearch() {
        val grid = listOf(skeleton(), skeleton(2, "b.jpg", "/photos/b.jpg"))
        val key = FolderMediaRepository.newSearchKey()
        assertTrue(FolderMediaRepository.isSearchKey(key))
        assertFalse(FolderMediaRepository.isSearchKey("/photos"))
        FolderMediaRepository.handOffToViewer("/photos", grid)
        FolderMediaRepository.handOffToViewer(key, grid.takeLast(1))
        assertNull(FolderMediaRepository.getCompleteSkeleton(FolderMediaRepository.newSearchKey()))
        assertEquals(grid.last(), FolderMediaRepository.getCompleteSkeleton(key)?.items?.single())
        FolderMediaRepository.invalidate(key)
        assertSame(grid, FolderMediaRepository.getCompleteSkeleton("/photos")?.items)
    }

    @Test
    fun getReturnsCachedItemsForFolderAndTarget() {
        val items = listOf(
            item(name = "b.jpg", path = "/photos/b.jpg"),
            item(name = "a.jpg", path = "/photos/a.jpg")
        )

        FolderMediaRepository.put(
            folderPath = "/photos",
            items = items,
            includesDeferredMetadata = true,
            sortOrder = "name_desc",
            groupBy = FolderGroupBy.DATE
        )

        val snapshot = FolderMediaRepository.get("/photos", "/photos/a.jpg")

        assertEquals(items, snapshot?.items)
        assertEquals(true, snapshot?.includesDeferredMetadata)
        assertEquals("name_desc", snapshot?.sortOrder)
        assertEquals(FolderGroupBy.DATE, snapshot?.groupBy)
    }

    @Test
    fun handOffToViewerReplacesAnIncompleteSkeletonAndAnOlderFullSnapshot() {
        // A full snapshot from an earlier viewer rescan (newest first) and the incomplete
        // skeleton a folder search leaves behind.
        FolderMediaRepository.put(
            folderPath = "/photos",
            items = listOf(item(id = 2L, name = "b.jpg", path = "/photos/b.jpg"), item())
        )
        FolderMediaRepository.putSkeleton(
            folderPath = "/photos",
            items = listOf(skeleton()),
            isComplete = false
        )
        val folderInNameOrder = listOf(skeleton(), skeleton(id = 2L, name = "b.jpg", path = "/photos/b.jpg"))

        FolderMediaRepository.handOffToViewer("/photos", folderInNameOrder, "name_asc", FolderGroupBy.NONE)

        // The viewer reads get() first: it must now fall through to the handed-off list.
        assertNull(FolderMediaRepository.get("/photos", "/photos/b.jpg"))
        val snapshot = FolderMediaRepository.getCompleteSkeleton("/photos", "/photos/b.jpg")
        assertSame(folderInNameOrder, snapshot?.items)
        assertEquals("name_asc", snapshot?.sortOrder)
        assertEquals(FolderGroupBy.NONE, snapshot?.groupBy)
    }

    @Test
    fun removeItemDropsOnlyThatItemFromBothSnapshotsWithoutRecreatingOthers() {
        val a = item(id = 1L, name = "a.jpg", path = "/photos/a.jpg")
        val b = item(id = 2L, name = "b.jpg", path = "/photos/b.jpg")
        val c = item(id = 3L, name = "c.jpg", path = "/photos/c.jpg")
        FolderMediaRepository.put("/photos", listOf(a, b, c), sortOrder = "name_asc")
        val skeletons = listOf(skeleton(1L, "a.jpg", "/photos/a.jpg"), skeleton(2L, "b.jpg", "/photos/b.jpg"), skeleton(3L, "c.jpg", "/photos/c.jpg"))
        FolderMediaRepository.putSkeleton("/photos", skeletons, isComplete = true, sortOrder = "name_asc")

        FolderMediaRepository.removeItem("/photos", "/photos/b.jpg")

        val full = FolderMediaRepository.get("/photos")!!
        assertEquals(listOf(a, c), full.items)
        assertSame(a, full.items[0])
        assertEquals("name_asc", full.sortOrder)
        val skeleton = FolderMediaRepository.getCompleteSkeleton("/photos")!!
        assertEquals(listOf("/photos/a.jpg", "/photos/c.jpg"), skeleton.items.map { it.path })
        assertSame(skeletons[2], skeleton.items[1])
        assertEquals("name_asc", skeleton.sortOrder)
    }

    @Test
    fun removeItemDropsSnapshotsThatDoNotHoldThePathOrBecomeEmpty() {
        FolderMediaRepository.put("/photos", listOf(item(path = "/photos/a.jpg")))
        FolderMediaRepository.putSkeleton("/photos", listOf(skeleton(path = "/photos/other.jpg"), skeleton(id = 2L, path = "/photos/x.jpg")))

        FolderMediaRepository.removeItem("/photos", "/photos/a.jpg")

        // The full snapshot is now empty; the skeleton never held the path (out of step).
        assertNull(FolderMediaRepository.get("/photos"))
        assertNull(FolderMediaRepository.getSkeleton("/photos"))
    }

    @Test
    fun replaceItemSwapsOneItemInBothSnapshots() {
        val a = item(id = 1L, name = "a.jpg", path = "/photos/a.jpg")
        val b = item(id = 2L, name = "b.jpg", path = "/photos/b.jpg")
        FolderMediaRepository.put("/photos", listOf(a, b))
        val skeletons = listOf(skeleton(1L, "a.jpg", "/photos/a.jpg"), skeleton(2L, "b.jpg", "/photos/b.jpg"))
        FolderMediaRepository.putSkeleton("/photos", skeletons, isComplete = true)
        val renamed = b.copy(name = "renamed.jpg", path = "/photos/renamed.jpg")

        FolderMediaRepository.replaceItem("/photos", "/photos/b.jpg", renamed)

        val full = FolderMediaRepository.get("/photos")!!
        assertSame(a, full.items[0])
        assertSame(renamed, full.items[1])
        val skeleton = FolderMediaRepository.getCompleteSkeleton("/photos")!!
        assertSame(skeletons[0], skeleton.items[0])
        assertEquals("/photos/renamed.jpg", skeleton.items[1].path)
        assertEquals("renamed.jpg", skeleton.items[1].name)
        assertEquals(2L, skeleton.items[1].id)
    }

    @Test
    fun removingFromAFiftyThousandItemSnapshotKeepsEveryOtherItemInstance() {
        val skeletons = List(50_000) { i -> skeleton(id = i.toLong(), name = "IMG_$i.jpg", path = "/photos/IMG_$i.jpg") }
        FolderMediaRepository.putSkeleton("/photos", skeletons, isComplete = true)

        repeat(20) { i -> FolderMediaRepository.removeItem("/photos", "/photos/IMG_${i * 1000}.jpg") }

        val items = FolderMediaRepository.getCompleteSkeleton("/photos")!!.items
        assertEquals(49_980, items.size)
        assertSame(skeletons[1], items[0])
        assertSame(skeletons[49_999], items.last())
    }

    @Test
    fun getReturnsNullWhenTargetIsNotInSnapshot() {
        FolderMediaRepository.put(
            folderPath = "/photos",
            items = listOf(item(path = "/photos/a.jpg"))
        )

        assertNull(FolderMediaRepository.get("/photos", "/photos/missing.jpg"))
    }

    @Test
    fun replaceItemsKeepsExistingDisplayMetadata() {
        FolderMediaRepository.put(
            folderPath = "/photos",
            items = listOf(item(path = "/photos/a.jpg")),
            includesDeferredMetadata = true,
            sortOrder = "date_asc",
            groupBy = FolderGroupBy.TYPE
        )

        FolderMediaRepository.replaceItems(
            folderPath = "/photos",
            items = listOf(item(name = "renamed.jpg", path = "/photos/renamed.jpg"))
        )

        val snapshot = FolderMediaRepository.get("/photos", "/photos/renamed.jpg")
        assertEquals(listOf("renamed.jpg"), snapshot?.items?.map { it.name })
        assertEquals(true, snapshot?.includesDeferredMetadata)
        assertEquals("date_asc", snapshot?.sortOrder)
        assertEquals(FolderGroupBy.TYPE, snapshot?.groupBy)
    }

    @Test
    fun replaceItemsUpdatesSkeletonSnapshotWithoutCreatingFullSnapshot() {
        FolderMediaRepository.putSkeleton(
            folderPath = "/photos",
            items = listOf(skeleton(id = 7L, name = "a.jpg", path = "/photos/a.jpg")),
            sortOrder = "name_asc",
            groupBy = FolderGroupBy.NONE
        )

        FolderMediaRepository.replaceItems(
            folderPath = "/photos",
            items = listOf(item(id = 7L, name = "renamed.jpg", path = "/photos/renamed.jpg"))
        )

        assertNull(FolderMediaRepository.get("/photos", "/photos/renamed.jpg"))
        val skeletonSnapshot = FolderMediaRepository.getSkeleton("/photos")
        assertEquals(listOf("renamed.jpg"), skeletonSnapshot?.items?.map { it.name })
        assertEquals("name_asc", skeletonSnapshot?.sortOrder)
        assertEquals(FolderGroupBy.NONE, skeletonSnapshot?.groupBy)
    }

    @Test
    fun getCompleteSkeletonReturnsNullForIncompleteSnapshot() {
        FolderMediaRepository.putSkeleton(
            folderPath = "/photos",
            items = listOf(skeleton(path = "/photos/a.jpg")),
            isComplete = false
        )

        assertNotNull(FolderMediaRepository.getSkeleton("/photos"))
        assertNull(FolderMediaRepository.getCompleteSkeleton("/photos", "/photos/a.jpg"))
    }

    @Test
    fun getCompleteSkeletonRequiresTargetPathWhenProvided() {
        FolderMediaRepository.putSkeleton(
            folderPath = "/photos",
            items = listOf(skeleton(path = "/photos/a.jpg")),
            isComplete = true
        )

        assertNotNull(FolderMediaRepository.getCompleteSkeleton("/photos", "/photos/a.jpg"))
        assertNull(FolderMediaRepository.getCompleteSkeleton("/photos", "/photos/missing.jpg"))
    }

    @Test
    fun replaceItemsPreservesIncompleteSkeletonSnapshot() {
        FolderMediaRepository.putSkeleton(
            folderPath = "/photos",
            items = listOf(skeleton(id = 7L, path = "/photos/a.jpg")),
            isComplete = false
        )

        FolderMediaRepository.replaceItems(
            folderPath = "/photos",
            items = listOf(item(id = 7L, name = "renamed.jpg", path = "/photos/renamed.jpg"))
        )

        val skeletonSnapshot = FolderMediaRepository.getSkeleton("/photos")
        assertEquals(listOf("renamed.jpg"), skeletonSnapshot?.items?.map { it.name })
        assertEquals(false, skeletonSnapshot?.isComplete)
        assertNull(FolderMediaRepository.getCompleteSkeleton("/photos", "/photos/renamed.jpg"))
    }

    private fun item(
        id: Long = 1L,
        name: String = "a.jpg",
        path: String = "/photos/a.jpg",
        mimeType: String = "image/jpeg"
    ): MediaItem {
        return MediaItem(
            id = id,
            name = name,
            path = path,
            dateModified = 1L,
            size = 100L,
            mimeType = mimeType
        )
    }

    private fun skeleton(
        id: Long = 1L,
        name: String = "a.jpg",
        path: String = "/photos/a.jpg"
    ): MediaItemSkeleton {
        return MediaItemSkeleton(
            id = id,
            name = name,
            path = path,
            dateModified = 1L,
            size = 100L,
            isVideo = false
        )
    }
}
