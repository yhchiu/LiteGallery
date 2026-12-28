package org.iurl.litegallery

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaIndexDaoSearchTest {

    private lateinit var database: MediaIndexDatabase
    private lateinit var dao: MediaIndexDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.mediaIndexDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun searchMediaFiltersByNameTypeDateAndSize() = runBlocking {
        dao.upsertMedia(
            listOf(
                entity(
                    id = 1L,
                    mediaType = MEDIA_INDEX_TYPE_IMAGE,
                    name = "IMG_001.jpg",
                    dateModifiedMs = 150L,
                    sizeBytes = 500L
                ),
                entity(
                    id = 2L,
                    mediaType = MEDIA_INDEX_TYPE_VIDEO,
                    name = "IMG_002.mp4",
                    dateModifiedMs = 150L,
                    sizeBytes = 500L
                ),
                entity(
                    id = 3L,
                    mediaType = MEDIA_INDEX_TYPE_IMAGE,
                    name = "IMG_OLD.jpg",
                    dateModifiedMs = 50L,
                    sizeBytes = 500L
                ),
                entity(
                    id = 4L,
                    mediaType = MEDIA_INDEX_TYPE_IMAGE,
                    name = "IMG_LARGE.jpg",
                    dateModifiedMs = 150L,
                    sizeBytes = 5_000L
                )
            )
        )

        val results = dao.searchMedia(
            nameLikePattern = MediaSearchSql.likePatternForNormalizedName("IMG*"),
            mediaType = MEDIA_INDEX_TYPE_IMAGE,
            dateStartMs = 100L,
            dateEndMs = 200L,
            sizeMinBytes = 1L,
            sizeMaxBytes = 1_000L,
            limit = 20
        )

        assertEquals(listOf("IMG_001.jpg"), results.map { it.name })
    }

    @Test
    fun searchMediaOrdersByNewestThenNameAndHonorsLimit() = runBlocking {
        dao.upsertMedia(
            listOf(
                entity(id = 1L, name = "b.jpg", dateModifiedMs = 200L),
                entity(id = 2L, name = "a.jpg", dateModifiedMs = 200L),
                entity(id = 3L, name = "new.jpg", dateModifiedMs = 300L)
            )
        )

        val results = dao.searchMedia(
            nameLikePattern = null,
            mediaType = null,
            dateStartMs = null,
            dateEndMs = null,
            sizeMinBytes = null,
            sizeMaxBytes = null,
            limit = 2
        )

        assertEquals(listOf("new.jpg", "a.jpg"), results.map { it.name })
    }

    @Test
    fun searchMediaWindowSupportsFilterOnlyQuery() = runBlocking {
        dao.upsertMedia(
            listOf(
                entity(id = 1L, mediaType = MEDIA_INDEX_TYPE_IMAGE, name = "photo.jpg"),
                entity(id = 2L, mediaType = MEDIA_INDEX_TYPE_VIDEO, name = "clip.mp4")
            )
        )

        val results = dao.searchMediaWindow(
            MediaIndexSearchSql.buildQuery(
                query = MediaSearchQuery(typeFilter = MediaTypeFilter.VIDEOS),
                sortOrder = "date_desc",
                limit = 20,
                offset = 0
            )
        )

        assertEquals(listOf("clip.mp4"), results.map { it.name })
    }

    @Test
    fun searchMediaWindowAppliesSortOrderAndOffset() = runBlocking {
        dao.upsertMedia(
            listOf(
                entity(id = 1L, name = "a.jpg", sizeBytes = 10L),
                entity(id = 2L, name = "b.jpg", sizeBytes = 30L),
                entity(id = 3L, name = "c.jpg", sizeBytes = 20L)
            )
        )

        val results = dao.searchMediaWindow(
            MediaIndexSearchSql.buildQuery(
                query = MediaSearchQuery(sizeRangeBytes = 1L..100L),
                sortOrder = "size_desc",
                limit = 2,
                offset = 1
            )
        )

        assertEquals(listOf("c.jpg", "a.jpg"), results.map { it.name })
    }

    @Test
    fun searchMediaWindowDoesNotCapResultsAtOneThousand() = runBlocking {
        val items = (1..1_205).map { index ->
            entity(
                id = index.toLong(),
                name = "IMG_$index.jpg",
                dateModifiedMs = index.toLong()
            )
        }
        dao.upsertMedia(items)

        val query = MediaSearchQuery(
            normalizedNameQuery = "IMG*",
            nameMatcher = NameMatcher.compile("IMG*")
        )
        val firstWindow = dao.searchMediaWindow(
            MediaIndexSearchSql.buildQuery(query, sortOrder = "date_asc", limit = 700, offset = 0)
        )
        val secondWindow = dao.searchMediaWindow(
            MediaIndexSearchSql.buildQuery(query, sortOrder = "date_asc", limit = 700, offset = 700)
        )

        assertEquals(700, firstWindow.size)
        assertEquals(505, secondWindow.size)
        assertEquals("IMG_1.jpg", firstWindow.first().name)
        assertEquals("IMG_1205.jpg", secondWindow.last().name)
    }

    @Test
    fun seekPagesPreserveAllTiesAndPublishFinalExactlyOnce() = runBlocking {
        val repo = MediaIndexRepository(ApplicationProvider.getApplicationContext(), database)
        val items = (1..(MediaIndexRepository.SEARCH_FIRST_PAGE + MediaScanner.CHUNK_SIZE)).map { i ->
            val name = if (i % 2 == 0) "台北_A.JPG" else "台北_a.jpg"
            entity(i.toLong(), name = name, dateModifiedMs = (i / 200).toLong())
                .copy(path = "/f$i/$name", folderPath = "/f$i")
        }
        dao.upsertMedia(items)
        val query = MediaSearchQuery("台北_", NameMatcher.compile("台北_"))
        val expected = items.sortedWith(compareByDescending<MediaIndexEntity> { it.dateModifiedMs }
            .thenBy { it.path }).map { it.toMediaItemSkeleton() }
        val actual = mutableListOf<MediaItemSkeleton>()
        var first = 0
        var finished = false
        val valid = repo.streamSearchPages(query, "date_desc", { event ->
            check(!finished)
            when (event) {
                is LoadEvent.FirstScreen -> {
                    first++
                    assertEquals(MediaIndexRepository.SEARCH_FIRST_PAGE, event.items.size)
                    actual.addAll(event.items)
                }
                is LoadEvent.Progress -> {
                    actual.addAll(event.deltaItems)
                    assertEquals(actual.size, event.totalLoaded)
                    finished = event.isFinal
                }
                is LoadEvent.Failed -> throw event.error
            }
        }) { true }
        check(valid && finished && first == 1)
        assertEquals(expected, actual)
    }

    @Test
    fun invalidatedAndEmptySearchStreamsDoNotPublishStaleResults() = runBlocking {
        val repo = MediaIndexRepository(ApplicationProvider.getApplicationContext(), database)
        val query = MediaSearchQuery(typeFilter = MediaTypeFilter.IMAGES)
        val events = mutableListOf<LoadEvent>()
        check(repo.streamSearchPages(query, "date_desc", { events.add(it) }) { true })
        assertEquals(listOf(LoadEvent.FirstScreen(emptyList()), LoadEvent.Progress(emptyList(), 0, true)), events)
        dao.upsertMedia((1..200).map { entity(it.toLong(), name = "$it.jpg") })
        events.clear()
        check(!repo.streamSearchPages(query, "date_desc", { events.add(it) }) { last -> !last })
        check(events.single() is LoadEvent.FirstScreen)
    }

    @Test
    fun cursorAdvancesEvenWhenMatcherRejectsFirstPage() = runBlocking {
        val repo = MediaIndexRepository(ApplicationProvider.getApplicationContext(), database)
        dao.upsertMedia((1..130).map {
            entity(it.toLong(), name = if (it == 130) "keep.jpg" else "x$it.jpg", dateModifiedMs = 200L - it)
        })
        val events = mutableListOf<LoadEvent>()
        val query = MediaSearchQuery("*.jpg", NameMatcher.compile("keep"))
        check(repo.streamSearchPages(query, "date_desc", { events.add(it) }) { true })
        assertEquals(130L, (events.first() as LoadEvent.FirstScreen).items.single().id)
        assertEquals(LoadEvent.Progress(emptyList(), 1, true), events.last())
    }

    @Test
    fun metadataAndExactFolderFiltersMatchProjectedResults() = runBlocking {
        val clip = entity(1, MEDIA_INDEX_TYPE_VIDEO, "台北_100%.MP4")
            .copy(durationMs = 60_000L, width = 4000, height = 3000)
        dao.upsertMedia(listOf(clip,
            clip.copy(mediaStoreId = 2, path = "/child/file.mp4", folderPath = clip.folderPath + "/child"),
            clip.copy(mediaStoreId = 3, path = "/unknown", durationMs = 0, width = 0, height = 0),
            clip.copy(mediaStoreId = 4, path = "/long", durationMs = 300_000L, width = 3000, height = 4000),
            clip.copy(mediaStoreId = 5, path = "/short", durationMs = 59_999L, width = 3000, height = 3000)
        ))
        val filters = SearchDetails(clip.folderPath, "mp4", VideoLength.MEDIUM, 12, MediaOrientation.LANDSCAPE)
        val pattern = "台北_100%"
        suspend fun ids(details: SearchDetails): List<Long> {
            val query = MediaSearchQuery(pattern, NameMatcher.compile(pattern), details = details)
            return dao.searchMediaWindow(MediaIndexSearchSql.buildQuery(query, "date_desc", 20)).map { it.id }
        }
        assertEquals(listOf(1L), ids(filters))
        assertEquals(listOf(1L), dao.matchingMediaIds(
            MediaIndexSearchSql.metadataIds(clip.folderPath, filters)).toList())
        assertEquals(emptyList<Long>(), ids(filters.copy(extension = "jpg")))
        assertEquals(listOf(4L), ids(filters.copy(length = VideoLength.LONG, orientation = MediaOrientation.PORTRAIT)))
        assertEquals(listOf(5L), ids(filters.copy(length = VideoLength.SHORT,
            minimumMegapixels = 0, orientation = MediaOrientation.SQUARE)))
        assertEquals(listOf(5L), ids(filters.copy(length = VideoLength.ANY,
            minimumMegapixels = 0, orientation = MediaOrientation.SQUARE)))
        val state = SearchFilterState(dateRange = TimeRange(0, 10), sizeRangeBytes = 0L..100L).withDetails(filters)
        assertEquals(state, SearchFilterState.restore(state.save()))
    }

    @Test
    fun everySortReturnsTheSameRowsAcrossPageBoundaries() = runBlocking {
        val source = listOf(
            entity(1, name = "A.jpg", dateModifiedMs = 2, sizeBytes = 0),
            entity(2, name = "a.JPG", dateModifiedMs = 2, sizeBytes = 10),
            entity(3, name = "B.jpg", dateModifiedMs = 3, sizeBytes = 5),
            entity(4, name = "A.jpg", dateModifiedMs = 1, sizeBytes = 10),
            entity(5, name = "台北_100%\\x.jpg", dateModifiedMs = 2, sizeBytes = 0)
        ).map { it.copy(path = "/f" + it.mediaStoreId + "/" + it.name) }
        dao.upsertMedia(source)
        val query = MediaSearchQuery(typeFilter = MediaTypeFilter.IMAGES)
        val orders = mapOf(
            "date_desc" to listOf(3, 1, 2, 5, 4),
            "date_asc" to listOf(4, 1, 2, 5, 3),
            "name_asc" to listOf(1, 2, 4, 3, 5),
            "name_desc" to listOf(5, 3, 1, 2, 4),
            "size_asc" to listOf(3, 2, 4, 1, 5),
            "size_desc" to listOf(2, 4, 3, 1, 5)
        )
        for ((sort, ids) in orders) {
            val rows = mutableListOf<MediaItemSkeleton>()
            repeat(3) {
                val seek = sort == "date_desc"
                val sql = MediaIndexSearchSql.buildQuery(query, sort, 2,
                    offset = if (seek) 0 else rows.size, after = if (seek) rows.lastOrNull() else null)
                rows += dao.searchMediaWindow(sql)
            }
            assertEquals(sort, ids.map { source[it - 1].toMediaItemSkeleton() }, rows)
        }
        val pattern = "台北_100%\\"
        val sql = MediaIndexSearchSql.buildQuery(MediaSearchQuery(pattern, NameMatcher.compile(pattern)),
            "date_desc", 10)
        assertEquals(5L, dao.searchMediaWindow(sql).single().id)
    }

    @Test
    fun localEditDuringSearchInvalidatesAllLaterPages() = runBlocking {
        val repo = MediaIndexRepository(ApplicationProvider.getApplicationContext(), database)
        val items = (1..200).map { entity(it.toLong(), name = "$it.jpg") }
        dao.upsertMedia(items)
        val revision = repo.publishedRevision
        val events = mutableListOf<LoadEvent>()
        val query = MediaSearchQuery(typeFilter = MediaTypeFilter.IMAGES)
        val valid = repo.streamSearchPages(query, "date_desc", { event ->
            events += event
            if (event is LoadEvent.FirstScreen) repo.removePath(items.first().path)
        }) { revision == repo.publishedRevision }
        check(!valid && events.single() is LoadEvent.FirstScreen)
        assertEquals(199, dao.getMediaCount())
    }

    private fun entity(
        id: Long,
        mediaType: String = MEDIA_INDEX_TYPE_IMAGE,
        name: String = "image.jpg",
        dateModifiedMs: Long = 100L,
        sizeBytes: Long = 100L
    ): MediaIndexEntity {
        val extension = if (mediaType == MEDIA_INDEX_TYPE_VIDEO) "mp4" else "jpg"
        return MediaIndexEntity(
            mediaType = mediaType,
            mediaStoreId = id,
            path = "/storage/emulated/0/DCIM/$name",
            folderPath = "/storage/emulated/0/DCIM",
            name = name,
            dateModifiedMs = dateModifiedMs,
            sizeBytes = sizeBytes,
            mimeType = if (mediaType == MEDIA_INDEX_TYPE_VIDEO) "video/$extension" else "image/$extension",
            durationMs = 0L,
            width = 0,
            height = 0,
            generationAdded = 0L,
            generationModified = 0L,
            lastSeenScanId = 1L,
            updatedAtMs = 1L
        )
    }
}
