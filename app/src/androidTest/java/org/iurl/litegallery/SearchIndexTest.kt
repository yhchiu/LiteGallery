package org.iurl.litegallery

import android.os.SystemClock
import android.util.Log
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in tests for a synthetic Room library and a dedicated emulator with revoked grants. */
class SearchIndexTest {
    private fun row(i: Int): MediaIndexEntity {
        val video = i % 5 == 0
        val stem = when {
            video -> "clip"
            i % 1000 == 1 -> "台北_%\\"
            i % 2 == 0 -> "IMG"
            else -> "img"
        }
        val folder = "/volume" + (i % 3) + "/Camera"
        val name = stem + "_" + (i / 2) + if (video) ".mp4" else ".jpg"
        return MediaIndexEntity(
            mediaType = if (video) MEDIA_INDEX_TYPE_VIDEO else MEDIA_INDEX_TYPE_IMAGE,
            mediaStoreId = i.toLong() + 1, path = "$folder/$name", folderPath = folder, name = name,
            dateModifiedMs = (i / 20).toLong(), sizeBytes = (i % 100).toLong(),
            mimeType = if (video) "video/mp4" else "image/jpeg", durationMs = if (video) 60_000 else 0,
            width = 4000, height = 3000, generationAdded = 0, generationModified = 0,
            lastSeenScanId = 1, updatedAtMs = 1
        )
    }

    private fun named(name: String) = MediaSearchQuery(name, NameMatcher.compile(name))

    /** Run after a fully granted search, then revoke both media grants on the fixture device. */
    @Test
    fun revokedAccessCannotReadThePreviousIndex() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("searchRevoked") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(LocalMediaAccess.scope(context) == LocalMediaAccess.NONE)
        val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"
        val repo = MediaIndexRepository(context)
        runBlocking {
            val dao = MediaIndexDatabase.getInstance(context).mediaIndexDao()
            check(dao.getMediaCount() > 0) { "Requires a previously populated media index" }
            check(repo.getCachedFolders().isEmpty() && !repo.canFilterMetadata(folder))
            var finished = false
            repo.searchMediaStreamed(named("IMG_"), "date_desc").collect { event ->
                when (event) {
                    is LoadEvent.FirstScreen -> check(event.items.isEmpty())
                    is LoadEvent.Progress -> {
                        check(event.totalLoaded == 0)
                        finished = event.isFinal
                    }
                    is LoadEvent.Failed -> throw event.error
                }
            }
            check(finished && dao.getMediaCount() == 0)
        }
    }

    @Test
    fun mixedLibrary() {
        val count = InstrumentationRegistry.getArguments().getString("searchIndexRows")?.toIntOrNull() ?: 0
        assumeTrue(count in 1000..100000 && count % 1000 == 0)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
        try {
            runBlocking {
                val dao = db.mediaIndexDao()
                val repo = MediaIndexRepository(context, db)
                for (start in 0 until count step 1000) dao.upsertMedia((start until start + 1000).map(::row))
                check(dao.getMediaCount() == count)
                val photos = count * 799 / 1000
                val cases = listOf(
                    named("IMG") to photos,
                    named("IMG*") to photos,
                    named("*.jpg") to count * 4 / 5,
                    named("台北") to count / 1000,
                    named("absent") to 0,
                    MediaSearchQuery(typeFilter = MediaTypeFilter.VIDEOS) to count / 5,
                    MediaSearchQuery(dateRange = TimeRange(0, 5), sizeRangeBytes = 1L..9L) to 9
                )
                repeat(5) { round ->
                    for ((case, pair) in cases.withIndex()) {
                        val (query, expected) = pair
                        val startedAt = SystemClock.elapsedRealtime()
                        var first = -1L
                        var seen = 0
                        var finished = false
                        check(repo.streamSearchPages(query, "date_desc", { event ->
                            when (event) {
                                is LoadEvent.FirstScreen -> {
                                    first = SystemClock.elapsedRealtime() - startedAt
                                    seen += event.items.size
                                }
                                is LoadEvent.Progress -> {
                                    seen += event.deltaItems.size
                                    finished = event.isFinal
                                }
                                is LoadEvent.Failed -> throw event.error
                            }
                        }) { true })
                        val elapsed = SystemClock.elapsedRealtime() - startedAt
                        check(first >= 0 && finished && seen == expected)
                        Log.i("SearchTest", "mixed=$case round=$round rows=$seen firstMs=$first totalMs=$elapsed")
                    }
                }
                // Check the complete sequence separately from timings. Every timestamp has
                // 20 rows. Use an independent in-memory ordering for each bounded tie group.
                for ((query, _) in cases) {
                    val expected = (count - 20 downTo 0 step 20).asSequence().flatMap { from ->
                        (from until from + 20).map { row(it).toMediaItemSkeleton() }
                            .filter { query.matches(it) }
                            .sortedWith(compareBy<MediaItemSkeleton> { it.name.lowercase() }.thenBy { it.path })
                    }.iterator()
                    check(repo.streamSearchPages(query, "date_desc", { event ->
                        val page = when (event) {
                            is LoadEvent.FirstScreen -> event.items
                            is LoadEvent.Progress -> event.deltaItems
                            is LoadEvent.Failed -> throw event.error
                        }
                        for (item in page) check(expected.next() == item)
                    }) { true })
                    check(!expected.hasNext())
                }
                val query = named("IMG")
                for (sort in listOf("date_desc", "date_asc", "name_asc", "name_desc", "size_asc", "size_desc")) {
                    for (limit in listOf(128, 500)) {
                        val first = MediaIndexSearchSql.buildQuery(query, sort, limit)
                        val t = SystemClock.elapsedRealtime()
                        val page = dao.searchMediaWindow(first)
                        val ms = SystemClock.elapsedRealtime() - t
                        check(page.size == limit)
                        val next = if (sort == "date_desc") MediaIndexSearchSql.buildQuery(query, sort,
                            limit, after = page.last()) else MediaIndexSearchSql.buildQuery(query, sort, limit, limit)
                        val explain = object : SupportSQLiteQuery by next {
                            override val sql: String get() = "EXPLAIN QUERY PLAN " + next.sql
                        }
                        db.openHelper.readableDatabase.query(explain).use { cursor ->
                            while (cursor.moveToNext()) {
                                Log.i("SearchTest", "sort=$sort limit=$limit ms=$ms plan=" + cursor.getString(3))
                            }
                        }
                    }
                }
            }
        } finally {
            db.close()
        }
    }
}
