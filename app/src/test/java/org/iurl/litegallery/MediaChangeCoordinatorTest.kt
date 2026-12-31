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

    @Test fun trashBatchIsBoundToOneRequestAndKeepsUnverifiedRowsPending() = runBlocking {
        val keys = (1L..99L).map { photo.copy(mediaStoreId = it) } + video.copy(mediaStoreId = 100L)
        favorites.insertBatch(keys.dropLast(1).map { FavoriteEntity(it, 400) })
        assertTrue(changes.prepareTrashBatch("first", keys))
        assertEquals(1L, db.favoriteRevision.get())
        assertEquals(64, dao.awaiting("first", "").size)
        assertFalse(changes.settleTrashBatch("other", keys.associateWith { true }))
        assertTrue(changes.settleTrashBatch("first", keys.drop(1).associateWith { it.mediaStoreId % 2L == 0L }))
        assertEquals(2L, db.favoriteRevision.get())
        assertEquals(keys.first(), dao.unresolved("").single().source)
        assertEquals("pending", find(keys.first())?.state)
        assertEquals("trash", find(keys[1])?.state)
        assertEquals("active", find(keys[2])?.state)
        assertNull(find(keys.last()))
        assertTrue(changes.settleTrashBatch("first", mapOf(keys.first() to false)))
        assertTrue(changes.prepareTrashBatch("second", listOf(keys.first())))
        assertFalse(changes.settleTrashBatch("first", mapOf(keys.first() to true)))
        assertEquals("pending", find(keys.first())?.state)
        assertTrue(changes.settleTrashBatch("second", mapOf(keys.first() to false)))
        assertEquals(400L, find(keys.first())?.addedAtMs)
        assertTrue(dao.unresolved("").isEmpty())
    }

    @Test fun invalidFavoriteRollsBackAllTrashPreparationAndPublishesNothing() = runBlocking {
        favorites.insert(original)
        favorites.insert(FavoriteEntity(video, 2000))
        try {
            changes.prepareTrashBatch("bad", listOf(photo, video.copy(sizeBytes = 80)))
            fail("Expected identity conflict")
        } catch (_: IllegalStateException) {
            assertEquals(original, find(photo))
            assertTrue(dao.unresolved("").isEmpty())
            assertEquals(0L, db.favoriteRevision.get())
        }
    }

    @Test fun trashResultRequiresAllIdentitiesAndExplainedGenerationsForContinuation() {
        val batch = TrashBatch("token", listOf(photo, video), LocalMediaAccess.MEDIA, 450, 104, 100)
        val restored = TrashBatch.restore(batch.save())
        assertEquals(batch.keys, restored.keys)
        assertEquals(batch.source, restored.source)
        assertEquals(100, restored.previous)
        val observed = mapOf(photo to MediaTrashExecutor.Observed(true, 451),
            video to MediaTrashExecutor.Observed(true, 452))
        val ok = MediaTrashExecutor.summarize(restored, true, observed, 452, true)
        assertEquals(MediaTrashExecutor.Outcome(102, 0, 0, 2, 452), ok)
        assertEquals(653L, MediaTrashExecutor.summarize(restored, true, observed, 653, true).nextGeneration)
        assertNull(MediaTrashExecutor.summarize(restored, true, observed, 453, false).nextGeneration)
        assertNull(MediaTrashExecutor.summarize(restored, true, observed, 450, true).nextGeneration)
        assertNull(MediaTrashExecutor.summarize(restored, false, observed, 452, true).nextGeneration)
        assertEquals(MediaTrashExecutor.Outcome(101, 0, 1, 2),
            MediaTrashExecutor.summarize(restored, true, observed - photo, 452, true))
        assertEquals(MediaTrashExecutor.Outcome(101, 1, 0, 2),
            MediaTrashExecutor.summarize(restored, true, observed + (photo to MediaTrashExecutor.Observed(false, 451)), 452, true))
        assertThrows(IllegalArgumentException::class.java) {
            TrashBatch("token", listOf(photo, photo), LocalMediaAccess.MEDIA, 450, 2, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TrashBatch("token", listOf(photo), LocalMediaAccess.LIMITED, 450, 1, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TrashBatch("token", (1L..101).map { photo.copy(mediaStoreId = it) }, LocalMediaAccess.MEDIA, 450, 101, 0)
        }
    }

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

    @Test fun manualOnlyAndSharedFileChangesUseOneJournalAndKeepIndependentTimes() = runBlocking {
        val albums = VirtualAlbumRepository(db)
        val a = checkNotNull(albums.save("A"))
        val b = checkNotNull(albums.save("B"))
        val members = db.albumDao()
        members.add(listOf(AlbumMember(a.id, original), AlbumMember(b.id, original.copy(addedAtMs = 2000))))
        fun ids() = listOf(photo.mediaStoreId)
        suspend fun entries() = members.memberships("v1", "image", ids()).map { it.entry }
        assertTrue(changes.prepareTrashBatch("no", listOf(photo)))
        assertEquals(1, dao.unresolved("").size)
        assertTrue(entries().all { it.state == "pending" })
        assertTrue(changes.settleTrashBatch("no", mapOf(photo to false)))
        assertTrue(entries().all { it.state == "active" })
        assertNull(db.favoriteWindows.value)
        assertNull(find())
        favorites.insert(original.copy(addedAtMs = 999))
        assertTrue(changes.prepareTrashBatch("yes", listOf(photo)))
        assertTrue(changes.settleTrashBatch("yes", mapOf(photo to true)))
        assertTrue(entries().all { it.state == "trash" && it.trashKey == find()?.trashKey })
        val restore = prepare(MediaChangeAction.RESTORE)
        assertTrue(changes.resolve(restore, Outcome.Observed(photo, false)))
        val target = photo.copy(mediaStoreId = 77, generationAdded = 100)
        members.add(listOf(AlbumMember(a.id, FavoriteEntity(target, 500))))
        val rename = prepare(MediaChangeAction.RENAME)
        assertFalse(changes.resolve(rename, Outcome.Renamed(target.copy(sizeBytes = 2), folder)))
        assertTrue(changes.resolve(rename, Outcome.Renamed(target, folder)))
        assertTrue(entries().isEmpty())
        assertEquals(999L, find(target)?.addedAtMs)
        val moved = members.memberships("v1", "image", listOf(77))
        assertEquals(mapOf(a.id to 500L, b.id to 2000L), moved.associate { it.albumId to it.entry.addedAtMs })
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER failDelete AFTER DELETE ON virtual_album_members
            BEGIN SELECT RAISE(ABORT, 'rollback'); END
        """.trimIndent())
        val delete = prepare(MediaChangeAction.DELETE, target)
        assertTrue(runCatching { changes.resolve(delete, Outcome.Deleted) }.isFailure)
        assertEquals("pending", find(target)?.state)
        assertEquals(2, members.memberships("v1", "image", listOf(77)).size)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER failDelete")
        assertTrue(changes.resolve(delete, Outcome.Deleted))
        assertTrue(dao.unresolved("").isEmpty())
        assertNull(find(target))
        assertFalse(members.hasMembers(a.id))
        assertFalse(members.hasMembers(b.id))
    }
}
