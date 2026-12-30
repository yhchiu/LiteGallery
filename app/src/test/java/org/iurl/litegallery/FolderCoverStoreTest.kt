package org.iurl.litegallery

import android.content.Context
import android.database.MatrixCursor
import android.database.sqlite.SQLiteException
import android.provider.MediaStore.MediaColumns
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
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
class FolderCoverStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
    private val prefs = db.folderPreferenceDao()
    private val index = db.mediaIndexDao()
    private val repository = MediaIndexRepository(context, db)
    private val folder = MediaFolder("Camera", "/storage/primary/Camera", 2)
    private val other = MediaFolder("Camera", "/storage/abcd-1234/Camera", 1)
    private val photo = MediaIndexEntity(
        "image", 7, "${folder.path}/a.jpg", folder.path, "a.jpg", 10_000L, 123, "image/jpeg",
        0, 64, 64, 11, 12, 1, 1
    )
    private val second = photo.copy(mediaStoreId = 8, folderPath = other.path, path = "${other.path}/a.jpg")
    private val state = MediaSyncStateEntity("external", "MEDIA:primary=v", 50, 100)
    private val source = Source()
    private val store = FolderCoverStore(db, source)

    private inner class Source : FolderCoverSource {
        var available = true
        var generation = 50L
        var stamp = state.version
        var version: String? = "v"
        var volume = "external_primary"
        var rows = listOf(photo)
        var onQuery: (() -> Unit)? = null
        var pending = 0
        var trashed = 0
        var calls = 0
        var versionCalls = 0
        val batches = mutableListOf<Int>()

        override fun checkpoint(): MediaIndexRepository.MediaStoreCheckpoint? {
            calls++
            if (!available) return null
            return MediaIndexRepository.MediaStoreCheckpoint(state.volumeName, stamp, generation, generation < 0)
        }

        override fun version(volume: String): String? {
            versionCalls++
            return version
        }

        override fun images(ids: List<Long>): MatrixCursor {
            batches.add(ids.size)
            onQuery?.invoke()
            val result = MatrixCursor(arrayOf(
                MediaColumns._ID, MediaColumns.DATA, MediaColumns.RELATIVE_PATH, MediaColumns.VOLUME_NAME,
                MediaColumns.GENERATION_ADDED, MediaColumns.DISPLAY_NAME, MediaColumns.DATE_MODIFIED,
                MediaColumns.SIZE, MediaColumns.MIME_TYPE, MediaColumns.IS_PENDING, MediaColumns.IS_TRASHED
            ))
            for (item in rows) {
                if (item.mediaStoreId !in ids) continue
                val data = item.path.takeUnless { it.startsWith("content://") }
                result.addRow(arrayOf<Any?>(item.mediaStoreId, data, "Camera/",
                    if (item.folderPath == other.path) "abcd-1234" else volume,
                    item.generationAdded, item.name, item.dateModifiedMs / 1000, item.sizeBytes,
                    item.mimeType, pending, trashed))
            }
            return result
        }
    }

    @Before
    fun seed() = runBlocking {
        index.upsertSyncState(state)
        index.upsertMedia(listOf(photo, second))
    }

    @After
    fun close() = db.close()

    private suspend fun choose() = assertTrue(store.select(folder, photo.toMediaItemSkeleton()))
    private suspend fun resolved() = store.resolve(listOf(folder))
    private suspend fun missing() = assertTrue(resolved().isEmpty())

    @Test
    fun noProviderWorkForDefaultsPreviewsHiddenRemoteOrDamagedChoices() = runBlocking {
        missing()
        val preview = folder.copy(indexing = true)
        val remote = folder.copy(path = "smb://server/share")
        assertFalse(store.select(preview, photo.toMediaItemSkeleton()))
        assertFalse(store.select(remote, photo.toMediaItemSkeleton()))
        assertFalse(store.select(folder, photo.toMediaItemSkeleton().copy(isVideo = true)))
        prefs.save(FolderPreference(folder.path, coverRef = "image-v1|external_primary|7|11|v"))
        assertTrue(store.resolve(listOf(preview, remote)).isEmpty())
        prefs.change(folder.path, hidden = true)
        missing()
        assertFalse(store.select(folder, photo.toMediaItemSkeleton()))
        prefs.save(FolderPreference(folder.path, coverRef = "content://untrusted/unknown"))
        missing()
        assertTrue(store.reset(folder))
        assertNull(prefs.preference(folder.path))
        assertEquals(0, source.calls)
    }

    @Test
    fun preservesOtherChoicesAndResetCannotEraseANewerSelection() = runBlocking {
        val original = FolderPreference(folder.path, pinned = true, customRank = 8L)
        prefs.save(original)
        choose()
        val selected = checkNotNull(prefs.preference(folder.path)?.coverRef)
        assertEquals(original.copy(coverRef = selected), prefs.preference(folder.path))
        prefs.change(folder.path, hidden = true)
        missing()
        prefs.resetHidden()
        assertEquals(mapOf(folder.path to photo.path), resolved())
        assertFalse(prefs.changeCover(folder.path, null, null))
        assertTrue(store.reset(folder))
        assertEquals(original, prefs.preference(folder.path))
        assertTrue(store.reset(folder))
    }

    @Test
    fun sameIdAndPathWithDifferentVolumeGenerationOrVersionNeverRebind() = runBlocking {
        choose()
        val saved = prefs.preference(folder.path)
        source.volume = "abcd-1234"
        missing()
        source.volume = "external_primary"
        source.version = "changed"
        missing()
        source.version = "v"
        val replacement = photo.copy(generationAdded = 49)
        index.upsertMedia(listOf(replacement))
        source.rows = listOf(replacement)
        missing()
        source.rows = listOf(photo)
        missing() // Published generation still differs.
        index.upsertMedia(listOf(photo))
        source.rows = listOf(photo, photo)
        missing()
        assertFalse(store.select(folder, photo.toMediaItemSkeleton()))
        assertEquals(saved, prefs.preference(folder.path))
        source.rows = listOf(photo)
        assertEquals(photo.path, resolved()[folder.path])
    }

    @Test
    fun ambiguousIdsDoNotAffectOtherCoversAndConcurrentHidingWins() = runBlocking {
        source.rows = listOf(photo, second)
        choose()
        assertTrue(store.select(other, second.toMediaItemSkeleton()))
        source.rows = listOf(photo, photo, second)
        assertEquals(mapOf(other.path to second.path), store.resolve(listOf(folder, other)))
        source.onQuery = { runBlocking { prefs.change(other.path, hidden = true) } }
        assertTrue(store.resolve(listOf(folder, other)).isEmpty())
        assertNotNull(prefs.preference(other.path)?.coverRef)
    }

    @Test
    fun failedWriteKeepsTheOriginalCoverPinAndOrder() = runBlocking {
        prefs.save(FolderPreference(folder.path, pinned = true, customRank = 9L))
        choose()
        val saved = prefs.preference(folder.path)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_cover BEFORE UPDATE OF coverRef ON folder_preferences " +
                "BEGIN SELECT RAISE(ABORT, 'forced'); END"
        )
        val error = runCatching { store.reset(folder) }.exceptionOrNull()
        assertTrue(error is SQLiteException)
        assertEquals(saved, prefs.preference(folder.path))
        assertEquals(photo.path, resolved()[folder.path])
    }

    @Test
    fun handlesRenameMoveRemovalAndReturnWithoutHijackingTheDestinationCover() = runBlocking {
        source.rows = listOf(photo, second)
        choose()
        assertTrue(store.select(other, second.toMediaItemSkeleton()))
        val renamed = photo.copy(path = "${folder.path}/b.jpg", name = "b.jpg")
        source.rows = listOf(renamed, second)
        missing()
        repository.updateMediaItem(photo.path, renamed.toMediaItem())
        assertEquals(renamed.path, resolved()[folder.path])
        val moved = renamed.copy(folderPath = other.path, path = "${other.path}/b.jpg")
        repository.updateMediaItem(renamed.path, moved.toMediaItem())
        source.rows = listOf(second, moved)
        assertEquals(mapOf(other.path to second.path), store.resolve(listOf(folder, other)))
        missing()
        assertFalse(store.select(folder, moved.toMediaItemSkeleton()))
        repository.removePath(moved.path)
        source.rows = listOf(second)
        missing()
        val fresh = photo.copy(mediaStoreId = 99)
        source.rows = listOf(fresh)
        index.upsertMedia(listOf(fresh))
        missing()
        index.deleteMediaByPath(fresh.path)
        source.rows = listOf(photo)
        index.upsertMedia(listOf(photo))
        assertEquals(photo.path, resolved()[folder.path])
    }

    @Test
    fun stagedRowsAreInvisibleAndRebuildPreservesTheSelection() = runBlocking {
        choose()
        val original = prefs.preference(folder.path)
        val build = repository.startBuild("v", 50, reusable = true)
        val staged = repository.stageBatch(build, listOf(photo.copy(lastSeenScanId = build.scanId)))
        index.clearMedia()
        missing()
        assertTrue(runCatching { repository.publishBuild(staged, state) { false } }.isFailure)
        missing()
        repository.publishBuild(staged, state) { true }
        assertEquals(photo.path, resolved()[folder.path])
        assertEquals(original, prefs.preference(folder.path))
    }

    @Test
    fun missingDataRequiresConcreteUriAndMatchingVirtualFolder() = runBlocking {
        source.volume = "beef-1234"
        val virtual = folder.copy(path = "mediastore-folder://beef-1234/Camera")
        val item = photo.copy(folderPath = virtual.path, path = "content://media/beef-1234/images/media/7")
        source.rows = listOf(item)
        index.upsertMedia(listOf(item))
        assertTrue(store.select(virtual, item.toMediaItemSkeleton()))
        assertEquals(mapOf(virtual.path to item.path), store.resolve(listOf(virtual)))
        source.volume = "external_primary"
        assertTrue(store.resolve(listOf(virtual)).isEmpty())
    }

    @Test
    fun limitedSelectionIsQueriedAgainEvenWhenPermissionsAndRowCountAreUnchanged() = runBlocking {
        choose()
        val saved = prefs.preference(folder.path)
        source.generation = -1
        source.stamp = "LIMITED:primary=v"
        index.upsertSyncState(state.copy(version = source.stamp, generation = -1))
        assertEquals(photo.path, resolved()[folder.path])
        source.rows = listOf(second)
        missing()
        source.available = false
        source.rows = listOf(photo)
        missing()
        source.available = true
        source.onQuery = { throw SecurityException() }
        missing()
        assertFalse(store.select(folder, photo.toMediaItemSkeleton()))
        source.onQuery = null
        assertEquals(photo.path, resolved()[folder.path])
        assertEquals(saved, prefs.preference(folder.path))
    }

    @Test
    fun rejectsStaleSelectionAndProviderFlagsBeforeChangingAnExistingCover() = runBlocking {
        choose()
        val original = prefs.preference(folder.path)
        val image = photo.toMediaItemSkeleton()
        assertFalse(store.select(folder, image.copy(size = image.size + 1)))
        assertFalse(store.select(folder, image.copy(dateModified = 20_000)))
        source.trashed = 1
        missing()
        source.trashed = 0
        source.pending = 1
        missing()
        source.pending = 0
        for (row in listOf(photo.copy(mimeType = "video/mp4"), photo.copy(generationAdded = 0),
                photo.copy(name = ".trashed-1-a.jpg"), photo.copy(sizeBytes = 100))) {
            source.rows = listOf(row)
            missing()
        }
        assertEquals(original, prefs.preference(folder.path))
    }

    @Test
    fun staleSourceCommitAndConcurrentResetAreRejected() = runBlocking {
        choose()
        source.onQuery = { source.generation++ }
        missing()
        source.onQuery = null
        missing()
        source.generation = state.generation
        source.onQuery = { db.publishedRevision.incrementAndGet() }
        missing()
        source.onQuery = { runBlocking { store.reset(folder) } }
        assertFalse(store.select(folder, photo.toMediaItemSkeleton()))
        assertNull(prefs.preference(folder.path))
        source.onQuery = { throw CancellationException() }
        assertTrue(runCatching { store.select(folder, photo.toMediaItemSkeleton()) }
            .exceptionOrNull() is CancellationException)
    }

    @Test
    fun boundedBatchesOnlyQueryParticipatingImages() = runBlocking {
        val items = List(501) { i ->
            val key = "/storage/primary/$i"
            photo.copy(mediaStoreId = i + 100L, folderPath = key, path = "$key/a.jpg")
        }
        index.upsertMedia(items)
        db.withTransaction {
            for (item in items) prefs.save(FolderPreference(item.folderPath,
                coverRef = "image-v1|external_primary|${item.mediaStoreId}|11|v"))
        }
        source.rows = items
        val folders = items.map { folder.copy(path = it.folderPath) }
        assertEquals(items.associate { it.folderPath to it.path }, store.resolve(folders + other))
        assertEquals(listOf(500, 1), source.batches)
        assertEquals(1, source.versionCalls)
        assertEquals(2, source.calls)
    }
}
