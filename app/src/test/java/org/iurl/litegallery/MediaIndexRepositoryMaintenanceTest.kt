package org.iurl.litegallery

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaIndexRepositoryMaintenanceTest {

    private lateinit var context: Context
    private lateinit var database: MediaIndexDatabase
    private lateinit var dao: MediaIndexDao
    private lateinit var repository: MediaIndexRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.mediaIndexDao()
        repository = MediaIndexRepository(context, database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun metadataUsesUniquePathIndexEvenWhenCollectionsHaveTheSameId() = runBlocking {
        val photo = mediaEntity(9, "/a/file.jpg", "/a", "file.jpg", 100, 50, 500)
        val video = mediaEntity(9, "/b/file.mp4", "/b", "file.mp4", 120, 500, 500)
            .copy(mediaType = MEDIA_INDEX_TYPE_VIDEO, mimeType = "video/mp4")
        dao.upsertMedia(listOf(photo, video))
        assertEquals(listOf(video), dao.findByPaths(listOf(video.path)))
        assertEquals(setOf(photo, video), dao.findByPaths(listOf(video.path, photo.path)).toSet())
        val sql = "EXPLAIN QUERY PLAN SELECT * FROM media_items WHERE path IN (?, ?)"
        database.openHelper.readableDatabase.query(sql, arrayOf(photo.path, video.path)).use {
            assertTrue(it.moveToFirst())
            assertTrue(it.getString(3).contains("index_media_items_path"))
        }
    }

    @Test
    fun removePathRefreshesOnlyAffectedFolderAndRemovesEmptyFolder() = runBlocking {
        seedTwoFolders(initialTimestamp = 1_000L)

        repository.removePath("/albumA/a2.jpg")

        val folders = dao.getFolders().associateBy { it.path }
        assertEquals(1, folders["/albumA"]?.itemCount)
        assertEquals("/albumA/a1.jpg", folders["/albumA"]?.thumbnail)
        assertEquals(100L, folders["/albumA"]?.totalSizeBytes)
        // Untouched folder keeps its original updatedAtMs.
        assertEquals(1_000L, folders["/albumB"]?.updatedAtMs)
        assertEquals(1, folders["/albumB"]?.itemCount)

        // Removing the last item drops the empty folder from folder_index.
        repository.removePath("/albumA/a1.jpg")
        val afterEmpty = dao.getFolders().associateBy { it.path }
        assertNull(afterEmpty["/albumA"])
        assertEquals(1_000L, afterEmpty["/albumB"]?.updatedAtMs)
    }

    @Test
    fun updateMediaItemRefreshesOldAndNewFoldersOnRenameAndMove() = runBlocking {
        seedTwoFolders(initialTimestamp = 1_000L)

        // Move a2.jpg from /albumA into /albumB with a newer timestamp.
        repository.updateMediaItem(
            oldPath = "/albumA/a2.jpg",
            item = MediaItem(
                id = 2L,
                name = "moved.jpg",
                path = "/albumB/moved.jpg",
                dateModified = 9_000L,
                size = 500L,
                mimeType = "image/jpeg"
            )
        )

        val folders = dao.getFolders().associateBy { it.path }
        assertEquals(1, folders["/albumA"]?.itemCount)
        assertEquals("/albumA/a1.jpg", folders["/albumA"]?.thumbnail)
        assertEquals(2, folders["/albumB"]?.itemCount)
        assertEquals("/albumB/moved.jpg", folders["/albumB"]?.thumbnail)
        assertEquals(800L, folders["/albumB"]?.totalSizeBytes)
    }

    @Test
    fun updateMetadataRefreshesOnlyAffectedFolders() = runBlocking {
        seedTwoFolders(initialTimestamp = 1_000L)

        repository.updateMetadata(
            listOf(
                MediaItem(
                    id = 1L,
                    name = "a1.jpg",
                    path = "/albumA/a1.jpg",
                    dateModified = 100L,
                    size = 900L,
                    mimeType = "image/jpeg",
                    width = 4000,
                    height = 3000
                )
            )
        )

        val folders = dao.getFolders().associateBy { it.path }
        assertEquals(1_100L, folders["/albumA"]?.totalSizeBytes)
        assertTrue((folders["/albumA"]?.updatedAtMs ?: 0L) > 1_000L)
        assertEquals(1_000L, folders["/albumB"]?.updatedAtMs)
    }

    @Test
    fun incrementalSyncDiffsInMemoryWithoutRewritingSurvivingRowsOrUntouchedFolders() = runBlocking {
        seedTwoFolders(initialTimestamp = 1_000L)

        val newImage = mediaEntity(
            id = 4L,
            path = "/albumA/a3.jpg",
            folderPath = "/albumA",
            name = "a3.jpg",
            dateModifiedMs = 5_000L,
            sizeBytes = 400L,
            scanId = 2_000L
        )
        // Image 2 deleted, Image 4 added in /albumA; Image 1 (/albumA) and Image 3 (/albumB) survive.
        repository.applyIncrementalSyncLocked(
            imageEntities = listOf(newImage),
            videoEntities = emptyList(),
            currentImageIds = listOf(1L, 3L, 4L),
            currentVideoIds = emptyList(),
            scanId = 2_000L
        )

        // Surviving rows keep their original lastSeenScanId (1_000L), proving no full-table UPDATE ran.
        assertEquals(1_000L, dao.findById(1L)?.lastSeenScanId)
        assertEquals(1_000L, dao.findById(3L)?.lastSeenScanId)
        assertNull(dao.findById(2L))
        assertEquals(2_000L, dao.findById(4L)?.lastSeenScanId)

        val folders = dao.getFolders().associateBy { it.path }
        assertEquals(2, folders["/albumA"]?.itemCount)
        assertEquals("/albumA/a3.jpg", folders["/albumA"]?.thumbnail)
        assertEquals(500L, folders["/albumA"]?.totalSizeBytes)
        assertEquals(2_000L, folders["/albumA"]?.updatedAtMs)
        assertEquals(1_000L, folders["/albumB"]?.updatedAtMs)
    }

    @Test
    fun computeRemovedIdsHandlesFiftyThousandIdsQuickly() {
        val indexed = List(50_000) { i -> i.toLong() + 1L }
        val current = indexed.filter { it % 10_000L != 0L }

        val started = System.nanoTime()
        val removed = MediaIndexRepository.computeRemovedIds(indexed, current)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertEquals(listOf(10_000L, 20_000L, 30_000L, 40_000L, 50_000L), removed)
        assertTrue("50k id diff took $elapsedMs ms", elapsedMs < 1_000)
    }

    @Test
    fun previewPublishesCoversBeforeTotalsAndThrottlesNewFolders() {
        val preview = IndexPreview()
        val a = mediaEntity(1, "/a/a.jpg", "/a", "a.jpg", 10, 1, 1)
        val b = a.copy(mediaType = MEDIA_INDEX_TYPE_VIDEO, folderPath = "/b", path = "/b/v.mp4")
        assertNull(preview.add(emptyList(), 0))
        val first = requireNotNull(preview.add(listOf(a, a), 5)).single()
        assertEquals(a.path, first.thumbnail)
        assertTrue(first.indexing)
        assertNull(preview.add(listOf(b), 50))
        val folders = requireNotNull(preview.add(listOf(a), 510))
        assertEquals(listOf(a.path, b.path), folders.map { it.thumbnail })
        assertNull(preview.add(listOf(a), 1500))
        assertEquals(b.path, IndexPreview().add(listOf(b), 0)?.single()?.thumbnail)
    }

    @Test
    fun stagingResumesWithoutPublishingPartialDataAndRollsBackInvalidBuild() = runBlocking {
        seedTwoFolders(1)
        val old = dao.getFolders()
        val revision = repository.publishedRevision
        val initial = repository.startBuild("primary", 20, reusable = true)
        val row = mediaEntity(10, "/c/a.jpg", "/c", "a.jpg", 1, 200, initial.scanId)
        val saved = repository.stageBatch(initial, listOf(row))
        assertEquals(old, dao.getFolders())
        assertNull(dao.findById(10))
        assertNull(dao.getSyncState("external"))
        val reopened = MediaIndexRepository(context, database)
        val resumed = reopened.startBuild("primary", 20, reusable = true)
        assertEquals(saved, resumed)
        assertEquals(10L, resumed.imageAfter)
        val video = row.copy(mediaType = MEDIA_INDEX_TYPE_VIDEO, mediaStoreId = 12,
            path = "/c/clip.mp4", name = "clip.mp4", mimeType = "video/mp4")
        val complete = reopened.stageBatch(resumed, listOf(video))
        assertEquals(12L, complete.videoAfter)
        val state = MediaSyncStateEntity("external", "primary", 20L, 2L)
        assertTrue(runCatching { reopened.publishBuild(complete, state) { false } }.isFailure)
        assertEquals(old, dao.getFolders())
        assertNull(dao.getSyncState("external"))
        assertEquals(complete, dao.getBuild())
        assertEquals(revision, repository.publishedRevision)
        reopened.publishBuild(complete, state) { true }
        assertEquals(revision + 1, repository.publishedRevision)
        assertEquals(2, dao.getMediaCount())
        assertEquals(1, dao.getFolders().single().videoCount)
        assertEquals(state, dao.getSyncState("external"))
        assertNull(dao.getBuild())
        assertTrue(dao.pendingPreview().isEmpty())
    }

    @Test
    fun generationAdvanceDuringBuildReconcilesDeletionsMovesAndNewFilesBeforePublication() = runBlocking {
        val build = repository.startBuild("primary", 5, reusable = true)
        val first = mediaEntity(1, "/a/1.jpg", "/a", "1.jpg", 10, 10, build.scanId)
        val second = first.copy(mediaStoreId = 2, path = "/a/2.jpg", name = "2.jpg")
        val staged = repository.stageBatch(build, listOf(first, second))
        val moved = first.copy(folderPath = "/b", path = "/b/1.jpg")
        val added = second.copy(mediaStoreId = 3, folderPath = "/b", path = "/b/3.jpg", name = "3.jpg")
        val changes = MediaIndexRepository.Changes(listOf(moved, added), emptyList(), listOf(1L, 3L), emptyList())
        val state = MediaSyncStateEntity("external", "primary", 8L, 2L)
        repository.publishBuild(staged, state, changes) { true }
        assertEquals(state, dao.getSyncState("external"))
        assertEquals("/b", dao.getFolders().single().path)
        assertEquals(listOf(moved, added), dao.getMediaInFolder("/b"))
        assertNull(dao.findById(2))
    }

    @Test
    fun generationAdvanceCannotPublishWhenTheCursorSkippedAnUnchangedRow() = runBlocking {
        seedTwoFolders(1)
        val previous = dao.getFolders()
        val build = repository.startBuild("primary", 5, reusable = true)
        val row = mediaEntity(10, "/c/a.jpg", "/c", "a.jpg", 10, 10, build.scanId)
        val staged = repository.stageBatch(build, listOf(row))
        val changes = MediaIndexRepository.Changes(emptyList(), emptyList(), listOf(10L, 11L), emptyList())
        val state = MediaSyncStateEntity("external", "primary", 8L, 2L)
        assertTrue(runCatching { repository.publishBuild(staged, state, changes) { true } }.isFailure)
        assertNull(dao.getSyncState("external"))
        assertEquals(previous, dao.getFolders())
        assertNull(dao.findById(10))
        assertEquals(0, repository.startBuild("primary", 8, reusable = true).itemCount)
    }

    @Test
    fun sourceChangesAndLimitedAccessDiscardInterruptedRows() = runBlocking {
        val row = mediaEntity(5, "/a/a.jpg", "/a", "a.jpg", 1, 200, 1)
        var build = repository.startBuild("one", 1, reusable = true)
        for ((version, generation, reusable) in listOf(
            Triple("one", 2L, true), Triple("two", 2L, true), Triple("two", 2L, false)
        )) {
            repository.stageBatch(build, listOf(row))
            build = repository.startBuild(version, generation, reusable)
            assertEquals(0, build.itemCount)
            assertEquals(0L, build.imageAfter)
            assertTrue(dao.pendingPreview().isEmpty())
        }
    }

    @Test
    fun indexedPagesPreserveTiesAndExactFolderAndOnlyFinishIfStillValid() = runBlocking {
        val rows = (1L..5502L).map { id ->
            val name = if (id % 2 == 0L) "a$id.jpg" else "A$id.jpg"
            mediaEntity(id, "/a/$name", "/a", name, 100 - id / 800, id, 1)
        }
        dao.upsertMedia(rows.reversed())
        dao.upsertMedia(listOf(mediaEntity(9000, "/a/sub/1.jpg", "/a/sub", "1.jpg", 120, 1, 1)))
        repository.refreshFoldersLocked(listOf("/a"), 1)
        val folder = requireNotNull(dao.getFolder("/a"))
        val events = mutableListOf<LoadEvent>()
        assertTrue(repository.streamPages(folder, { events.add(it) }) { true })
        val first = (events.first() as LoadEvent.FirstScreen).items
        val progress = events.filterIsInstance<LoadEvent.Progress>()
        assertEquals(500, first.size)
        assertEquals(listOf(5000, 2, 0), progress.map { it.deltaItems.size })
        assertEquals(rows.map { it.toMediaItemSkeleton() }, first + progress.flatMap { it.deltaItems })
        assertTrue(progress.last().isFinal)
        events.clear()
        assertTrue(!repository.streamPages(folder, { events.add(it) }) { false })
        assertTrue(events.none { it is LoadEvent.Progress && it.isFinal })
    }

    @Test
    fun migration2Through6PreservesTheFolderIndexAndValidatesUnderRoom() {
        val dbName = "migration_test_2_4.db"
        context.deleteDatabase(dbName)

        // Create a version-2 database with the exact v2 schema (without folderPath+dateModifiedMs index).
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `media_items` (
                                `mediaType` TEXT NOT NULL,
                                `mediaStoreId` INTEGER NOT NULL,
                                `path` TEXT NOT NULL,
                                `folderPath` TEXT NOT NULL,
                                `name` TEXT NOT NULL,
                                `dateModifiedMs` INTEGER NOT NULL,
                                `sizeBytes` INTEGER NOT NULL,
                                `mimeType` TEXT NOT NULL,
                                `durationMs` INTEGER NOT NULL,
                                `width` INTEGER NOT NULL,
                                `height` INTEGER NOT NULL,
                                `generationAdded` INTEGER NOT NULL,
                                `generationModified` INTEGER NOT NULL,
                                `lastSeenScanId` INTEGER NOT NULL,
                                `updatedAtMs` INTEGER NOT NULL,
                                PRIMARY KEY(`mediaType`, `mediaStoreId`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_media_items_path` ON `media_items` (`path`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_folderPath` ON `media_items` (`folderPath`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_dateModifiedMs` ON `media_items` (`dateModifiedMs`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_name` ON `media_items` (`name`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_sizeBytes` ON `media_items` (`sizeBytes`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_mediaType_dateModifiedMs` ON `media_items` (`mediaType`, `dateModifiedMs`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_mediaType_name` ON `media_items` (`mediaType`, `name`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_mediaType_sizeBytes` ON `media_items` (`mediaType`, `sizeBytes`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_lastSeenScanId` ON `media_items` (`lastSeenScanId`)")
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `folder_index` (
                                `path` TEXT NOT NULL,
                                `name` TEXT NOT NULL,
                                `itemCount` INTEGER NOT NULL,
                                `thumbnail` TEXT,
                                `imageCount` INTEGER NOT NULL,
                                `videoCount` INTEGER NOT NULL,
                                `totalSizeBytes` INTEGER NOT NULL,
                                `latestDateModifiedMs` INTEGER NOT NULL,
                                `updatedAtMs` INTEGER NOT NULL,
                                PRIMARY KEY(`path`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_index_latestDateModifiedMs` ON `folder_index` (`latestDateModifiedMs`)")
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `media_sync_state` (
                                `volumeName` TEXT NOT NULL,
                                `version` TEXT,
                                `generation` INTEGER NOT NULL,
                                `syncedAtMs` INTEGER NOT NULL,
                                PRIMARY KEY(`volumeName`)
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.execSQL(
            "INSERT INTO media_sync_state VALUES ('external', 'old-version', 41, 1000)"
        )
        helper.writableDatabase.close()
        helper.close()

        val migrated = Room.databaseBuilder(context, MediaIndexDatabase::class.java, dbName)
            .addMigrations(MediaIndexDatabase.MIGRATION_1_2, MediaIndexDatabase.MIGRATION_2_3,
                MediaIndexDatabase.MIGRATION_3_4, MediaIndexDatabase.MIGRATION_4_5,
                MediaIndexDatabase.MIGRATION_5_6, MediaIndexDatabase.MIGRATION_6_7,
                MediaIndexDatabase.MIGRATION_7_8, MediaIndexDatabase.MIGRATION_8_9,
                MediaIndexDatabase.MIGRATION_9_10, MediaIndexDatabase.MIGRATION_10_11)
            .allowMainThreadQueries()
            .build()
        try {
            val rawDb = migrated.openHelper.writableDatabase
            runBlocking {
                assertEquals(41L, migrated.mediaIndexDao().getSyncState("external")?.generation)
                assertNull(migrated.mediaIndexDao().getBuild())
                assertEquals(0, migrated.mediaIndexDao().pendingCount())
            }
            val indexNames = mutableSetOf<String>()
            rawDb.query("PRAGMA index_list(`media_items`)").use { cursor ->
                val nameCol = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    indexNames.add(cursor.getString(nameCol))
                }
            }
            assertTrue(
                "Expected composite index after migration; found $indexNames",
                "index_media_items_folderPath_dateModifiedMs" in indexNames
            )
        } finally {
            migrated.close()
            context.deleteDatabase(dbName)
        }
    }

    private suspend fun seedTwoFolders(initialTimestamp: Long) {
        dao.upsertMedia(
            listOf(
                mediaEntity(
                    id = 1L,
                    path = "/albumA/a1.jpg",
                    folderPath = "/albumA",
                    name = "a1.jpg",
                    dateModifiedMs = 100L,
                    sizeBytes = 100L,
                    scanId = initialTimestamp
                ),
                mediaEntity(
                    id = 2L,
                    path = "/albumA/a2.jpg",
                    folderPath = "/albumA",
                    name = "a2.jpg",
                    dateModifiedMs = 200L,
                    sizeBytes = 200L,
                    scanId = initialTimestamp
                ),
                mediaEntity(
                    id = 3L,
                    path = "/albumB/b1.jpg",
                    folderPath = "/albumB",
                    name = "b1.jpg",
                    dateModifiedMs = 300L,
                    sizeBytes = 300L,
                    scanId = initialTimestamp
                )
            )
        )
        repository.refreshFoldersLocked(listOf("/albumA", "/albumB"), initialTimestamp)
    }

    private fun mediaEntity(
        id: Long,
        path: String,
        folderPath: String,
        name: String,
        dateModifiedMs: Long,
        sizeBytes: Long,
        scanId: Long
    ) = MediaIndexEntity(
        mediaType = MEDIA_INDEX_TYPE_IMAGE,
        mediaStoreId = id,
        path = path,
        folderPath = folderPath,
        name = name,
        dateModifiedMs = dateModifiedMs,
        sizeBytes = sizeBytes,
        mimeType = "image/jpeg",
        durationMs = 0L,
        width = 0,
        height = 0,
        generationAdded = 1L,
        generationModified = 1L,
        lastSeenScanId = scanId,
        updatedAtMs = scanId
    )
}
