package org.iurl.litegallery

data class TimeRange(
    val startMsInclusive: Long,
    val endMsExclusive: Long
) {
    init {
        require(endMsExclusive > startMsInclusive) {
            "TimeRange must be non-empty: [$startMsInclusive, $endMsExclusive)"
        }
    }

    operator fun contains(ms: Long): Boolean =
        ms >= startMsInclusive && ms < endMsExclusive
}

enum class MediaTypeFilter {
    ALL,
    IMAGES,
    VIDEOS
}

data class MediaSearchQuery(
    val normalizedNameQuery: String = "",
    val nameMatcher: NameMatcher? = null,
    val typeFilter: MediaTypeFilter = MediaTypeFilter.ALL,
    val dateRange: TimeRange? = null,
    val sizeRangeBytes: LongRange? = null,
    val details: SearchDetails = SearchDetails()
) {
    init {
        require(normalizedNameQuery.isEmpty() == (nameMatcher == null)) {
            "normalizedNameQuery and nameMatcher must agree on empty/non-empty"
        }
    }

    val isEmpty: Boolean
        get() = nameMatcher == null &&
            typeFilter == MediaTypeFilter.ALL &&
            dateRange == null &&
            sizeRangeBytes == null && details.count == 0

    // Folder, dimensions and duration are applied by the index before the skeleton projection.
    fun matches(item: MediaItemSkeleton): Boolean {
        when (typeFilter) {
            MediaTypeFilter.IMAGES -> if (item.isVideo) return false
            MediaTypeFilter.VIDEOS -> if (!item.isVideo) return false
            MediaTypeFilter.ALL -> {}
        }

        sizeRangeBytes?.let { range ->
            if (item.size <= 0L) return false
            if (item.size !in range) return false
        }

        dateRange?.let { range ->
            if (item.dateModified <= 0L || item.dateModified !in range) return false
        }

        if (!details.matchesExtension(item.name)) return false

        nameMatcher?.let { matcher ->
            if (!matcher.matches(item.name)) return false
        }

        return true
    }
}

object MediaSearchSql {
    fun likePatternForNormalizedName(normalizedNameQuery: String): String? {
        if (normalizedNameQuery.isBlank()) return null
        return buildString {
            if ('*' !in normalizedNameQuery) append('%')
            normalizedNameQuery.forEach { char ->
                when (char) {
                    '*' -> append('%')
                    '%', '_', '\\' -> {
                        append('\\')
                        append(char)
                    }
                    else -> append(char)
                }
            }
            if ('*' !in normalizedNameQuery) append('%')
        }
    }
}
