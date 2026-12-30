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
class FolderPositionStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
    private val repo = MediaIndexRepository(context, db)
    private val index = db.mediaIndexDao()
    private val dao = db.folderPositionDao()
    private val key = "/storage/emulated/0/DCIM/Camera"
    private val photo = MediaIndexEntity(
        "image", 7, "$key/a.jpg", key, "a.jpg", 60_000, 133, "image/jpeg",
        0, 64, 64, 11, 12, 1, 1
    )
    private val video = photo.copy(mediaType = "video", path = "$key/b.mp4", name = "b.mp4",
        dateModifiedMs = 30_000, mimeType = "video/mp4", generationAdded = 15)
    private val state = MediaSyncStateEntity("external", "MEDIA:external_primary=v", 22, 90)
    private val labels = FolderDisplayLabels("?", "?", "photo", "video", "other") { it.toString() }
    private val layout = FolderGridLayout("date_desc", FolderGroupBy.NONE, MediaAdapter.ViewMode.GRID,
        3, 720, 1040, 320)
    private var enabled = true
    private var access = LocalMediaAccess.MEDIA
    private var checks = 0
    private val store = FolderPositionStore(db, { enabled }) { checks++; access }
    private fun visit() = checkNotNull(store.open(key))

    private fun stamp() = FolderIndexStamp(state.version, state.generation, db.publishedRevision.get())

    private fun grid(
        items: List<MediaIndexEntity> = listOf(photo, video),
        settings: FolderGridLayout = layout, proof: FolderIndexStamp = stamp()
    ): FolderPositionGrid {
        val display = FolderDisplayBuilder.build(items.map { it.toMediaItemSkeleton() },
            settings.sortOrder, settings.groupBy, labels)
        return checkNotNull(FolderPositionGrid.from(
            LoadEvent.Progress(emptyList(), items.size, true, proof), display, settings, filtered = false))
    }

    private suspend fun save(position: Int = 1, grid: FolderPositionGrid = grid()) {
        val session = visit()
        assertTrue(session.remember(grid, position, position) { -31 })
        assertTrue(session.flush())
    }

    @Before
    fun setup() = runBlocking {
        index.upsertSyncState(state)
        index.upsertMedia(listOf(photo, video))
        index.upsertFolders(listOf(FolderIndexEntity(key, "Camera", 2, photo.path, 1, 1, 1000, 60_000, 1)))
    }

    @After
    fun close() = db.close()

    @Test
    fun rejectsDisabledUnverifiedIncompleteFilteredRemoteAndVirtualGrids() = runBlocking {
        for (path in listOf("/", "", "smb://host/share", "search://x", "mediastore-folder://disk/DCIM")) {
            assertNull(store.open(path))
        }
        val display = grid().display
        val page = LoadEvent.Progress(emptyList(), 2, true, stamp())
        assertNull(FolderPositionGrid.from(page, display, layout, filtered = true))
        assertNull(FolderPositionGrid.from(page, display, layout.copy(spanCount = 0), false))
        assertNull(FolderPositionGrid.from(page, display, layout.copy(groupBy = FolderGroupBy.TYPE), false))
        for (bad in listOf(page.copy(isFinal = false), page.copy(stamp = null), page.copy(totalLoaded = 3),
                page.copy(stamp = stamp().copy(generation = -1)), page.copy(stamp = stamp().copy(version = null)))) {
            assertNull(FolderPositionGrid.from(bad, display, layout, false))
        }
        val session = visit()
        enabled = false
        assertNull(store.open(key))
        assertFalse(session.remember(grid(), 0, 0) { error("disabled") })
        assertFalse(session.flush())
        assertEquals(0, checks)
        assertNull(dao.position(key))
    }

    @Test
    fun idleUpdatesAreCoalescedAndRestorationIsOneShot() = runBlocking {
        val session = visit()
        val display = grid()
        repeat(30) { step -> assertTrue(session.remember(display, step % 2, 1) { -step }) }
        assertEquals(0, checks)
        assertNull(dao.position(key))
        assertTrue(session.flush())
        assertFalse(session.flush())
        assertNull(session.restore(display))
        assertEquals("video", dao.position(key)?.mediaType)
        val next = visit()
        assertEquals(FolderScrollTarget(1, -29), next.restore(display))
        assertNull(next.restore(display))
        val scrolled = visit()
        scrolled.cancelRestore()
        assertNull(scrolled.restore(display))
    }

    @Test
    fun firstVisibleHeaderUsesTheMediaOffsetAndGeometryChangesDropOnlyPixels() = runBlocking {
        val grouped = layout.copy(groupBy = FolderGroupBy.TYPE)
        val content = grid(settings = grouped)
        val session = visit()
        assertFalse(session.remember(content, 0, 0) { error("header") })
        assertFalse(session.remember(content, -1, 1) { error("invalid position") })
        assertFalse(session.remember(content, 2, 3) { null })
        assertFalse(session.remember(content, 2, 3) { Int.MIN_VALUE })
        assertTrue(session.remember(content, 2, 3) { assertEquals(3, it); 39 })
        assertTrue(session.flush())
        assertEquals(FolderScrollTarget(3, 39), visit().restore(content))
        for (changed in listOf(grouped.copy(widthPx = 1080), grouped.copy(spanCount = 4),
            grouped.copy(viewMode = MediaAdapter.ViewMode.LIST), grouped.copy(densityDpi = 480),
            grouped.copy(heightPx = 30))) {
            assertEquals(FolderScrollTarget(3, 0), visit().restore(grid(settings = changed)))
        }
        assertNull(visit().restore(grid()))
        assertNull(visit().restore(grid(settings = grouped.copy(sortOrder = "date_asc"))))
    }

    @Test
    fun renamedMediaFollowsIdentityAndAddedRowsShiftThePositionAfterRebuild() = runBlocking {
        save()
        val saved = dao.position(key)
        val renamed = video.copy(path = "$key/new.mp4", name = "new.mp4")
        repo.updateMediaItem(video.path, renamed.toMediaItem())
        assertNull(visit().restore(grid()))
        assertEquals(FolderScrollTarget(1, -31), visit().restore(grid(listOf(photo, renamed))))
        val added = photo.copy(mediaStoreId = 9, path = "$key/c.jpg", name = "c.jpg", generationAdded = 23)
        val rows = listOf(added, renamed, photo)
        val build = repo.startBuild(checkNotNull(state.version), 23, reusable = true)
        val staged = repo.stageBatch(build, rows)
        assertNull(visit().restore(grid(rows)))
        repo.publishBuild(staged, state.copy(generation = 23)) { true }
        val after = grid(rows, proof = stamp().copy(generation = 23))
        assertEquals(FolderScrollTarget(2, -31), visit().restore(after))
        assertEquals(saved, dao.position(key))
    }

    @Test
    fun oldHintCannotSelectAReplacementOtherTypeMovedOrDeletedItem() = runBlocking {
        save()
        val original = checkNotNull(dao.position(key))
        val replacement = video.copy(generationAdded = 22)
        index.upsertMedia(listOf(replacement))
        assertNull(visit().restore(grid()))
        index.upsertMedia(listOf(video.copy(folderPath = "/elsewhere")))
        assertNull(visit().restore(grid()))
        index.deleteMediaByPath(video.path)
        assertNull(visit().restore(grid())) // Same ID still exists as an image.
        index.upsertMedia(listOf(video))
        dao.save(original.copy(adapterHint = Int.MAX_VALUE, offsetPx = Int.MIN_VALUE))
        assertEquals(FolderScrollTarget(1, 0), visit().restore(grid()))
        dao.save(original.copy(sourceVersion = "MEDIA:external_primary=other"))
        assertNull(visit().restore(grid()))
        dao.save(original.copy(generationAdded = 0))
        assertNull(visit().restore(grid()))
    }

    @Test
    fun changingGrantOrIndexDuringTheVisitBlocksWritesAndRestores() = runBlocking {
        val old = grid()
        save()
        val session = visit()
        assertTrue(session.remember(old, 0, 1) { -9 })
        for (scope in LocalMediaAccess.entries.filter { it != LocalMediaAccess.MEDIA }) {
            access = scope
            assertFalse(session.flush())
            assertNull(visit().restore(old))
        }
        access = LocalMediaAccess.MEDIA
        index.upsertSyncState(state.copy(generation = 23))
        assertFalse(session.flush())
        assertNull(visit().restore(old))
        index.upsertSyncState(state)
        db.publishedRevision.incrementAndGet()
        assertFalse(session.flush())
        assertNull(visit().restore(old))
        assertEquals(FolderScrollTarget(1, -31), visit().restore(grid()))
    }

    @Test
    fun clearingAcrossScreensInvalidatesPendingWritesAndPreservesOtherData() = runBlocking {
        save()
        val other = "$key/other"
        dao.save(checkNotNull(dao.position(key)).copy(folderKey = other))
        val prefs = FolderPreference(key, pinned = true, customRank = 11, coverRef = "choice")
        db.folderPreferenceDao().save(prefs)
        val separate = FolderPositionStore(db, { true }) { LocalMediaAccess.MEDIA }
        val draft = visit()
        assertTrue(draft.remember(grid(), 0, 1) { -8 })
        separate.clear(key)
        assertFalse(draft.flush())
        assertNull(dao.position(key))
        assertNotNull(dao.position(other))
        assertTrue(draft.remember(grid(), 0, 1) { -6 })
        enabled = false
        store.clearAll()
        enabled = true
        assertFalse(draft.flush())
        assertNull(dao.position(other))
        assertNull(dao.position(key))
        assertEquals(prefs, db.folderPreferenceDao().preference(key))
        assertEquals(2, index.getMediaCount())
    }

    @Test
    fun clearingAnotherFolderDoesNotDiscardThisDraftAndLateInputCancelsRestore() = runBlocking {
        val session = visit()
        assertTrue(session.remember(grid(), 0, 1) { -12 })
        store.clear("$key/other")
        assertTrue(session.flush())
        lateinit var next: FolderPositionStore.Visit
        val delayed = FolderPositionStore(db, { true }) {
            if (++checks == 2) next.cancelRestore()
            LocalMediaAccess.MEDIA
        }
        checks = 0
        next = checkNotNull(delayed.open(key))
        assertNull(next.restore(grid()))
        assertEquals(2, checks)
        assertEquals(FolderScrollTarget(0, -12), visit().restore(grid()))
    }

    @Test
    fun sameScopeAndMediaTypeAreRequiredEvenWhenTheIndexHasAppOwnedFiles() = runBlocking {
        access = LocalMediaAccess.IMAGES
        val version = "IMAGES:external_primary=v"
        index.upsertSyncState(state.copy(version = version))
        val images = grid(proof = stamp().copy(version = version))
        val session = visit()
        assertTrue(session.remember(images, 1, 1) { -8 })
        assertFalse(session.flush())
        save(0, images)
        assertEquals(FolderScrollTarget(0, -31), visit().restore(images))
        access = LocalMediaAccess.LIMITED
        assertNull(visit().restore(images))
        val limited = stamp().copy(version = "LIMITED:external_primary=v")
        index.upsertSyncState(state.copy(version = limited.version))
        assertTrue(session.remember(grid(proof = limited), 0, 1) { -8 })
        assertFalse(session.flush())
    }

    @Test
    fun failedWriteDoesNotClobberTheSavedPositionAndCanRetry() = runBlocking {
        save()
        val session = visit()
        assertTrue(session.remember(grid(), 0, 1) { -22 })
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_write BEFORE UPDATE ON folder_positions " +
            "BEGIN SELECT RAISE(ABORT, 'forced'); END")
        assertTrue(runCatching { session.flush() }.exceptionOrNull() is SQLiteException)
        assertEquals(FolderScrollTarget(1, -31), visit().restore(grid()))
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_write")
        assertTrue(session.flush())
        assertEquals(FolderScrollTarget(0, -22), visit().restore(grid()))
    }
}
