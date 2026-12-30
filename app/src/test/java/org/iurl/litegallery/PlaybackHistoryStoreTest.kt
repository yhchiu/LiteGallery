package org.iurl.litegallery

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class PlaybackHistoryStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
    private val index = db.mediaIndexDao()
    private val dao = db.playbackHistoryDao()
    private val folder = "/storage/emulated/0/Movies"
    private val video = MediaIndexEntity("video", 7, "$folder/a.mp4", folder, "a.mp4", 60_000,
        333, "video/mp4", 30_000, 64, 64, 11, 12, 1, 1)
    private val item = video.toMediaItemSkeleton().toMediaItem()
    private val progress = PlaybackProgress(6_000, 30_000, false)
    private val source = MediaIndexRepository.MediaStoreCheckpoint("external", "MEDIA:external_primary=v", 22, false)
    private var current = source
    private var enabled = true
    private var checks = 0
    private val store = PlaybackHistoryStore(db, { enabled }) { checks++; current }

    @Before
    fun setup() = runBlocking {
        index.upsertSyncState(MediaSyncStateEntity("external", source.version, 22, 1))
        index.upsertMedia(listOf(video, video.copy(mediaType = "image", path = "$folder/a.jpg")))
    }

    @After
    fun close() = db.close()

    private suspend fun PlaybackHistoryStore.recent(offset: Int) = page(offset)?.rows.orEmpty()

    private fun visit() = checkNotNull(store.open(item))

    private suspend fun save(): PlaybackHistoryStore.Visit {
        val visit = visit()
        assertNull(visit.load())
        assertTrue(visit.save(progress, 1))
        return visit
    }

    @Test
    fun offAndUnindexedOrRemoteInputsDoNotCheckTheSource() = runBlocking {
        enabled = false
        assertNull(store.open(item))
        assertTrue(store.recent(0).isEmpty())
        enabled = true
        assertNull(store.open(item.copy(id = 0)))
        assertNull(store.open(item.copy(path = "content://media/7")))
        assertNull(store.open(item.copy(path = "smb://server/share/file.mp4")))
        assertNull(store.open(item.copy(isVideo = false)))
        assertEquals(0, checks)
    }

    @Test
    fun followsVerifiedRenameButRejectsReusedIdsChangedContentAndRebuildGaps() = runBlocking {
        val oldVisit = save()
        index.deleteMediaByIds("video", listOf(item.id))
        assertTrue(store.recent(0).isEmpty())
        assertNull(visit().load())
        val renamed = video.copy(name = "b.mp4", path = "$folder/b.mp4")
        index.upsertMedia(listOf(renamed))
        assertEquals("b.mp4", store.recent(0).single().name)
        assertEquals(progress, store.open(renamed.toMediaItem())!!.load())
        assertNull(visit().load())
        for (replacement in listOf(video.copy(generationAdded = 19), video.copy(sizeBytes = 444),
            video.copy(dateModifiedMs = 61_000))) {
            index.upsertMedia(listOf(replacement))
            assertNull(store.open(replacement.toMediaItem())!!.load())
            assertFalse(oldVisit.save(progress, 2))
            assertTrue(store.recent(0).isEmpty())
        }
    }

    @Test
    fun staleOrRestrictedSourceCannotReadOrOverwriteEvenWithMatchingRoomState() = runBlocking {
        val visit = save()
        for (invalid in listOf(source.copy(limited = true), source.copy(generation = -1),
            source.copy(version = null), source.copy(version = "IMAGES:external_primary=v"),
            source.copy(version = "LIMITED:external_primary=v"))) {
            current = invalid
            index.upsertSyncState(MediaSyncStateEntity("external", current.version, current.generation, 1))
            assertNull(visit().load())
            assertFalse(visit.save(progress, 2))
            assertTrue(store.recent(0).isEmpty())
        }
        current = source
        assertNull(visit().load())
        assertTrue(store.recent(0).isEmpty())
        index.upsertSyncState(MediaSyncStateEntity("external", source.version, 22, 1))
        assertEquals(progress, visit().load())
        val changed = source.copy(version = "MEDIA:external_primary=other")
        current = changed
        index.upsertSyncState(MediaSyncStateEntity("external", changed.version, 22, 1))
        assertNull(visit().load())
        assertFalse(visit.save(progress, 2))
        assertEquals(1L, dao.entry(item.id)?.lastPlayedAtMs)
    }

    @Test
    fun clearFromAnotherScreenInvalidatesQueuedLoadsAndWritesEvenAfterReenable() = runBlocking {
        val loaded = save()
        val pending = visit()
        val settings = PlaybackHistoryStore(db, { false }) { error("No permission needed") }
        enabled = false
        settings.clearAll()
        enabled = true
        assertFalse(loaded.save(progress, 2))
        assertNull(pending.load())
        assertFalse(pending.save(progress, 3))
        assertNull(dao.entry(item.id))
        val next = save()
        val row = store.recent(0).single().history
        settings.remove(row.video.copy(generationAdded = 42))
        assertEquals(row, dao.entry(item.id))
        settings.remove(row.video)
        assertFalse(next.save(progress, 4))
        assertNull(dao.entry(item.id))
        assertEquals(2, index.getMediaCount())
    }

    @Test
    fun retainsOneHundredMostRecentAndPaginatesByPlaybackTime() = runBlocking {
        val rows = (10L..114L).map { video.copy(mediaStoreId = it, path = "$folder/$it.mp4") }
        index.upsertMedia(rows)
        for (v in rows) {
            val visit = checkNotNull(store.open(v.toMediaItem()))
            visit.load()
            assertTrue(visit.save(progress, v.mediaStoreId))
        }
        assertNull(dao.entry(14))
        assertTrue(checkNotNull(store.page(0)).hasNext)
        assertFalse(checkNotNull(store.page(80)).hasNext)
        assertNull(store.page(-20))
        assertNull(store.page(1))
        assertNull(store.page(100))
        assertEquals((114L downTo 15L).toList(),
            (0..80 step 20).flatMap { store.recent(it) }.map { it.history.video.mediaStoreId })
        assertTrue(store.recent(100).isEmpty())
        val end = PlaybackProgress(30_000, 30_000, true)
        val revisit = checkNotNull(store.open(rows[5].toMediaItem()))
        assertEquals(progress, revisit.load())
        assertTrue(revisit.save(end, 120))
        assertEquals(15L, store.recent(0).first().history.video.mediaStoreId)
        assertEquals(end, store.open(rows[5].toMediaItem())!!.load())
    }

    @Test
    fun localChangesOrLostPermissionsDuringReadsInvalidateResults() = runBlocking {
        save()
        var reads = 0
        val changes = PlaybackHistoryStore(db, { true }) {
            if (++reads % 2 == 0) db.publishedRevision.incrementAndGet()
            source
        }
        val visit = checkNotNull(changes.open(item))
        assertNull(visit.load())
        assertFalse(visit.save(progress, 2))
        assertTrue(changes.recent(0).isEmpty())
        val revoked = PlaybackHistoryStore(db, { true }) {
            if (++reads % 2 == 0) null else source
        }
        assertNull(revoked.open(item)!!.load())
        assertTrue(revoked.recent(0).isEmpty())
        assertEquals(1L, dao.entry(item.id)?.lastPlayedAtMs)
    }

    @Test
    fun validEmptyPageDiffersFromUnverifiedIndexAndExactPageHasNoNextButton() = runBlocking {
        assertEquals(PlaybackHistoryStore.Page(emptyList(), false), store.page(0))
        current = source.copy(generation = 23)
        assertNull(store.page(0))
        current = source
        val rows = (10L..30L).map { video.copy(mediaStoreId = it, path = "$folder/$it.mp4") }
        index.upsertMedia(rows)
        for (v in rows) {
            val visit = checkNotNull(store.open(v.toMediaItem()))
            visit.load()
            assertTrue(visit.save(progress, v.mediaStoreId))
        }
        val last = checkNotNull(store.page(20))
        assertEquals(1, last.rows.size)
        assertFalse(last.hasNext)
        store.remove(last.rows.single().history.video)
        assertFalse(checkNotNull(store.page(0)).hasNext)
        assertTrue(checkNotNull(store.page(20)).rows.isEmpty())
    }

    @Test
    fun tapRevalidatesHistoryIdentityAccessAndFileBeforeOpening() = runBlocking {
        save()
        val row = store.recent(0).single()
        assertEquals(video.toMediaItem(), store.resolve(row) { true })
        assertNull(store.resolve(row) { false })
        assertNull(store.resolve(row.copy(path = "content://external/7")) { error("Not a local path") })
        assertNull(store.resolve(row) { enabled = false; true })
        enabled = true
        assertNull(store.resolve(row) { current = source.copy(generation = 23); true })
        current = source
        index.upsertMedia(listOf(video.copy(generationAdded = 44)))
        assertNull(store.resolve(row) { error("Replacement must not be opened") })
        index.upsertMedia(listOf(video))
        store.clearAll()
        assertNull(store.resolve(row) { error("Deleted history must not be opened") })
    }

    @Test
    fun failedTransactionLeavesPriorPositionIntact() = runBlocking {
        val visit = save()
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER no_update BEFORE UPDATE ON playback_history
            BEGIN SELECT RAISE(ABORT, 'write failed'); END
        """.trimIndent())
        try {
            visit.save(progress.copy(positionMs = 8_000), 2)
            fail("Expected the database to reject the write")
        } catch (_: SQLiteException) {
            assertEquals(progress, visit().load())
        }
    }
}
