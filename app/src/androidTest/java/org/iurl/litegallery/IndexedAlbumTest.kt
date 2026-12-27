package org.iurl.litegallery

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt in with -e indexedAlbumItems N on a stable, fully granted, primary-volume fixture. */
class IndexedAlbumTest {
    @Test
    fun indexedPagesMatchLiveAlbum() {
        val expected = InstrumentationRegistry.getArguments().getString("indexedAlbumItems")?.toIntOrNull() ?: 0
        assumeTrue(expected > 0)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"
        val repository = MediaIndexRepository(context)
        runBlocking {
            val summary = repository.getFolders().single { it.path == folder }
            val indexed = ArrayList<MediaItemSkeleton>(expected)
            var finished = false
            // Call the indexed path directly so a live fallback cannot mask a failure.
            check(repository.streamIndexedFolder(folder) { event ->
                check(!finished)
                when (event) {
                    is LoadEvent.FirstScreen -> {
                        check(indexed.isEmpty())
                        indexed.addAll(event.items)
                    }
                    is LoadEvent.Progress -> {
                        indexed.addAll(event.deltaItems)
                        check(indexed.size == event.totalLoaded)
                        finished = event.isFinal
                    }
                    is LoadEvent.Failed -> throw event.error
                }
            })
            check(finished && indexed.size == expected && summary.itemCount == expected)
            check(indexed.mapTo(HashSet()) { it.id }.size == expected)
            check(summary.totalSizeBytes == indexed.sumOf { it.size })
            check(summary.videoCount == indexed.count { it.isVideo })
            check(summary.imageCount == expected - summary.videoCount)
            check(indexed.any { it.path == summary.thumbnail && it.dateModified == indexed.first().dateModified })

            var position = 0
            finished = false
            MediaScanner(context).scanMediaInFolderStreamed(folder, useIndex = false).collect { event ->
                check(!finished)
                val batch = when (event) {
                    is LoadEvent.FirstScreen -> event.items
                    is LoadEvent.Progress -> {
                        finished = event.isFinal
                        event.deltaItems
                    }
                    is LoadEvent.Failed -> throw event.error
                }
                for (item in batch) {
                    check(indexed.getOrNull(position) == item) { "MediaStore mismatch at row $position" }
                    position++
                }
            }
            check(finished && position == expected)
        }
    }
}
