package org.iurl.litegallery

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.iurl.litegallery.SavedSearchStore.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class SavedSearchTest {
    private val plain = SavedSearchDefinition("相片 ** %_\\\" ", SearchFilterState(), "name_desc", FolderGroupBy.TYPE)

    @Test fun preservesFixedDaysAcrossDstAndSystemZoneChange() {
        val before = TimeZone.getDefault()
        try {
            val zone = ZoneId.of("America/Los_Angeles")
            for ((date, hours) in listOf("2024-03-10" to 23, "2024-11-03" to 25, "2024-02-29" to 24)) {
                val day = LocalDate.parse(date)
                val range = checkNotNull(SearchDateRangeConverter.localDateRangeToTimeRange(day, day, zone))
                assertEquals(hours * 3600_000L, range.endMsExclusive - range.startMsInclusive)
                val rule = plain.copy(filters = SearchFilterState(MediaTypeFilter.VIDEOS, range,
                    0L..Long.MAX_VALUE, SearchDetails("/storage/ABCD/中文", "mp4",
                        VideoLength.MEDIUM, 12, MediaOrientation.PORTRAIT), zone.id))
                val json = SavedSearchCodec.encode(rule)
                TimeZone.setDefault(TimeZone.getTimeZone("Asia/Taipei"))
                assertEquals(rule, SavedSearchCodec.decode(1, json))
                assertEquals(rule.filters, SearchFilterState.restore(rule.filters.save()))
            }
        } finally {
            TimeZone.setDefault(before)
        }
    }

    @Test fun incompleteUnknownOrInvalidRulesNeverBroadenTheSearch() {
        val json = SavedSearchCodec.encode(plain)
        assertEquals(plain, SavedSearchCodec.decode(1, json))
        assertNull(SavedSearchCodec.decode(2, json))
        for (bad in listOf(
            "", json.dropLast(1), "$json{}", json.replace("\"folder\":null,", ""),
            json.replace("\"all\"", "\"other\""), json.replace("\"type\":\"all\"", "\"type\":\"all\",\"type\":\"all\""),
            json.replace("\"length\":\"any\"", "\"length\":\"short\""), json.replace("\"name_desc\"", "\"random\""),
            json.replace("\"mp\":\"0\"", "\"mp\":0"), json.replace("\"mp\":\"0\"", "\"mp\":\"3\""),
            json.replace("\"minBytes\":null", "\"minBytes\":\"1\""), json.replace("\"zone\":null", "\"zone\":\"invalid\""),
            json.replace("\"folder\":null", "\"folder\":\"smb://server/photos\""),
            json.replace("\"folder\":null", "\"folder\":\"/a/../b\""),
            json.replace("\"group\":\"type\"", "\"group\":\"unknown\"")
        )) {
            assertTrue(bad != json)
            assertNull(bad, SavedSearchCodec.decode(1, bad))
        }
    }

    @Test fun rejectsBlankAndImpossibleFilters() {
        assertThrows(IllegalArgumentException::class.java) { plain.copy(nameQuery = " ** ") }
        assertThrows(IllegalArgumentException::class.java) { SavedSearchStore.clean("   ") }
        assertThrows(IllegalArgumentException::class.java) { SavedSearchStore.clean("a".repeat(81)) }
        assertThrows(IllegalArgumentException::class.java) {
            plain.copy(filters = SearchFilterState(sizeRangeBytes = 2L..1L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            plain.copy(filters = SearchFilterState(details = SearchDetails(length = VideoLength.LONG)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            plain.copy(filters = SearchFilterState(details = SearchDetails(extension = "j%g")))
        }
        val scoped = plain.inFolder("/storage/emulated/0/Camera").copy(nameQuery = "")
        assertEquals(scoped, SavedSearchCodec.decode(1, SavedSearchCodec.encode(scoped)))
    }

    private fun withDb(block: (MediaIndexDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), MediaIndexDatabase::class.java).build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    @Test fun concurrentSavesConflictAndOldDialogsCannotOverwriteOrDelete() {
        withDb { db ->
            runBlocking {
                val dao = db.savedSearchDao()
                val store = SavedSearchStore(db)
                val results = listOf(" Trip ", "trip").map { async { store.save(it, plain) } }.awaitAll()
                val first = results.filterIsInstance<Result.Saved>().single().row
                assertEquals(first, results.filterIsInstance<Result.Conflict>().single().existing)
                val changed = plain.copy(nameQuery = "IMG")
                val saved = (store.save("Trip", changed, first) as Result.Saved).row
                assertEquals(first.id, saved.id)
                assertEquals(changed, saved.decode())
                assertEquals(Result.Stale, store.save("Trip", plain, first))
                assertEquals(Result.Stale, store.rename(first, "obsolete"))
                assertEquals(0, dao.delete(first.id, first.updatedAt))
                assertTrue(store.save("copy", changed) is Result.Saved)
                assertTrue(store.rename(saved, "copy") is Result.Conflict)
                val renamed = (store.rename(saved, "renamed") as Result.Saved).row
                assertEquals(2, dao.labels().size)
                assertEquals(1, dao.delete(renamed.id, renamed.updatedAt))
                assertEquals("copy", dao.labels().single().name)
                assertEquals(0, db.publishedRevision.get().toInt())
                assertEquals(0, db.favoriteRevision.get().toInt())
            }
        }
    }

    @Test fun unsupportedDefinitionsRemainIntactUntilExplicitRemoval() {
        withDb { db ->
            runBlocking {
                val dao = db.savedSearchDao()
                val row = SavedSearch(1, "future", 99, "unknown", updatedAt = 1)
                dao.insert(row)
                val store = SavedSearchStore(db)
                assertEquals(Result.Conflict(row), store.save(row.name, plain))
                assertEquals(Result.Stale, store.save(row.name, plain, row))
                assertEquals(row, dao.get(1))
                assertEquals(1, dao.delete(1, 1))
            }
        }
    }

    @Test fun albumIsOneRuleAndStaleChangesCannotDetachOrReplaceIt() {
        withDb { db ->
            runBlocking {
                val dao = db.savedSearchDao()
                val store = SavedSearchStore(db)
                val original = (store.save("Trip", plain) as Result.Saved).row
                check(db.albumDao().library(2, 0).first().isEmpty())
                assertTrue(store.setAlbum(original, true))
                val listed = db.albumDao().library(2, 0).first().single()
                val pinned = checkNotNull(dao.get(listed.id))
                assertEquals(pinned.definitionJson, listed.definitionJson)
                assertEquals(original.copy(showAsAlbum = true, updatedAt = pinned.updatedAt), pinned)
                assertTrue(pinned.updatedAt > original.updatedAt)
                assertEquals(Result.Stale, store.save("Trip", plain, original))
                val renamed = (store.rename(pinned, "Mountain") as Result.Saved).row
                check(!store.setAlbum(pinned, false))
                val edited = (store.save("Mountain", plain.copy(nameQuery = "Lake"), renamed) as Result.Saved).row
                assertEquals(edited.definitionJson, db.albumDao().library(1, 0).first().single().definitionJson)
                assertEquals("Lake", edited.decode()?.nameQuery)
                assertTrue(store.setAlbum(edited, false))
                check(db.albumDao().library(2, 0).first().isEmpty())
                val hidden = checkNotNull(dao.get(original.id))
                assertEquals(edited.definitionJson, hidden.definitionJson)
                assertTrue(store.setAlbum(hidden, true))
                val visible = db.albumDao().library(1, 0).first().single()
                assertEquals(1, dao.delete(visible.id, visible.updatedAt))
                check(db.albumDao().library(2, 0).first().isEmpty() && dao.labels().isEmpty())
                assertEquals(0L, db.publishedRevision.get())
                assertEquals(0L, db.favoriteRevision.get())
            }
        }
    }

    @Test fun albumPagesAreStableOnTiesAndDoNotIncludeOtherSearches() {
        withDb { db ->
            runBlocking {
                val dao = db.savedSearchDao()
                val json = SavedSearchCodec.encode(plain)
                for (id in 1L..101L) {
                    dao.insert(SavedSearch(id, "album$id", 1, json, showAsAlbum = id != 2L,
                        rank = if (id == 1L) -1 else 0, updatedAt = 5))
                }
                val ids = (0..3).flatMap { page -> db.albumDao().library(32, page * 32).first().map { it.id } }
                assertEquals(listOf(1L) + (101L downTo 3L), ids)
                check(db.albumDao().library(1, 100).first().isEmpty())
                // Equal IDs across the two independent tables must not collapse into one row.
                db.albumDao().insert(VirtualAlbum(1, "album1", createdAt = 1, updatedAt = 5))
                val both = db.albumDao().library(2, 0).first()
                assertEquals(listOf(false, true), both.map { it.manual })
                assertEquals(listOf(1L, 1L), both.map { it.id })
                check(both.last().definitionJson == null && both.last().definitionVersion == null)
                assertEquals(listOf(both.last()), db.albumDao().library(32, 0, shortcuts = false).first())
                assertEquals(101, dao.labels().size)
            }
        }
    }

    @Test fun unpinUnsupportedRuleWithoutChangingItsRawData() {
        withDb { db ->
            runBlocking {
                val dao = db.savedSearchDao()
                val store = SavedSearchStore(db)
                val row = SavedSearch(1, "future", 99, "unknown", showAsAlbum = true, updatedAt = 1)
                dao.insert(row)
                assertTrue(store.setAlbum(row, false))
                val hidden = checkNotNull(dao.get(row.id))
                assertEquals(row.copy(showAsAlbum = false, updatedAt = hidden.updatedAt), hidden)
                check(!store.setAlbum(hidden, true))
                assertEquals(hidden, dao.get(row.id))
            }
        }
    }
}
