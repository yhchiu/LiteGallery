package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeSearchQueryFactoryTest {

    @Test
    fun homeValidationAgreesWithCompiledQueries() {
        val cases = listOf(
            SearchFilterState(),
            SearchFilterState(typeFilter = MediaTypeFilter.VIDEOS),
            SearchFilterState(dateRange = TimeRange(1, 2)),
            SearchFilterState(sizeRangeBytes = 0L..0L),
            SearchFilterState(details = SearchDetails(extension = "jpg")),
            SearchFilterState(details = SearchDetails(folderPath = "/Pictures")),
            SearchFilterState(details = SearchDetails(orientation = MediaOrientation.LANDSCAPE))
        )
        for (name in listOf("", "  ", " ** ", " * * ", "IMG", "  台北***.jpg ")) {
            for (state in cases) {
                val query = HomeSearchQueryFactory.buildGlobalMediaQuery(
                    NameMatcher.normalizePattern(name), state.typeFilter, state.dateRange,
                    state.sizeRangeBytes, state.details
                )
                assertEquals("$name / $state", query != null, HomeSearchQueryFactory.canSubmit(name, state))
            }
        }
    }

    @Test
    fun globalMediaQueryReturnsNullOnlyWhenAllMediaFiltersAreEmpty() {
        assertNull(
            HomeSearchQueryFactory.buildGlobalMediaQuery(
                normalizedName = "",
                typeFilter = MediaTypeFilter.ALL,
                dateRange = null,
                sizeRangeBytes = null
            )
        )

        val typeOnlyQuery = HomeSearchQueryFactory.buildGlobalMediaQuery(
            normalizedName = "",
            typeFilter = MediaTypeFilter.VIDEOS,
            dateRange = null,
            sizeRangeBytes = null
        )

        assertEquals(MediaTypeFilter.VIDEOS, typeOnlyQuery?.typeFilter)
    }

    @Test
    fun globalMediaQueryCarriesNameDateAndSizeFilters() {
        val dateRange = TimeRange(100L, 200L)
        val query = HomeSearchQueryFactory.buildGlobalMediaQuery(
            normalizedName = "IMG*",
            typeFilter = MediaTypeFilter.IMAGES,
            dateRange = dateRange,
            sizeRangeBytes = 1L..10L
        )

        assertEquals("IMG*", query?.normalizedNameQuery)
        assertEquals(MediaTypeFilter.IMAGES, query?.typeFilter)
        assertEquals(dateRange, query?.dateRange)
        assertEquals(1L..10L, query?.sizeRangeBytes)
    }
}
