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

    private fun createV4(includeRows: Boolean = true) {
        val sql = checkNotNull(javaClass.getResourceAsStream("/room/media-index-v4.sql"))
            .bufferedReader().use { it.readText() }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    sql.lineSequence().filterNot { it.trimStart().startsWith("--") }
                        .joinToString("\n").split(';').map { it.trim() }
                        .filter { it.isNotEmpty() && (includeRows || !it.startsWith("INSERT INTO")) }
                        .forEach { db.execSQL(it) }
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                    error("Expected a fresh v4 fixture")
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(config).use {
            assertEquals(4, it.writableDatabase.version)
        }
    }

    @Test
    fun upgradingEmptyV4LeavesTheLibraryAndPreferencesEmpty() {
        context.deleteDatabase(name)
        try {
            createV4(includeRows = false)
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
            createV4()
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

    private fun open(migration: Migration = MediaIndexDatabase.MIGRATION_4_5) =
        Room.databaseBuilder(context, MediaIndexDatabase::class.java, name)
            .addMigrations(migration)
            .allowMainThreadQueries()
            .build()

    @Test
    fun openingAndReopeningPreservesPublishedRowsAndSeparateBuildProgress() {
        context.deleteDatabase(name)
        try {
            createV4()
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
