package org.iurl.litegallery

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaIndexV4Test {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "media-index-v4-test.db"

    private fun createFixture(includeRows: Boolean = true, version: Int = 4) {
        fun read(file: String) = checkNotNull(javaClass.getResourceAsStream("/room/$file.sql"))
            .bufferedReader().use { it.readText() }
        val sql = read("media-index-v4") + (5..version).joinToString("") {
            "\n" + read("media-index-v$it-additions")
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    sql.lineSequence().filterNot { it.trimStart().startsWith("--") }
                        .joinToString("\n").split(';').map { it.trim() }
                        .filter { it.isNotEmpty() && (includeRows || !it.startsWith("INSERT INTO")) }
                        .forEach { db.execSQL(it) }
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                    error("Expected a fresh fixture")
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(config).use {
            assertEquals(version, it.writableDatabase.version)
        }
    }

    @Test
    fun upgradingEmptyV4LeavesTheLibraryAndPreferencesEmpty() {
        context.deleteDatabase(name)
        try {
            createFixture(includeRows = false)
            val database = open()
            try {
                runBlocking {
                    assertEquals(0, database.mediaIndexDao().getMediaCount())
                    assertTrue(database.mediaIndexDao().getFolders().isEmpty())
                    assertTrue(database.folderPreferenceDao().homeChoices().isEmpty())
                }
            } finally {
                database.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun interruptedUpgradeCanBeRetriedWithTheOriginalData() {
        context.deleteDatabase(name)
        try {
            createFixture()
            val interrupted = object : Migration(4, 5) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    MediaIndexDatabase.MIGRATION_4_5.migrate(db)
                    error("Interrupted migration")
                }
            }
            val first = open(interrupted)
            try {
                assertThrows(IllegalStateException::class.java) { first.openHelper.writableDatabase }
            } finally {
                first.close()
            }
            val retried = open()
            try {
                runBlocking { assertSnapshots(retried.mediaIndexDao()) }
            } finally {
                retried.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun open(
        migration: Migration = MediaIndexDatabase.MIGRATION_4_5,
        positions: Migration = MediaIndexDatabase.MIGRATION_5_6,
        playback: Migration = MediaIndexDatabase.MIGRATION_6_7,
        favorites: Migration = MediaIndexDatabase.MIGRATION_7_8,
        changes: Migration = MediaIndexDatabase.MIGRATION_8_9,
        searches: Migration = MediaIndexDatabase.MIGRATION_9_10,
        albums: Migration = MediaIndexDatabase.MIGRATION_10_11
    ) =
        Room.databaseBuilder(context, MediaIndexDatabase::class.java, name)
            .addMigrations(migration, positions, playback, favorites, changes, searches, albums)
            .allowMainThreadQueries()
            .build()

    @Test
    fun openingAndReopeningPreservesPublishedRowsAndSeparateBuildProgress() {
        context.deleteDatabase(name)
        try {
            createFixture()
            repeat(2) { attempt ->
                val database = open()
                try {
                    runBlocking {
                        assertSnapshots(database.mediaIndexDao())
                        val prefs = database.folderPreferenceDao()
                        val primary = "/storage/emulated/0/DCIM/Camera"
                        if (attempt == 0) {
                            assertTrue(prefs.homeChoices().isEmpty())
                            prefs.change(primary, pinned = true, hidden = true)
                        }
                        assertEquals(listOf(HomeFolderChoice(primary, pinned = true, hidden = true)), prefs.homeChoices())
                    }
                } finally {
                    database.close()
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun v5UpgradeKeepsPreferencesAndScanProgressEvenAfterInterruptedMigration() {
        for (populated in listOf(false, true)) {
            context.deleteDatabase(name)
            try {
                createFixture(includeRows = populated, version = 5)
                val interrupted = object : Migration(5, 6) {
                    override fun migrate(db: SupportSQLiteDatabase) {
                        MediaIndexDatabase.MIGRATION_5_6.migrate(db)
                        error("Interrupted migration")
                    }
                }
                val failed = open(positions = interrupted)
                try {
                    assertThrows(IllegalStateException::class.java) { failed.openHelper.writableDatabase }
                } finally {
                    failed.close()
                }
                repeat(2) {
                    val db = open()
                    try {
                        val raw = db.openHelper.writableDatabase
                        assertEquals(11, raw.version)
                        raw.query("SELECT count(*) FROM folder_positions").use { rows ->
                            assertTrue(rows.moveToFirst())
                            assertEquals(0, rows.getInt(0))
                        }
                        runBlocking {
                            val folder = "/storage/emulated/0/DCIM/Camera"
                            if (populated) assertSnapshots(db.mediaIndexDao())
                            else assertEquals(0, db.mediaIndexDao().getMediaCount())
                            val expected = if (populated)
                                FolderPreference(folder, true, true, 7, "image-v1|external_primary|11|5|v")
                            else null
                            assertEquals(expected, db.folderPreferenceDao().preference(folder))
                        }
                    } finally {
                        db.close()
                    }
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    @Test
    fun v6UpgradeKeepsPositionsAndStartsWithNoPlaybackEvenAfterInterruption() {
        for (populated in listOf(false, true)) {
            context.deleteDatabase(name)
            try {
                createFixture(includeRows = populated, version = 6)
                val interrupted = object : Migration(6, 7) {
                    override fun migrate(db: SupportSQLiteDatabase) {
                        MediaIndexDatabase.MIGRATION_6_7.migrate(db)
                        error("Interrupted migration")
                    }
                }
                val failed = open(playback = interrupted)
                try {
                    assertThrows(IllegalStateException::class.java) { failed.openHelper.writableDatabase }
                } finally {
                    failed.close()
                }
                repeat(2) {
                    val db = open()
                    try {
                        assertEquals(11, db.openHelper.writableDatabase.version)
                        runBlocking {
                            val folder = "/storage/emulated/0/DCIM/Camera"
                            if (populated) assertSnapshots(db.mediaIndexDao())
                            else assertEquals(0, db.mediaIndexDao().getMediaCount())
                            assertEquals(if (populated) -13 else null, db.folderPositionDao().position(folder)?.offsetPx)
                            assertEquals(populated, db.folderPreferenceDao().preference(folder)?.hidden == true)
                            db.openHelper.readableDatabase.query("SELECT count(*) FROM playback_history").use {
                                assertTrue(it.moveToFirst())
                                assertEquals(0, it.getInt(0))
                            }
                        }
                    } finally {
                        db.close()
                    }
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    @Test
    fun v7UpgradePreservesPersonalDataAndStagingAfterFailureAndReopen() {
        for (populated in listOf(false, true)) {
            context.deleteDatabase(name)
            try {
                createFixture(includeRows = populated, version = 7)
                val interrupted = object : Migration(7, 8) {
                    override fun migrate(db: SupportSQLiteDatabase) {
                        MediaIndexDatabase.MIGRATION_7_8.migrate(db)
                        error("Interrupted favorites migration")
                    }
                }
                val failed = open(favorites = interrupted)
                try {
                    assertThrows(IllegalStateException::class.java) { failed.openHelper.writableDatabase }
                } finally {
                    failed.close()
                }
                val mark = FavoriteEntity(FavoriteIdentity("external_primary", "original", "image", 11, 5,
                    1024, 1000), addedAtMs = 123)
                repeat(2) { attempt ->
                    val db = open()
                    try {
                        assertEquals(11, db.openHelper.writableDatabase.version)
                        runBlocking {
                            val folder = "/storage/emulated/0/DCIM/Camera"
                            if (populated) assertSnapshots(db.mediaIndexDao())
                            else assertEquals(0, db.mediaIndexDao().getMediaCount())
                            assertEquals(if (populated) -13 else null, db.folderPositionDao().position(folder)?.offsetPx)
                            assertEquals(populated, db.folderPreferenceDao().preference(folder)?.hidden == true)
                            assertEquals(if (populated) 6000L else null, db.playbackHistoryDao().entry(12)?.positionMs)
                            val dao = db.favoriteDao()
                            assertEquals(attempt == 1, dao.hasEntries())
                            if (attempt == 0) dao.insert(mark)
                            else assertEquals(mark, dao.find("external_primary", "original", "image", 11, 5))
                        }
                    } finally {
                        db.close()
                    }
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    @Test
    fun v8InterruptedUpgradePreservesFavoritesAndOutstandingChangesSurviveReopen() {
        for (populated in listOf(true, false)) {
            context.deleteDatabase(name)
            try {
                createFixture(includeRows = populated, version = 8)
                val failed = open(changes = object : Migration(8, 9) {
                    override fun migrate(db: SupportSQLiteDatabase) {
                        MediaIndexDatabase.MIGRATION_8_9.migrate(db)
                        error("Interrupted change journal migration")
                    }
                })
                try {
                    assertThrows(IllegalStateException::class.java) { failed.openHelper.writableDatabase }
                } finally {
                    failed.close()
                }
                val identity = FavoriteIdentity("external_primary", "original", "image", 11, 5, 1024, 101)
                repeat(2) { attempt ->
                    val db = open()
                    try {
                        assertEquals(11, db.openHelper.writableDatabase.version)
                        runBlocking {
                            val dao = db.mediaChangeDao()
                            val coordinator = MediaChangeCoordinator(db)
                            if (populated) assertSnapshots(db.mediaIndexDao())
                            if (attempt == 0 || !populated) assertTrue(dao.unresolved("").isEmpty())
                            assertEquals(populated, db.favoriteDao().hasEntries())
                            if (populated) {
                                if (attempt == 0) {
                                    val row = db.favoriteDao().find("external_primary", "original", "image", 11, 5)
                                    assertEquals(FavoriteEntity(identity, 123), row)
                                    val operation = checkNotNull(coordinator.prepare(identity, MediaChangeAction.TRASH))
                                    coordinator.attach(listOf(operation))
                                } else {
                                    val pending = dao.unresolved("").single()
                                    assertEquals(identity, pending.source)
                                    assertEquals(pending, dao.awaiting(checkNotNull(pending.requestId), "").single())
                                    assertTrue(coordinator.resolve(pending, MediaChangeCoordinator.Outcome.Cancelled))
                                    assertEquals(FavoriteEntity(identity, 123),
                                        db.favoriteDao().find("external_primary", "original", "image", 11, 5))
                                }
                            }
                        }
                    } finally {
                        db.close()
                    }
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    @Test fun v10UpgradeRetainsSmartAlbumsAndRetriesInterruptedMigration() {
        context.deleteDatabase(name)
        try {
            createFixture(version = 10)
            val interrupted = open(albums = object : Migration(10, 11) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    MediaIndexDatabase.MIGRATION_10_11.migrate(db)
                    error("interrupted")
                }
            })
            try {
                assertThrows(IllegalStateException::class.java) { interrupted.openHelper.writableDatabase }
            } finally { interrupted.close() }
            repeat(2) {
                val db = open()
                try {
                    assertEquals(11, db.openHelper.writableDatabase.version)
                    runBlocking {
                        val shortcut = checkNotNull(db.savedSearchDao().get(1))
                        assertTrue(shortcut.showAsAlbum)
                        assertEquals("future", shortcut.definitionJson)
                        assertSnapshots(db.mediaIndexDao())
                        assertTrue(db.favoriteDao().hasEntries())
                        assertTrue(!db.albumDao().hasAlbums())
                    }
                } finally { db.close() }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun v9UpgradePreservesPersonalDataAndRulesSurviveIndexReplacement() {
        context.deleteDatabase(name)
        try {
            createFixture(version = 9)
            val failed = open(searches = object : Migration(9, 10) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    MediaIndexDatabase.MIGRATION_9_10.migrate(db)
                    error("Interrupted rule migration")
                }
            })
            try {
                assertThrows(IllegalStateException::class.java) { failed.openHelper.writableDatabase }
            } finally {
                failed.close()
            }
            val folder = "/storage/emulated/0/DCIM/Camera"
            val rule = SavedSearchDefinition("old*", SearchFilterState(), "name_asc", FolderGroupBy.SIZE)
                .inFolder(folder)
            repeat(2) { attempt ->
                val db = open()
                try {
                    assertEquals(11, db.openHelper.writableDatabase.version)
                    runBlocking {
                        val dao = db.savedSearchDao()
                        if (attempt == 0) {
                            assertSnapshots(db.mediaIndexDao())
                            assertTrue(dao.labels().isEmpty())
                            assertTrue(SavedSearchStore(db).save("reopen", rule) is SavedSearchStore.Result.Saved)
                            db.mediaIndexDao().apply {
                                clearMedia()
                                clearFolderIndex()
                                publishPending()
                            }
                        }
                        assertEquals(rule, dao.named("reopen")?.decode())
                        assertEquals(1, db.mediaIndexDao().getMediaCount())
                        assertEquals(-13, db.folderPositionDao().position(folder)?.offsetPx)
                        assertEquals(true, db.folderPreferenceDao().preference(folder)?.hidden)
                        assertEquals(6000L, db.playbackHistoryDao().entry(12)?.positionMs)
                        assertTrue(db.favoriteDao().hasEntries())
                        assertEquals("pending-1", db.mediaChangeDao().awaiting("request-1", "").single().operationId)
                    }
                } finally {
                    db.close()
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private suspend fun assertSnapshots(dao: MediaIndexDao) {
        assertEquals(2, dao.getMediaCount())
        assertEquals(7L, dao.getSyncState("external")?.generation)
        val folders = dao.getFolders().associateBy { it.path }
        val primary = "/storage/emulated/0/DCIM/Camera"
        val card = "/storage/ABCD-1234/DCIM/Camera"
        assertEquals(setOf(primary, card), folders.keys)
        assertEquals(1024L, folders.getValue(primary).totalSizeBytes)
        assertEquals(4096L, folders.getValue(card).totalSizeBytes)
        assertEquals("old.jpg", dao.skeletonPage(primary, Long.MAX_VALUE, 0, 10).single().name)
        assertTrue(dao.skeletonPage(card, Long.MAX_VALUE, 0, 10).single().isVideo)
        assertEquals(MediaIndexBuild(version = "new", generation = 8, scanId = 42, imageAfter = 31, itemCount = 1),
            dao.getBuild())
        assertEquals("new.jpg", dao.pendingPreview().single().item.name)
    }
}
