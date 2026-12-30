package org.iurl.litegallery

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.iurl.litegallery.MediaChangeCoordinator.Outcome
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaChangeCoordinatorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
    private val dao = db.mediaChangeDao()
    private val favorites = db.favoriteDao()
    private val changes = MediaChangeCoordinator(db)
    private val photo = FavoriteIdentity("external_primary", "v1", "image", 8, 40, 4000, 5000)
    private val video = photo.copy(mediaType = "video", mediaStoreId = 2)
    private val original = FavoriteEntity(photo, 1000)
    private val folder = "/storage/emulated/0/Pictures"
    private val version = "MEDIA:external_primary=v1"
    private val position = FolderPosition(folder, version, "image", 8, 40, 13, 1,
        "date_desc", "none", "GRID", 3, 720, 320, 1)

    @After fun close() = db.close()

    private suspend fun find(key: FavoriteIdentity = photo) =
        favorites.find(key.volumeName, key.sourceVersion, key.mediaType, key.mediaStoreId, key.generationAdded)

    private suspend fun prepare(action: MediaChangeAction, key: FavoriteIdentity = photo) =
        checkNotNull(changes.prepare(key, action))

    private fun cover(key: FavoriteIdentity) =
        checkNotNull(FolderCoverRef.create(key.volumeName, key.mediaStoreId, key.generationAdded, key.sourceVersion)).encode()

    @Test fun nonFavoriteCreatesNoJournalOrRevision() = runBlocking {
        assertNull(changes.prepare(photo, MediaChangeAction.RENAME))
        assertTrue(dao.unresolved("").isEmpty())
        assertEquals(0L, db.favoriteRevision.get())
    }

    @Test fun cancelledAndReplayedActionsCannotChangeALaterFavorite() = runBlocking {
        favorites.insert(original)
        val first = prepare(MediaChangeAction.DELETE)
        assertEquals("pending", find()?.state)
        assertTrue(changes.resolve(first, Outcome.Cancelled))
        assertEquals(original, find())
        val next = prepare(MediaChangeAction.TRASH)
        assertFalse(changes.resolve(first, Outcome.Deleted))
        assertFalse(changes.resolve(next, Outcome.Deleted))
        assertTrue(changes.resolve(next, Outcome.Observed(photo, true)))
        val trashed = checkNotNull(find())
        assertNotNull(trashed.trashKey)
        val failed = prepare(MediaChangeAction.PURGE)
        assertTrue(changes.resolve(failed, Outcome.Cancelled))
        assertEquals(trashed, find())
        val restore = prepare(MediaChangeAction.RESTORE)
        assertTrue(changes.resolve(restore, Outcome.Observed(photo, false)))
        assertEquals(original, find())
        assertFalse(changes.resolve(next, Outcome.Observed(photo, true)))
        assertTrue(dao.unresolved("").isEmpty())
    }

    @Test fun operationTokensIsolateApprovalFromOtherRequestsAndDirectResults() = runBlocking {
        val all = (1L..70).map { photo.copy(mediaStoreId = it) }
        val pending = all.map {
            favorites.insert(FavoriteEntity(it, 2000))
            prepare(MediaChangeAction.DELETE, it)
        }
        val request = checkNotNull(changes.attach(pending.take(68)))
        val other = checkNotNull(changes.attach(listOf(pending[68])))
        assertFalse(changes.resolve(pending.first(), Outcome.Deleted))
        val first = dao.awaiting(request, "")
        assertEquals(64, first.size)
        val rest = dao.awaiting(request, first.last().operationId)
        assertEquals(4, rest.size)
        for (row in first + rest) assertTrue(changes.resolve(row, Outcome.Deleted))
        assertTrue(dao.awaiting(request, "").isEmpty())
        assertEquals(all[68], dao.awaiting(other, "").single().source)
        assertEquals(2, dao.unresolved("").size)
        assertTrue(changes.resolve(pending.last(), Outcome.Cancelled))
        assertEquals("active", find(all.last())?.state)
    }

    @Test fun moveRequiresTheOriginalVolumeVersionTypeAndFileEvidence() = runBlocking {
        favorites.insert(original)
        val op = prepare(MediaChangeAction.RENAME)
        for (bad in listOf(photo.copy(mediaType = "video"), photo.copy(volumeName = "card"),
            photo.copy(sourceVersion = "new"), photo.copy(mediaStoreId = 0), photo.copy(generationAdded = 0),
            photo.copy(sizeBytes = 6000), photo.copy(dateModifiedMs = 10_000))) {
            assertFalse(changes.resolve(op, Outcome.Observed(bad, false)))
            assertFalse(changes.resolve(op, Outcome.Renamed(bad, folder)))
        }
        assertFalse(changes.resolve(op, Outcome.Observed(photo.copy(generationAdded = 99), false)))
        assertEquals("pending", find()?.state)
        assertEquals(op, dao.unresolved("").single())
        assertTrue(changes.resolve(op, Outcome.Observed(photo, false)))
        assertEquals(original, find())
    }

    @Test fun verifiedRenameMergesEarlierAdditionAndMovesTheExactCoverAndPosition() = runBlocking {
        val target = photo.copy(mediaStoreId = 17, generationAdded = 51)
        favorites.insert(original)
        favorites.insert(FavoriteEntity(target, 999))
        db.folderPreferenceDao().changeCover(folder, null, cover(photo))
        db.folderPositionDao().save(position)
        val op = prepare(MediaChangeAction.RENAME)
        assertTrue(changes.resolve(op, Outcome.Renamed(target, folder)))
        assertNull(find())
        assertEquals(FavoriteEntity(target, 999), find(target))
        assertEquals(cover(target), db.folderPreferenceDao().preference(folder)?.coverRef)
        assertEquals(position.copy(mediaStoreId = 17, generationAdded = 51), db.folderPositionDao().position(folder))
        assertTrue(changes.resolve(prepare(MediaChangeAction.DELETE, target), Outcome.Deleted))
        assertNull(db.folderPositionDao().position(folder))
        assertNull(db.folderPreferenceDao().preference(folder))
        assertNull(find(target))
    }

    @Test fun permanentDeletionLeavesReplacedPersonalDataAlone() = runBlocking {
        favorites.insert(original)
        db.folderPositionDao().save(position.copy(generationAdded = 55))
        val replacement = cover(photo.copy(generationAdded = 55))
        db.folderPreferenceDao().changeCover(folder, null, replacement)
        val op = prepare(MediaChangeAction.DELETE)
        assertTrue(changes.resolve(op, Outcome.Deleted))
        assertEquals(55L, db.folderPositionDao().position(folder)?.generationAdded)
        assertEquals(replacement, db.folderPreferenceDao().preference(folder)?.coverRef)
    }

    @Test fun videoRenameAndPurgeMoveOnlyTheMatchingPlaybackRecord() = runBlocking {
        val play = PlaybackHistoryEntry(PlaybackVideo(2, version, 40, 5000, 4000), 6000, 50000, 1, false)
        val target = video.copy(mediaStoreId = 9, generationAdded = 50)
        favorites.insert(FavoriteEntity(video, 1000))
        db.playbackHistoryDao().save(play)
        assertTrue(changes.resolve(prepare(MediaChangeAction.RENAME, video), Outcome.Renamed(target, folder)))
        assertNull(db.playbackHistoryDao().entry(2))
        assertEquals(6000L, db.playbackHistoryDao().entry(9)?.positionMs)
        assertTrue(changes.resolve(prepare(MediaChangeAction.TRASH, target), Outcome.Observed(target, true)))
        assertNotNull(db.playbackHistoryDao().entry(9))
        assertTrue(changes.resolve(prepare(MediaChangeAction.PURGE, target), Outcome.Deleted))
        assertNull(db.playbackHistoryDao().entry(9))
        assertFalse(favorites.hasEntries())
    }

    @Test fun failedPurgeDoesNotInvalidatePlaybackUntilCommit() = runBlocking {
        val play = PlaybackHistoryEntry(PlaybackVideo(2, version, 40, 5000, 4000), 6000, 50000, 1, false)
        favorites.insert(FavoriteEntity(video, 1000))
        db.playbackHistoryDao().save(play)
        val op = prepare(MediaChangeAction.PURGE, video)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""
            CREATE TRIGGER failPurge BEFORE DELETE ON pending_media_changes
            BEGIN SELECT RAISE(ABORT, 'interrupted'); END
        """.trimIndent())
        try {
            changes.resolve(op, Outcome.Deleted)
            fail("Expected rollback")
        } catch (_: SQLiteException) {
            assertEquals(play, db.playbackHistoryDao().entry(2))
            assertEquals(0L, db.playbackRevision)
        } finally {
            sql.execSQL("DROP TRIGGER failPurge")
        }
        assertTrue(changes.resolve(op, Outcome.Deleted))
        assertNull(db.playbackHistoryDao().entry(2))
        assertEquals(1L, db.playbackRevision)
    }

    @Test fun failedSettlementRollsBackAllChangesAndCanBeRetried() = runBlocking {
        favorites.insert(original)
        db.folderPositionDao().save(position)
        val op = prepare(MediaChangeAction.DELETE)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""
            CREATE TRIGGER failClose BEFORE DELETE ON pending_media_changes
            BEGIN SELECT RAISE(ABORT, 'interrupted'); END
        """.trimIndent())
        try {
            changes.resolve(op, Outcome.Deleted)
            fail("Expected rollback")
        } catch (_: SQLiteException) {
            assertEquals(op, dao.pending(op.operationId))
            assertEquals("pending", find()?.state)
            assertEquals(position, db.folderPositionDao().position(folder))
            assertEquals(1L, db.favoriteRevision.get())
        } finally {
            sql.execSQL("DROP TRIGGER failClose")
        }
        assertTrue(changes.resolve(op, Outcome.Deleted))
        assertNull(db.folderPositionDao().position(folder))
        assertNull(find())
    }
}
