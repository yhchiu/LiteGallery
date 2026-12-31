package org.iurl.litegallery

import java.time.YearMonth
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class MediaCategoriesTest {
    private fun item(size: Long, date: Long = 1) = MediaItemSkeleton(1, "/f/相片_%", "相片_%", date, size, false)

    @Test fun lowerBoundIsInclusiveWithoutOverflowOrUnknownSizes() {
        for (mb in listOf(1L, 100L, 1024L)) {
            val limit = mb * 1024 * 1024
            val range = checkNotNull(MediaCategories.minimum(mb))
            assertEquals(limit..Long.MAX_VALUE, range)
            val query = MediaSearchQuery(sizeRangeBytes = range)
            for (bytes in listOf(-1L, 0L, limit - 1, limit, limit + 1, Long.MAX_VALUE)) {
                assertEquals(bytes >= limit, query.matches(item(bytes)))
            }
        }
        for (value in listOf(-1L, 0L, Long.MAX_VALUE)) assertNull(MediaCategories.minimum(value))
    }

    @Test fun wholeMonthIsGroupedByLocalDayIncludingDstAndLeapDay() {
        val zone = ZoneId.of("America/Los_Angeles")
        for ((yearMonth, hours) in listOf("2024-03" to 743, "2024-11" to 721, "2024-02" to 696, "2024-12" to 744)) {
            val month = YearMonth.parse(yearMonth)
            val range = MediaCategories.range(month, zone)
            assertEquals(hours * 3600000L, range.endMsExclusive - range.startMsInclusive)
            val filters = SearchFilterState(dateRange = range, dateZoneId = zone.id)
            assertEquals(zone, MediaCategories.monthZone(filters))
            assertNull(MediaCategories.monthZone(filters.copy(dateRange = range.copy(endMsExclusive = range.endMsExclusive - 1))))
            val query = MediaSearchQuery(dateRange = range)
            assertFalse(query.matches(item(1, range.startMsInclusive - 1)))
            assertTrue(query.matches(item(1, range.startMsInclusive)))
            assertTrue(query.matches(item(1, range.endMsExclusive - 1)))
            assertFalse(query.matches(item(1, range.endMsExclusive)))
            val items = (month.lengthOfMonth() downTo 1).map { day ->
                item(1, month.atDay(day).atStartOfDay(zone).toInstant().toEpochMilli())
            }
            val result = FolderDisplayBuilder.build(items, "date_desc", FolderGroupBy.DATE,
                FolderDisplayLabels("?", "?", "photo", "video", "other", zone) { it.toString() })
            assertEquals(items, result.sortedMediaItems)
            assertEquals(items.size, result.fastScrollSections.size)
            assertEquals(yearMonth.replace('-', '/') + "/01", result.fastScrollSections.last().title)
        }
    }

    @Test fun missingDateNeverMatchesAJanuary1970Range() {
        val range = MediaCategories.range(YearMonth.of(1970, 1), ZoneId.of("Asia/Taipei"))
        assertFalse(MediaSearchQuery(dateRange = range).matches(item(10, 0)))
    }
}
