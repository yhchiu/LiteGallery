package org.iurl.litegallery

import android.content.Context
import android.net.Uri
import android.system.Os
import android.system.StructStat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.FileTime
import java.io.File

// Robolectric's default Linux shadow reports inode zero. Use actual host file attributes
// for these tests. The Android device tests run the unmodified Os implementation.
@Implements(Os::class)
class TrashStatShadow {
    companion object {
        @JvmStatic
        @Implementation
        fun lstat(path: String): StructStat {
            val attrs = Files.readAttributes(File(path).toPath(), "unix:dev,ino,mode,size,lastModifiedTime",
                LinkOption.NOFOLLOW_LINKS)
            return StructStat(attrs["dev"] as Long, attrs["ino"] as Long, attrs["mode"] as Int,
                1L, 0, 0, 0L, attrs["size"] as Long, 0L,
                (attrs["lastModifiedTime"] as FileTime).toMillis() / 1000L, 0L, 0L, 0L)
        }
    }
}

// Robolectric's S_ISREG returns false for the host's Linux regular file mode (0100644).
@Implements(android.system.OsConstants::class)
class TrashModeShadow {
    companion object {
        @JvmStatic
        @Implementation
        fun S_ISREG(mode: Int): Boolean = (mode and 0xf000) == 0x8000
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], shadows = [TrashStatShadow::class, TrashModeShadow::class])
class TrashBinStoreTest {
    companion object {
        private const val TRASH_DB_NAME = "trash_bin.db"
    }

    private lateinit var context: Context
    private lateinit var sandboxDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        sandboxDir = File(context.cacheDir, "trash-bin-store-test")
        resetState()
    }

    @After
    fun tearDown() {
        resetState()
    }

    @Test
    fun unusedTrashDoesNotCreateADatabaseDuringCleanup() {
        assertFalse(context.getDatabasePath(TRASH_DB_NAME).exists())
        assertTrue(TrashBinStore.cleanupExpiredTrash(context).removedUris.isEmpty())
        assertFalse(context.getDatabasePath(TRASH_DB_NAME).exists())
    }

    @Test
    fun cleanupHonorsDisabledRetentionAndStrictCutoff() {
        val now = 1_800_000_000_000L
        val cutoff = now - 30L * 86_400_000L
        val files = listOf(cutoff - 1, cutoff, cutoff + 1).map { time ->
            val file = createTrashedFile(".trashed-$time.jpg", now)
            TrashBinStore.rememberTrashedFile(context, Uri.fromFile(file), null, file.name, trashedAtMs = time)
            file
        }
        setRetentionDays(0)
        assertTrue(TrashBinStore.cleanupExpiredTrash(context, now).removedUris.isEmpty())
        assertTrue(files.all { it.exists() })

        setRetentionDays(30)
        val expired = Uri.fromFile(files.first()).toString()
        assertEquals(listOf(expired), TrashBinStore.cleanupExpiredTrash(context, now).removedUris)
        assertFalse(files.first().exists())
        assertTrue(files.drop(1).all { it.exists() })
        assertEquals(2, TrashBinStore.getTrashedRecords(context).size)
    }

    @Test
    fun cleanupExpiredTrash_doesNotDeleteRecentlyTrashedOldFile() {
        setRetentionDays(30)

        val nowMs = System.currentTimeMillis()
        val oldModifiedMs = nowMs - 180L * 24L * 60L * 60L * 1000L
        val trashedFile = createTrashedFile("${TrashBinStore.TRASH_FILE_PREFIX}image.jpg", oldModifiedMs)
        val trashedUri = Uri.fromFile(trashedFile)

        TrashBinStore.rememberTrashedFile(
            context = context,
            trashedUri = trashedUri,
            originalUri = null,
            originalName = "image.jpg",
            trashedAtMs = nowMs
        )

        val cleanupResult = TrashBinStore.cleanupExpiredTrash(
            context = context,
            nowMs = nowMs + 24L * 60L * 60L * 1000L
        )

        assertTrue(cleanupResult.removedUris.isEmpty())
        assertTrue(cleanupResult.removedScannerPaths.isEmpty())
        assertTrue(trashedFile.exists())
        assertEquals(trashedUri.toString(), TrashBinStore.getTrashedRecords(context).single().trashedUri)
        assertEquals(trashedUri.toString(), TrashBinStore.getTrashedRecord(context, trashedUri.toString())?.trashedUri)
    }

    @Test
    fun cleanupExpiredTrash_deletesEntriesOlderThanRetentionByTrashedAt() {
        setRetentionDays(30)

        val nowMs = System.currentTimeMillis()
        val expiredTrashedAtMs = nowMs - 45L * 24L * 60L * 60L * 1000L
        val trashedFile = createTrashedFile("${TrashBinStore.TRASH_FILE_PREFIX}video.mp4", nowMs)
        val trashedUri = Uri.fromFile(trashedFile)

        TrashBinStore.rememberTrashedFile(
            context = context,
            trashedUri = trashedUri,
            originalUri = null,
            originalName = "video.mp4",
            trashedAtMs = expiredTrashedAtMs
        )

        val cleanupResult = TrashBinStore.cleanupExpiredTrash(context, nowMs)

        assertTrue(cleanupResult.removedUris.contains(trashedUri.toString()))
        assertTrue(cleanupResult.removedScannerPaths.contains(trashedFile.absolutePath))
        assertFalse(trashedFile.exists())
        assertEquals(emptyList<TrashBinDatabase.TrashRecord>(), TrashBinStore.getTrashedRecords(context))
        assertEquals(null, TrashBinStore.getTrashedRecord(context, trashedUri.toString()))
    }

    @Test
    fun rememberTrashedFile_storesFallbackOriginalNameWhenOriginalNameIsBlank() {
        val nowMs = System.currentTimeMillis()
        val trashedUri = Uri.parse("file:///storage/emulated/0/DCIM/${TrashBinStore.TRASH_FILE_PREFIX}12-legacy.jpg")

        TrashBinStore.rememberTrashedFile(
            context = context,
            trashedUri = trashedUri,
            originalUri = null,
            originalName = "",
            originalPathHint = "C:\\original\\legacy.jpg",
            trashedAtMs = nowMs
        )

        val storedRecord = TrashBinStore.getTrashedRecord(context, trashedUri.toString())

        assertEquals("legacy.jpg", storedRecord?.originalName)
        assertEquals("C:\\original\\legacy.jpg", storedRecord?.originalPathHint)
        assertEquals(trashedUri.toString(), storedRecord?.trashedUri)
    }

    @Test
    fun fallbackOriginalNameFromTrashedName_parsesKnownFormats() {
        assertEquals("photo.jpg", TrashBinStore.fallbackOriginalNameFromTrashedName(".trashed-photo.jpg"))
        assertEquals("photo.jpg", TrashBinStore.fallbackOriginalNameFromTrashedName(".trashed-12-photo.jpg"))
        assertEquals("plain.jpg", TrashBinStore.fallbackOriginalNameFromTrashedName("plain.jpg"))
    }

    @Test
    fun upgradeV2KeepsNamesUrisAndTimesWithoutGrantingAutomaticDeletion() {
        val path = createTrashedFile(".trashed-kept.jpg", 1234567890000)
        val file = Uri.fromFile(path).toString()
        val doc = "content://docs/document/1"
        context.openOrCreateDatabase(TRASH_DB_NAME, 0, null).use { db ->
            db.execSQL("CREATE TABLE trash_records(trashed_uri TEXT PRIMARY KEY NOT NULL, " +
                "original_uri TEXT, original_name TEXT NOT NULL, original_path_hint TEXT, trashed_at INTEGER NOT NULL)")
            db.execSQL("INSERT INTO trash_records VALUES (?,?,?,?,?)",
                arrayOf(file, "file:///a.jpg", "原檔.jpg", "/a.jpg", 42L))
            db.execSQL("INSERT INTO trash_records VALUES (?,?,?,?,?)",
                arrayOf(doc, null, "文 件.jpg", null, 43L))
            db.version = 2
        }
        setRetentionDays(1)
        assertTrue(TrashBinStore.cleanupExpiredTrash(context).removedUris.isEmpty())
        val db = TrashBinDatabase.getInstance(context)
        assertEquals(3, db.readableDatabase.version)
        assertEquals(setOf(
            TrashBinDatabase.TrashRecord(file, "file:///a.jpg", "原檔.jpg", "/a.jpg", 42L),
            TrashBinDatabase.TrashRecord(doc, null, "文 件.jpg", null, 43L)
        ), db.getAllRecords().toSet())
        assertTrue(path.exists())
    }

    @Test
    fun upgradeV1KeepsPathBasedRestoreInformation() {
        context.openOrCreateDatabase(TRASH_DB_NAME, 0, null).use { db ->
            db.execSQL("CREATE TABLE trash_records(path TEXT PRIMARY KEY NOT NULL, " +
                "original_name TEXT NOT NULL, trashed_at INTEGER NOT NULL)")
            db.execSQL("INSERT INTO trash_records VALUES ('/dcim/.trashed-a.jpg', 'a.jpg', 123)")
            db.version = 1
        }
        assertEquals(TrashBinDatabase.TrashRecord("/dcim/.trashed-a.jpg", null, "a.jpg", null, 123),
            TrashBinStore.getTrashedRecords(context).single())
    }

    @Test
    fun unexpectedNewerVersionDoesNotDropRows() {
        context.openOrCreateDatabase(TRASH_DB_NAME, 0, null).use { db ->
            db.execSQL("CREATE TABLE trash_records(info TEXT)")
            db.execSQL("INSERT INTO trash_records VALUES ('unchanged')")
            db.version = 4
        }
        assertTrue(runCatching { TrashBinDatabase.getInstance(context).writableDatabase }.isFailure)
        context.openOrCreateDatabase(TRASH_DB_NAME, 0, null).use { db ->
            assertEquals(4, db.version)
            db.rawQuery("SELECT info FROM trash_records", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("unchanged", c.getString(0))
            }
        }
    }

    @Test
    fun reservationsAreExclusiveAndHiddenUntilExactSettlement() {
        val db = TrashBinDatabase.getInstance(context)
        val row = TrashBinDatabase.TrashRecord("file:///x/.trashed-a.jpg", "file:///x/a.jpg",
            "a.jpg", "/x/a.jpg", 10L, "original", pending = true)
        db.insert(row)
        assertTrue(runCatching { db.insert(row.copy(originalName = "wrong.jpg")) }.isFailure)
        assertTrue(runCatching { db.settle(row.copy(fileStamp = "wrong"), true) }.isFailure)
        db.removeByTrashedUris(listOf(row.trashedUri))
        assertEquals(listOf(row), db.pendingMoves())
        assertTrue(db.expiredFiles(Long.MAX_VALUE).isEmpty())
        assertTrue(db.getAllRecords().isEmpty())
        assertEquals(null, db.getRecordByTrashedUri(row.trashedUri))
        db.settle(row, moved = true)
        assertTrue(db.pendingMoves().isEmpty())
        assertTrue(runCatching { db.settle(row, moved = false) }.isFailure)
        assertEquals(row.copy(pending = false), db.getRecordByTrashedUri(row.trashedUri))
        assertEquals(listOf(row.trashedUri to "original"), db.expiredFiles(11))
    }

    private fun setRetentionDays(days: Int) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(TrashBinStore.TRASH_RETENTION_DAYS_KEY, days.toString())
            .commit()
    }

    private fun createTrashedFile(fileName: String, lastModifiedMs: Long): File {
        if (!sandboxDir.exists()) {
            sandboxDir.mkdirs()
        }
        val file = File(sandboxDir, fileName)
        file.writeText("test")
        file.setLastModified(lastModifiedMs)
        return file
    }

    private fun resetState() {
        resetDatabase()

        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .clear()
            .commit()

        if (sandboxDir.exists()) {
            sandboxDir.deleteRecursively()
        }
        sandboxDir.mkdirs()
    }

    private fun resetDatabase() {
        runCatching {
            val instanceField = TrashBinDatabase::class.java.getDeclaredField("INSTANCE")
            instanceField.isAccessible = true
            (instanceField.get(null) as? TrashBinDatabase)?.close()
            instanceField.set(null, null)
        }
        context.deleteDatabase(TRASH_DB_NAME)
    }
}
