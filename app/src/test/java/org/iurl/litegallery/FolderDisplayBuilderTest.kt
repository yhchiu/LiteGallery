package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderDisplayBuilderTest {

    @Test
    fun orderedDatesKeepRandomAccessAndOnlyWrapRowsOnDemand() {
        var reads = 0
        val row = item("a.jpg")
        val source = object : AbstractList<MediaItemSkeleton>(), RandomAccess {
            override val size = 100_000
            override fun get(index: Int): MediaItemSkeleton {
                reads++
                return row
            }
        }
        val result = FolderDisplayBuilder.build(source, "date_desc", FolderGroupBy.DATE, labels)
        val display = result.displayItems
        assertTrue(display is RandomAccess)
        assertEquals(100_001, display.size)
        reads = 0
        assertEquals(100_000, (display[0] as FolderDisplayItem.Header).count)
        assertEquals(0, reads)
        val last = display.last() as FolderDisplayItem.Media
        assertTrue(row === last.skeleton)
        assertEquals(99_999, last.mediaIndex)
        assertTrue(last === display.last())
        assertEquals(1, reads)
    }

    @Test
    fun orderedDateRowsMatchEagerGroupingAcrossBoundariesAndDirections() {
        val jan = millis(2026, 1, 1)
        val rows = listOf(-1L, 0L, jan - 1, jan, jan, jan + 1, millis(2026, 4, 1))
            .mapIndexed { index, date -> item("$index.jpg", dateModified = date) }
        for (direction in listOf("asc", "desc")) {
            // The names are in chronological order. A name sort uses general grouping.
            val reference = FolderDisplayBuilder.build(rows, "name_$direction", FolderGroupBy.DATE, labels)
            val result = FolderDisplayBuilder.build(rows, "date_$direction", FolderGroupBy.DATE, labels)
            assertEquals(reference.fastScrollSections, result.fastScrollSections)
            assertEquals(reference.headers(), result.headers())
            val flat = result.displayItems.filterIsInstance<FolderDisplayItem.Media>()
            assertEquals(result.sortedMediaItems, flat.map { it.skeleton })
            assertEquals(rows.indices.toList(), flat.map { it.mediaIndex })
            result.fastScrollSections.forEach { section ->
                val header = result.displayItems[section.adapterPosition] as FolderDisplayItem.Header
                assertEquals(section.title, header.title)
                assertEquals(section.title, FastScrollSectionIndex.titleForPosition(
                    result.fastScrollSections, section.adapterPosition + header.count))
            }
        }
    }

    @Test
    fun interleavedMonthsStillGroupByFirstOccurrenceAndPreserveViewerIndices() {
        val jan = millis(2026, 1, 1)
        val rows = listOf(item("A", jan), item("B", jan - 1), item("C", jan + 1))
        val result = FolderDisplayBuilder.build(rows, "name_asc", FolderGroupBy.DATE, labels)
        assertEquals(listOf(2, 1), result.headers().map { it.count })
        assertEquals(listOf(0, 2, 1),
            result.displayItems.filterIsInstance<FolderDisplayItem.Media>().map { it.mediaIndex })
    }

    @Test
    fun cachedMonthsRespectMidnightLeapDaysAndYearChanges() {
        val february = millis(2024, 2, 1)
        val march = millis(2024, 3, 1)
        val january = millis(2025, 1, 1)
        val items = listOf(
            february - 1, february, february + 1, march - 1, march, march + 1,
            january - 1, january, january + 1, january + 2
        ).mapIndexed { index, time -> item("$index.jpg", dateModified = time) }
        val result = FolderDisplayBuilder.build(items, "date_asc", FolderGroupBy.DATE, labels)
        assertEquals(listOf(1, 3, 2, 1, 3), result.headers().map { it.count })
        val reversed = FolderDisplayBuilder.build(items.reversed(), "date_desc", FolderGroupBy.DATE, labels)
        assertEquals(result.headers().reversed(), reversed.headers())
    }

    @Test
    fun noneReturnsSortedMediaWithoutDisplayItems() {
        val result = FolderDisplayBuilder.build(
            items = listOf(item("old.jpg", dateModified = 1L), item("new.jpg", dateModified = 3L)),
            sortOrder = "date_desc",
            groupBy = FolderGroupBy.NONE,
            labels = labels
        )

        assertFalse(result.isGrouped)
        assertEquals(listOf("new.jpg", "old.jpg"), result.sortedMediaItems.map { it.name })
        assertTrue(result.displayItems.isEmpty())
        assertTrue(result.fastScrollSections.isNotEmpty())
    }

    @Test
    fun sortMediaItemsMatchesUnfilteredBuildOrderAcrossSortAndGroupModes() {
        val items = listOf(
            item("c.jpg", dateModified = 200L, size = 300L),
            item("a.mp4", dateModified = 300L, size = 100L, mimeType = "video/mp4"),
            item("b.jpg", dateModified = 100L, size = 200L),
            item("d.jpg", dateModified = 250L, size = 0L)
        )
        val sortOrders = listOf("date_desc", "date_asc", "name_asc", "name_desc", "size_desc", "size_asc")

        for (sortOrder in sortOrders) {
            val sortOnly = FolderDisplayBuilder.sortMediaItems(items, sortOrder)
            for (groupBy in FolderGroupBy.values()) {
                val built = FolderDisplayBuilder.build(
                    items = items,
                    sortOrder = sortOrder,
                    groupBy = groupBy,
                    labels = labels,
                    searchQuery = null
                )
                assertEquals("Mismatch for $sortOrder / $groupBy", built.sortedMediaItems, sortOnly)
            }
        }
    }

    @Test
    fun resultIncludesFolderStats() {
        val result = FolderDisplayBuilder.build(
            items = listOf(
                item("photo.jpg", size = 100L, mimeType = "image/jpeg"),
                item("clip.mp4", size = 250L, mimeType = "video/mp4"),
                item("unknown.jpg", size = -1L, mimeType = "image/jpeg")
            ),
            sortOrder = "date_desc",
            groupBy = FolderGroupBy.NONE,
            labels = labels
        )

        assertEquals(3, result.stats.itemCount)
        assertEquals(350L, result.stats.totalSizeBytes)
        assertEquals(1, result.stats.videoCount)
    }

    @Test
    fun searchQueryFiltersBeforeSortGroupAndStats() {
        val result = FolderDisplayBuilder.build(
            items = listOf(
                item("IMG_002.jpg", dateModified = 2L, size = 200L, mimeType = "image/jpeg"),
                item("clip.mp4", dateModified = 3L, size = 300L, mimeType = "video/mp4"),
                item("IMG_001.jpg", dateModified = 1L, size = 100L, mimeType = "image/jpeg")
            ),
            sortOrder = "name_asc",
            groupBy = FolderGroupBy.TYPE,
            labels = labels,
            searchQuery = MediaSearchQuery(
                normalizedNameQuery = "IMG*",
                nameMatcher = NameMatcher.compile("IMG*"),
                typeFilter = MediaTypeFilter.IMAGES
            )
        )

        assertEquals(listOf("IMG_001.jpg", "IMG_002.jpg"), result.sortedMediaItems.map { it.name })
        assertEquals(listOf("Image"), result.headers().map { it.title })
        assertEquals(2, result.stats.itemCount)
        assertEquals(300L, result.stats.totalSizeBytes)
        assertEquals(0, result.stats.videoCount)
    }

    @Test
    fun metadataIdsIntersectWithExtensionBeforeGroupingAndStatistics() {
        val items = listOf(
            item("a.JPG", size = 8).copy(id = 3),
            item("b.jpg", size = 5).copy(id = 2),
            item("c.png", size = 7).copy(id = 1)
        )
        val query = MediaSearchQuery(details = SearchDetails(
            extension = "jpg", orientation = MediaOrientation.LANDSCAPE
        ))
        val result = FolderDisplayBuilder.build(items, "size_desc", FolderGroupBy.TYPE,
            labels, searchQuery = query, matchingIds = longArrayOf(1, 2))
        assertEquals(listOf(items[1]), result.sortedMediaItems)
        assertEquals(FolderDisplayStats(1, 5L, 0), result.stats)
        assertEquals(listOf("Image"), result.headers().map { it.title })
    }

    @Test
    fun searchQueryWithNoMatchesReturnsEmptyResult() {
        val result = FolderDisplayBuilder.build(
            items = listOf(item("photo.jpg"), item("clip.mp4", mimeType = "video/mp4")),
            sortOrder = "date_desc",
            groupBy = FolderGroupBy.DATE,
            labels = labels,
            searchQuery = MediaSearchQuery(
                normalizedNameQuery = "missing",
                nameMatcher = NameMatcher.compile("missing")
            )
        )

        assertTrue(result.sortedMediaItems.isEmpty())
        assertTrue(result.displayItems.isEmpty())
        assertTrue(result.fastScrollSections.isEmpty())
        assertEquals(0, result.stats.itemCount)
    }

    @Test
    fun dateGroupingHandlesUnknownAndFollowsDateSortDirection() {
        val items = listOf(
            item("unknown.jpg", dateModified = 0L),
            item("feb.jpg", dateModified = millis(2024, 2, 10)),
            item("jan.jpg", dateModified = millis(2024, 1, 10))
        )

        val desc = FolderDisplayBuilder.build(items, "date_desc", FolderGroupBy.DATE, labels)
        assertEquals(
            listOf("2024/02", "2024/01", "Unknown Date"),
            desc.headers().map { it.title }
        )

        val asc = FolderDisplayBuilder.build(items, "date_asc", FolderGroupBy.DATE, labels)
        assertEquals(
            listOf("Unknown Date", "2024/01", "2024/02"),
            asc.headers().map { it.title }
        )
    }

    @Test
    fun nameGroupingUsesFirstCharacterOnly() {
        val result = FolderDisplayBuilder.build(
            items = listOf(
                item("alpha.jpg"),
                item("中文.jpg"),
                item("")
            ),
            sortOrder = "name_asc",
            groupBy = FolderGroupBy.NAME,
            labels = labels
        )

        assertEquals(listOf("#", "A", "中"), result.headers().map { it.title })
    }

    @Test
    fun sizeGroupingHandlesUnknownSingleSizeAndBoundedBuckets() {
        val single = FolderDisplayBuilder.build(
            items = listOf(
                item("unknown.jpg", size = 0L),
                item("a.jpg", size = 100L),
                item("b.jpg", size = 100L)
            ),
            sortOrder = "size_asc",
            groupBy = FolderGroupBy.SIZE,
            labels = labels
        )

        assertEquals(listOf("100 B", "Unknown Size"), single.headers().map { it.title })

        val spread = FolderDisplayBuilder.build(
            items = listOf(
                item("a.jpg", size = 1L),
                item("b.jpg", size = 2L),
                item("c.jpg", size = 10L),
                item("d.jpg", size = 200L),
                item("e.jpg", size = 10_000L),
                item("f.jpg", size = 1_000_000L),
                item("unknown.jpg", size = 0L)
            ),
            sortOrder = "size_asc",
            groupBy = FolderGroupBy.SIZE,
            labels = labels
        )

        val positiveHeaders = spread.headers().filterNot { it.title == "Unknown Size" }
        assertTrue(positiveHeaders.size <= 5)
        assertTrue(spread.headers().any { it.title == "Unknown Size" })
    }

    @Test
    fun typeGroupingUsesMajorMimeTypeOnly() {
        val result = FolderDisplayBuilder.build(
            items = listOf(
                item("clip.mp4", mimeType = "video/mp4"),
                item("photo.jpg", mimeType = "image/jpeg")
            ),
            sortOrder = "name_asc",
            groupBy = FolderGroupBy.TYPE,
            labels = labels
        )

        assertEquals(listOf("Video", "Image"), result.headers().map { it.title })
    }

    @Test
    fun groupedMediaItemsKeepIndexInSortedMediaList() {
        val result = FolderDisplayBuilder.build(
            items = listOf(
                item("b.jpg", dateModified = 2L),
                item("a.jpg", dateModified = 1L),
                item("c.jpg", dateModified = 3L)
            ),
            sortOrder = "name_asc",
            groupBy = FolderGroupBy.NAME,
            labels = labels
        )

        val mediaItems = result.displayItems.filterIsInstance<FolderDisplayItem.Media>()
        assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), result.sortedMediaItems.map { it.name })
        assertEquals(listOf(0, 1, 2), mediaItems.map { it.mediaIndex })
    }

    @Test
    fun groupedResultCreatesFastScrollSectionsFromHeaders() {
        val result = FolderDisplayBuilder.build(
            items = listOf(
                item("b.jpg"),
                item("a.jpg"),
                item("c.jpg")
            ),
            sortOrder = "name_asc",
            groupBy = FolderGroupBy.NAME,
            labels = labels
        )

        assertEquals(
            listOf(
                FastScrollSection(adapterPosition = 0, title = "A"),
                FastScrollSection(adapterPosition = 2, title = "B"),
                FastScrollSection(adapterPosition = 4, title = "C")
            ),
            result.fastScrollSections
        )
        assertEquals(result.headers().map { it.title }, result.fastScrollSections.map { it.title })
    }

    @Test
    fun buildsDisplayForMoreThanFiftyThousandSkeletons() {
        val items = (1..50_001).map { index ->
            item(
                name = "IMG_$index.jpg",
                dateModified = index.toLong(),
                size = index.toLong(),
                mimeType = if (index % 10 == 0) "video/mp4" else "image/jpeg"
            )
        }

        val result = FolderDisplayBuilder.build(
            items = items,
            sortOrder = "date_desc",
            groupBy = FolderGroupBy.TYPE,
            labels = labels
        )

        assertEquals(50_001, result.stats.itemCount)
        assertEquals(5_000, result.stats.videoCount)
        assertEquals("IMG_50001.jpg", result.sortedMediaItems.first().name)
        assertTrue(result.displayItems.size > result.sortedMediaItems.size)
        assertTrue(result.fastScrollSections.isNotEmpty())
    }

    @Test
    fun buildAbortsWhenEnsureActiveThrows() {
        val items = (1..2_000).map { item("IMG_$it.jpg", dateModified = it.toLong()) }
        val cancellation = kotlinx.coroutines.CancellationException("stale build")

        val thrown = try {
            FolderDisplayBuilder.build(
                items = items,
                sortOrder = "date_desc",
                groupBy = FolderGroupBy.DATE,
                labels = labels,
                ensureActive = { throw cancellation }
            )
            null
        } catch (e: kotlinx.coroutines.CancellationException) {
            e
        }

        assertEquals(cancellation, thrown)
    }

    @Test
    fun buildCompletesWithDefaultNoOpEnsureActive() {
        val items = (1..1_000).map { item("IMG_$it.jpg", dateModified = it.toLong()) }

        val result = FolderDisplayBuilder.build(
            items = items,
            sortOrder = "date_desc",
            groupBy = FolderGroupBy.NONE,
            labels = labels
        )

        assertEquals(1_000, result.stats.itemCount)
    }

    @Test
    fun invalidGroupPreferenceFallsBackToNone() {
        assertEquals(FolderGroupBy.NONE, FolderGroupBy.fromPreference("bad"))
        assertEquals(FolderGroupBy.NONE, FolderGroupBy.fromPreference(null))
        assertEquals(FolderGroupBy.TYPE, FolderGroupBy.fromPreference("type"))
    }

    private fun FolderDisplayResult.headers(): List<FolderDisplayItem.Header> =
        displayItems.filterIsInstance<FolderDisplayItem.Header>()

    private fun millis(year: Int, month: Int, day: Int): Long {
        val calendar = java.util.Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day)
        }
        return calendar.timeInMillis
    }

    private fun item(
        name: String,
        dateModified: Long = 1L,
        size: Long = 1L,
        mimeType: String = "image/jpeg"
    ): MediaItemSkeleton = MediaItemSkeleton(
        id = name.hashCode().toLong(),
        name = name,
        path = "/media/$name",
        dateModified = dateModified,
        size = size,
        isVideo = mimeType.startsWith("video/")
    )

    private val labels = FolderDisplayLabels(
        unknownDate = "Unknown Date",
        unknownSize = "Unknown Size",
        imageType = "Image",
        videoType = "Video",
        otherType = "Other",
        formatSize = { "$it B" }
    )
}
