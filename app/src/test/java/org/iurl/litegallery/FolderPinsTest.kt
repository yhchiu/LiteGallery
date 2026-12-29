package org.iurl.litegallery

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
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
class FolderPinsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val main = "/storage/emulated/0/DCIM/Camera"
    private val card = "/storage/ABCD-1234/DCIM/Camera"

    @Test
    fun partitionsOnlyVisibleFoldersAndKeepsSortOrderInsideBothGroups() {
        val folders = listOf(main, card, "/storage/emulated/0/Pictures", "/storage/emulated/0/DCIM/camera")
            .mapIndexed { i, path ->
                MediaFolder(path.substringAfterLast('/'), path, 1,
                    totalSizeBytes = i * 21L, latestDateModifiedMs = 100L - i)
            }
        val keys = setOf(card, folders[2].path, "/missing")
        for (order in listOf("date_desc", "date_asc", "name_desc", "name_asc", "size_desc", "size_asc")) {
            val normal = HomeFolderSorter.sort(folders, order)
            val result = HomeFolderSorter.sort(folders, order, keys)
            assertEquals(normal.filter { it.path in keys }.map { it.path }, result.take(2).map { it.path })
            assertTrue(result.take(2).all { it.pinned })
            assertEquals(normal.filterNot { it.path in keys }, result.drop(2))
            assertEquals(listOf(folders.first()), HomeFolderSorter.sort(folders.take(1), order, keys))
        }
        assertTrue(folders.none { it.pinned })
        assertTrue(FolderPins.eligible("mediastore-folder://external_primary/DCIM/Camera"))
        assertFalse(FolderPins.eligible("mediastore-folder://external/DCIM/Camera"))
        assertFalse(FolderPins.eligible("smb://test/share"))
    }

    @Test
    fun unpinPreservesOtherPreferencesAndRebuildingOnlyClearsDerivedData() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
        try {
            val prefs = database.folderPreferenceDao()
            val choice = FolderPreference(main, hidden = true, customRank = 200)
            prefs.save(choice)
            prefs.setPinned(main, true)
            prefs.setPinned(card, true)
            database.mediaIndexDao().apply {
                clearMedia()
                clearFolderIndex()
                clearPending()
                clearBuild()
            }
            assertEquals(setOf(main, card), prefs.pinnedKeys().toSet())
            prefs.setPinned(main, false)
            assertEquals(choice, prefs.preference(main))
            assertTrue(prefs.setPinned(card, false).isEmpty())
            assertNull(prefs.preference(card))
        } finally {
            database.close()
        }
    }
}
