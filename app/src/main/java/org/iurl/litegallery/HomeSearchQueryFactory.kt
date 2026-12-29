package org.iurl.litegallery

object HomeSearchQueryFactory {
    // Home only needs to reject an empty submission. Compile the matcher once in the results screen.
    internal fun canSubmit(name: String, filters: SearchFilterState): Boolean =
        filters.hasFilters || NameMatcher.normalizePattern(name).isNotEmpty()

    fun buildGlobalMediaQuery(
        normalizedName: String,
        typeFilter: MediaTypeFilter,
        dateRange: TimeRange?,
        sizeRangeBytes: LongRange?,
        details: SearchDetails = SearchDetails()
    ): MediaSearchQuery? {
        val query = MediaSearchQuery(
            normalizedNameQuery = normalizedName,
            nameMatcher = NameMatcher.compile(normalizedName),
            typeFilter = typeFilter,
            dateRange = dateRange,
            sizeRangeBytes = sizeRangeBytes,
            details = details
        )
        return query.takeUnless { it.isEmpty }
    }
}
