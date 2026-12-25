package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerMediaListTest {

    @Test
    fun fromSkeletonsDoesNotMaterializeUnaccessedItemsAndCapsCache() {
        val skeletons = List(50_000) { i ->
            MediaItemSkeleton(
                id = 1_000L + i,
                path = "/photos/IMG_$i.jpg",
                name = "IMG_$i.jpg",
                dateModified = i.toLong(),
                size = 2048L,
                isVideo = false
            )
        }

        val list = ViewerMediaList.fromSkeletons(skeletons)

        assertEquals(50_000, list.size)
        assertEquals("/photos/IMG_49999.jpg", list.pathAt(49_999))
        assertEquals(49_999, list.indexOfPathDirect("/photos/IMG_49999.jpg"))
        // Direct path checks do not materialize any MediaItem instances.
        assertEquals(0, list.materializedCacheSize())

        // Reading 100 distinct items keeps the bounded cache at or below 64 entries.
        for (i in 0 until 100) {
            val item = list[i]
            assertEquals("IMG_$i.jpg", item.name)
        }
        assertTrue(list.materializedCacheSize() <= 64)
    }

    @Test
    fun setAtAndRemoveAtMutateInPlaceWithoutAffectingShallowCopy() {
        val skeletons = listOf(
            skeleton(1L, "a.jpg"),
            skeleton(2L, "b.jpg"),
            skeleton(3L, "c.jpg")
        )
        val original = ViewerMediaList.fromSkeletons(skeletons)
        val copy = original.shallowCopy()

        val renamed = original[1].copy(name = "renamed.jpg", path = "/photos/renamed.jpg")
        original.setAt(1, renamed)
        val removed = original.removeAt(0)

        assertEquals("/photos/a.jpg", removed.path)
        assertEquals(listOf("/photos/renamed.jpg", "/photos/c.jpg"), List(original.size) { original.pathAt(it) })
        assertEquals(listOf("/photos/a.jpg", "/photos/b.jpg", "/photos/c.jpg"), List(copy.size) { copy.pathAt(it) })
    }

    private fun skeleton(id: Long, name: String) = MediaItemSkeleton(
        id = id,
        path = "/photos/$name",
        name = name,
        dateModified = id,
        size = 100L,
        isVideo = false
    )
}
