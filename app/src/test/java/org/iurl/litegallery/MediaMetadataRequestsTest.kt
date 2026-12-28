package org.iurl.litegallery

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaMetadataRequestsTest {
    private val a = MediaItemSkeleton(7, "/first/a.jpg", "a.jpg", 100, 40, false)
    private val b = a.copy(path = "/second/a.jpg")
    private val c = a.copy(path = "/first/a.mp4", isVideo = true)
    private val cache = MediaMetadataCache

    @After
    fun clear() = cache.clear()

    @Test
    fun refreshesPositionDuringAnInFlightReadAndDiscardsReplacedItems() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val seen = mutableListOf<Int>()
        var reads = 0
        val requests = MediaMetadataRequests(this, {
            started.complete(Unit)
            release.await()
            reads++
            listOf(a.toMediaItem(), b.toMediaItem())
        }, { _, position -> seen.add(position) })
        requests.request(a, 4)
        requests.request(b, 2)
        started.await()
        requests.request(a, 19)
        requests.request(b.copy(id = 27), 3)
        release.complete(Unit)
        repeat(4) { yield() }
        assertEquals(listOf(19), seen)
        assertEquals(2, reads)
        assertNull(cache.get(b))
    }

    @Test
    fun sameIdAcrossPathsAndTypesIsBatchedOnceAndReorderedResultsStaySeparate() = runBlocking {
        val loaded = mutableListOf<MediaItem>()
        val reads = mutableListOf<List<String>>()
        val requests = MediaMetadataRequests(this, { paths ->
            reads.add(paths)
            listOf(c, b, a).map { it.toMediaItem() }
        }, { item, _ -> loaded.add(item) })
        listOf(a, b, a, c, a.copy(id = 0)).forEach { requests.request(it) }
        yield()
        yield()
        assertEquals(listOf(listOf(a.path, b.path, c.path)), reads)
        assertEquals(listOf(a, b, c).map { it.toMediaItem() }, loaded)
        for (row in listOf(a, b, c)) assertEquals(row.toMediaItem(), cache.get(row))
        val renamed = a.copy(path = "/first/new.jpg", name = "new.jpg", id = 10)
        cache.rename(a, renamed)
        cache.remove(c)
        assertNull(cache.get(a))
        assertNull(cache.get(c))
        assertEquals(b.toMediaItem(), cache.get(b))
        assertEquals(renamed.toMediaItem(), cache.get(renamed))
    }

    @Test
    fun replacementOrWrongCollectionDoesNotReuseOldDetails() {
        val item = a.toMediaItem()
        assertTrue(cache.putIfCurrent(a, item, cache.generation))
        for (other in listOf(b, a.copy(id = 8), a.copy(isVideo = true),
            a.copy(size = 41), a.copy(dateModified = 101))) {
            assertNull(cache.get(other))
            assertFalse(cache.putIfCurrent(other, item, cache.generation))
        }
        assertEquals(item, cache.get(a))
    }

    @Test
    fun oldQueryCannotRefillCacheOrNotifyAfterPermissionOrScreenReset() = runBlocking {
        for (global in listOf(true, false)) {
            val started = CompletableDeferred<Unit>()
            val read = CompletableDeferred<List<MediaItem>>()
            var notifications = 0
            val requests = MediaMetadataRequests(this, {
                started.complete(Unit)
                read.await()
            }, { _, _ -> notifications++ })
            requests.request(a)
            started.await()
            if (global) cache.clear() else requests.clear()
            read.complete(listOf(a.toMediaItem()))
            yield()
            assertNull(cache.get(a))
            assertEquals(0, notifications)
            requests.request(a)
            yield()
            yield()
            assertEquals(1, notifications)
            assertEquals(a.toMediaItem(), cache.get(a))
            cache.clear()
        }
    }

    @Test
    fun flingBoundsBacklogAndReadsNewestRowsInSmallBatches() = runBlocking {
        val reads = mutableListOf<List<String>>()
        val requests = MediaMetadataRequests(this, {
            reads.add(it)
            emptyList()
        }, { _, _ -> error("Unexpected row") })
        for (n in 1..1200) requests.request(a.copy(path = "/first/$n.jpg"))
        yield()
        yield()
        assertEquals(listOf(128, 128, 128, 128), reads.map { it.size })
        assertEquals("/first/1200.jpg", reads.last().last())
    }
}
