package org.iurl.litegallery

/** A rule, never a snapshot of matches. Dates are fixed civil days in filters.dateZoneId. */
internal data class SavedSearchDefinition(
    val nameQuery: String,
    val filters: SearchFilterState,
    val sort: String,
    val group: FolderGroupBy
) {
    init {
        require(nameQuery.length <= 1024 && '\u0000' !in nameQuery)
        require(HomeSearchQueryFactory.canSubmit(nameQuery, filters))
        require(sort in setOf("date_desc", "date_asc", "name_asc", "name_desc", "size_asc", "size_desc"))
        filters.sizeRangeBytes?.let { require(it.first >= 0 && !it.isEmpty()) }
        require((filters.dateRange == null) == (filters.dateZoneId == null))
        with(filters.details) {
            require(length == VideoLength.ANY || filters.typeFilter == MediaTypeFilter.VIDEOS)
            require(minimumMegapixels in setOf(0, 2, 8, 12, 24, 48))
            require(extension.length <= 64 && extension.all { it.isLetterOrDigit() })
            folderPath?.let { path ->
                require(path.length <= 4096 && '\u0000' !in path)
                require(path.startsWith('/') || MediaRefResolver.splitFolder(path) != null)
                require(path.split('/').none { it == "." || it == ".." })
            }
        }
    }

    fun inFolder(path: String) = copy(filters = filters.copy(details = filters.details.copy(folderPath = path)))
}
