package org.iurl.litegallery

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
        assertTrue(HomeFolderPreferences.eligible("mediastore-folder://external_primary/DCIM/Camera"))
        assertFalse(HomeFolderPreferences.eligible("mediastore-folder://external/DCIM/Camera"))
        assertFalse(HomeFolderPreferences.eligible("smb://test/share"))
    }

    @Test
    fun hidingAppliesBeforeFolderSearchAndPinsAndNeverChangesTheAuthorizedSnapshot() {
        val local = MediaFolder("Camera", main, 100_000)
        val removable = MediaFolder("Camera", card, 3)
        val virtual = MediaFolder("Camera", "mediastore-folder://external_primary/DCIM/Camera", 4)
        val folders = listOf(local, removable, virtual)
        val rules = HomeFolderRules(setOf(main, card), setOf(main, virtual.path, "/unmounted"))
        val query = FolderSearchQuery("camera", NameMatcher.compile("camera"))
        for (preview in listOf(true, false)) {
            val source = folders.map { it.copy(indexing = preview) }
            val result = HomeFolderSorter.sort(HomeFolderFilter.apply(rules.visible(source), query),
                pinnedPaths = rules.pinned)
            assertEquals(listOf(removable.copy(pinned = true, indexing = preview)), result)
            assertEquals(if (preview) emptyList() else listOf(local, virtual), rules.restorable(source))
            assertEquals(100_007, source.sumOf { it.itemCount })
            assertTrue(HomeFolderRules(hiddenUnavailable = true).visible(source).isEmpty())
            assertSame(source, HomeFolderRules.EMPTY.visible(source))
        }
        assertTrue(rules.restorable(listOf(removable)).isEmpty())
        assertEquals(listOf(local), rules.restorable(listOf(local)))
    }

    @Test
    fun thousandsOfChoicesUseOnlyCurrentKeysAndDoNotCreateFolders() {
        val folders = List(10_000) { MediaFolder("Camera", "/storage/$it/Camera", 1) }
        val rules = HomeFolderRules.from(folders.mapIndexed { i, f ->
            HomeFolderChoice(f.path, pinned = i % 3 == 0, hidden = i % 2 == 0)
        })
        assertEquals(5_000, rules.hidden.size)
        assertEquals(3_334, rules.pinned.size)
        val mounted = folders.takeLast(101)
        assertEquals(mounted.filter { it.path !in rules.hidden }, rules.visible(mounted))
        assertEquals(50, rules.restorable(mounted).size)
    }

    @Test
    fun restoreAndExplicitResetOnlyRemoveHiding() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
        try {
            val prefs = database.folderPreferenceDao()
            val customized = FolderPreference(main, pinned = true, customRank = 8, coverRef = "cover")
            prefs.save(customized)
            prefs.change(main, hidden = true)
            prefs.change(card, hidden = true)
            val both = HomeFolderRules.from(prefs.homeChoices())
            assertEquals(setOf(main), both.pinned)
            assertEquals(setOf(main, card), both.hidden)
            prefs.change(main, hidden = false)
            assertEquals(customized, prefs.preference(main))
            prefs.change(main, hidden = true)
            prefs.change(card, hidden = false)
            assertNull(prefs.preference(card))
            prefs.change(card, hidden = true)
            assertEquals(HomeFolderRules(pinned = setOf(main)), HomeFolderRules.from(prefs.resetHidden()))
            assertEquals(customized, prefs.preference(main))
            assertNull(prefs.preference(card))
        } finally {
            database.close()
        }
    }

    @Test
    fun unpinPreservesOtherPreferencesAndRebuildingOnlyClearsDerivedData() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
        try {
            val prefs = database.folderPreferenceDao()
            val choice = FolderPreference(main, hidden = true, customRank = 200)
            prefs.save(choice)
            prefs.change(main, pinned = true)
            prefs.change(card, pinned = true)
            database.mediaIndexDao().apply {
                clearMedia()
                clearFolderIndex()
                clearPending()
                clearBuild()
            }
            assertEquals(setOf(main, card), HomeFolderRules.from(prefs.homeChoices()).pinned)
            assertEquals(setOf(main), HomeFolderRules.from(prefs.homeChoices()).hidden)
            prefs.change(main, pinned = false)
            assertEquals(choice, prefs.preference(main))
            assertTrue(prefs.change(card, pinned = false).none { it.pinned })
            assertNull(prefs.preference(card))
        } finally {
            database.close()
        }
    }
}
