package org.iurl.litegallery

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class FolderOrderStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun testDatabase(block: suspend (FolderPreferenceDao) -> Unit) = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
        try {
            block(database.folderPreferenceDao())
            database.mediaIndexDao().apply {
                clearMedia()
                clearFolderIndex()
                clearPending()
                clearBuild()
            }
            assertTrue(database.folderPreferenceDao().orderedChoices().any { it.customRank != null })
        } finally {
            database.close()
        }
    }

    @Test
    fun ordinaryReadsOmitRanksAndPinAndHideEditsPreserveThem() = testDatabase { dao ->
        val a = FolderPreference("/a", pinned = true, coverRef = "cover")
        dao.save(a)
        val rows = dao.saveRanks(listOf(
            FolderRankChange("/a", true, null, 7L), FolderRankChange("/b", false, null, 11L)
        ))
        val ranks = mapOf("/a" to 7L, "/b" to 11L)
        assertEquals(ranks, HomeFolderRules.from(rows).ranks)
        assertEquals(a.copy(customRank = 7L), dao.preference("/a"))
        assertEquals(listOf(HomeFolderChoice("/a", true, false)), dao.homeChoices())
        assertEquals(ranks, HomeFolderRules.from(dao.change("/a", hidden = true, custom = true)).ranks)
        assertEquals(ranks, HomeFolderRules.from(dao.resetHidden(custom = true)).ranks)
        assertTrue(dao.change("/a", pinned = false).isEmpty())
        assertEquals(ranks, HomeFolderRules.from(dao.orderedChoices()).ranks)
        assertEquals("cover", dao.preference("/a")?.coverRef)
    }

    @Test
    fun staleOrHiddenRowInLaterBatchRollsBackEarlierChanges() = testDatabase { dao ->
        val changes = List(1_010) { FolderRankChange("/$it", false, null, it + 1L) }
        dao.save(FolderPreference("/1009", hidden = true))
        assertTrue(runCatching { dao.saveRanks(changes) }.isFailure)
        assertNull(dao.preference("/0"))
        assertNull(dao.preference("/999"))
        dao.change("/1009", hidden = false)
        assertEquals(1_010, dao.saveRanks(changes).size)
        val second = changes.map { it.copy(previous = it.rank, rank = it.rank * 2) }
        dao.save(FolderPreference("/1009", customRank = 22L))
        assertTrue(runCatching { dao.saveRanks(second) }.isFailure)
        assertEquals(1L, dao.preference("/0")?.customRank)
        assertEquals(22L, dao.preference("/1009")?.customRank)
    }
}
