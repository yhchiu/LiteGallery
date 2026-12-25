package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.FileSystemException
import java.nio.file.Files

class MediaPathMatcherTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun exactPathMatchesWithoutCanonicalizing() {
        var calls = 0
        val items = listOf(item("/storage/emulated/0/DCIM/a.jpg"), item("/storage/emulated/0/DCIM/b.jpg"))

        val index = MediaPathMatcher.indexOfPath(items, "/storage/emulated/0/DCIM/b.jpg") { calls++; it }

        assertEquals(1, index)
        assertEquals(0, calls)
    }

    @Test
    fun pathWrittenDifferentlyMatchesByCanonicalPath() {
        val aliases = mapOf("/sdcard/DCIM/b.jpg" to "/storage/emulated/0/DCIM/b.jpg")
        val items = listOf(item("/storage/emulated/0/DCIM/a.jpg"), item("/storage/emulated/0/DCIM/b.jpg"))

        val index = MediaPathMatcher.indexOfPath(items, "/sdcard/DCIM/b.jpg") { aliases[it] ?: it }

        assertEquals(1, index)
    }

    @Test
    fun onlyItemsWithTheTargetFileNameAreCanonicalizedInAFiftyThousandItemFolder() {
        val canonicalized = mutableListOf<String>()
        val items = List(50_000) { i -> item("/storage/emulated/0/DCIM/IMG_$i.jpg") }

        val index = MediaPathMatcher.indexOfPath(items, "/sdcard/DCIM/IMG_49999.jpg") { path ->
            canonicalized.add(path)
            path.replace("/sdcard/", "/storage/emulated/0/")
        }

        assertEquals(49_999, index)
        // The target once, and the single item with that file name; not 50k file system calls.
        assertEquals(listOf("/sdcard/DCIM/IMG_49999.jpg", "/storage/emulated/0/DCIM/IMG_49999.jpg"), canonicalized)
    }

    @Test
    fun missingFileCanonicalizesNoItemWithAnotherName() {
        var calls = 0
        val items = List(1_000) { i -> item("/storage/emulated/0/DCIM/IMG_$i.jpg") }

        assertEquals(-1, MediaPathMatcher.indexOfPath(items, "/sdcard/DCIM/other.jpg") { calls++; it })
        assertEquals(1, calls)
    }

    @Test
    fun matchesThroughARealSymlinkedFolder() {
        val realFolder = temp.newFolder("storage", "DCIM")
        val photo = File(realFolder, "a.jpg").apply { writeText("x") }
        val link = File(temp.root, "sdcard").toPath()
        try {
            Files.createSymbolicLink(link, realFolder.parentFile!!.toPath())
        } catch (e: FileSystemException) {
            assumeNoException("OS environment does not permit creating symlinks", e)
        } catch (e: UnsupportedOperationException) {
            assumeNoException("Filesystem does not support symlinks", e)
        }
        val items = listOf(item(File(realFolder, "z.jpg").path), item(photo.canonicalPath))

        val index = MediaPathMatcher.indexOfPath(items, "$link/DCIM/a.jpg")

        assertEquals(1, index)
    }

    @Test
    fun fileNameMustBeTheWholeLastSegment() {
        assertTrue(MediaPathMatcher.hasFileName("/a/b.jpg", "b.jpg"))
        assertTrue(MediaPathMatcher.hasFileName("b.jpg", "b.jpg"))
        assertFalse(MediaPathMatcher.hasFileName("/a/ab.jpg", "b.jpg"))
        assertFalse(MediaPathMatcher.hasFileName("/a/b.jpg.bak", "b.jpg"))
    }

    @Test
    fun hintIndexResolvesInConstantTimeWithoutMaterializingSkeletons() {
        val skeletons = List(50_000) { i ->
            MediaItemSkeleton(
                id = i.toLong(),
                path = "/storage/emulated/0/DCIM/IMG_$i.jpg",
                name = "IMG_$i.jpg",
                dateModified = i.toLong(),
                size = 1L,
                isVideo = false
            )
        }
        val viewerList = ViewerMediaList.fromSkeletons(skeletons)
        var canonicalCalls = 0

        val hit = MediaPathMatcher.indexOfPath(
            viewerList,
            "/storage/emulated/0/DCIM/IMG_49999.jpg",
            hintIndex = 49_999
        ) { canonicalCalls++; it }
        val wrongHint = MediaPathMatcher.indexOfPath(
            viewerList,
            "/storage/emulated/0/DCIM/IMG_12345.jpg",
            hintIndex = 0
        ) { canonicalCalls++; it }

        assertEquals(49_999, hit)
        assertEquals(12_345, wrongHint)
        assertEquals(0, canonicalCalls)
        assertEquals(0, viewerList.materializedCacheSize())
    }

    private fun item(path: String) = MediaItem(
        id = path.hashCode().toLong(),
        name = path.substringAfterLast('/'),
        path = path,
        dateModified = 1L,
        size = 1L,
        mimeType = "image/jpeg"
    )
}
