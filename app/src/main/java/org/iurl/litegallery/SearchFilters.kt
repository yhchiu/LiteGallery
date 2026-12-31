package org.iurl.litegallery

import android.os.Bundle
import java.time.ZoneId

enum class MediaOrientation { ANY, LANDSCAPE, PORTRAIT, SQUARE }

enum class VideoLength(val range: LongRange?) {
    ANY(null),
    SHORT(1L until 60_000L),
    MEDIUM(60_000L until 300_000L),
    LONG(300_000L..Long.MAX_VALUE)
}

data class SearchDetails(
    val folderPath: String? = null,
    val extension: String = "",
    val length: VideoLength = VideoLength.ANY,
    val minimumMegapixels: Int = 0,
    val orientation: MediaOrientation = MediaOrientation.ANY
) {
    val needsDimensionsOrDuration: Boolean
        get() = length != VideoLength.ANY || minimumMegapixels > 0 || orientation != MediaOrientation.ANY

    val count: Int get() {
        var n = 0
        if (folderPath != null) n++
        if (extension.isNotEmpty()) n++
        if (minimumMegapixels > 0) n++
        if (length != VideoLength.ANY) n++
        if (orientation != MediaOrientation.ANY) n++
        return n
    }

    fun matchesExtension(name: String): Boolean {
        if (extension.isEmpty()) return true
        val dot = name.lastIndexOf('.')
        return dot >= 0 && name.length - dot - 1 == extension.length &&
            name.regionMatches(dot + 1, extension, 0, extension.length, ignoreCase = true)
    }
}

internal data class SearchFilterState(
    val typeFilter: MediaTypeFilter = MediaTypeFilter.ALL,
    val dateRange: TimeRange? = null,
    val sizeRangeBytes: LongRange? = null,
    val details: SearchDetails = SearchDetails(),
    val dateZoneId: String? = dateRange?.let { ZoneId.systemDefault().id }
) {
    val hasFilters: Boolean
        get() = typeFilter != MediaTypeFilter.ALL || dateRange != null ||
            sizeRangeBytes != null || details.count != 0

    fun withDetails(next: SearchDetails) = copy(
        typeFilter = if (next.length == VideoLength.ANY) typeFilter else MediaTypeFilter.VIDEOS,
        details = next
    )

    fun withType(type: MediaTypeFilter) = copy(
        typeFilter = type,
        details = if (type == MediaTypeFilter.VIDEOS) details else details.copy(length = VideoLength.ANY)
    )

    fun save() = Bundle().apply {
        putString("type", typeFilter.name)
        dateRange?.let {
            putString("dateZone", dateZoneId)
            putLong("from", it.startMsInclusive)
            putLong("until", it.endMsExclusive)
        }
        sizeRangeBytes?.let {
            putLong("minSize", it.first)
            putLong("maxSize", it.last)
        }
        putString("folder", details.folderPath)
        putString("extension", details.extension)
        putString("length", details.length.name)
        putInt("mp", details.minimumMegapixels)
        putString("orientation", details.orientation.name)
    }

    companion object {
        fun restore(data: Bundle?): SearchFilterState {
            if (data == null) return SearchFilterState()
            val from = data.getLong("from")
            val until = data.getLong("until")
            val minSize = data.getLong("minSize")
            val maxSize = data.getLong("maxSize", -1L)
            return SearchFilterState(
                MediaTypeFilter.entries.find { it.name == data.getString("type") } ?: MediaTypeFilter.ALL,
                if (from < until) TimeRange(from, until) else null,
                if (minSize <= maxSize) minSize..maxSize else null,
                SearchDetails(
                    folderPath = data.getString("folder"),
                    extension = data.getString("extension").orEmpty(),
                    length = VideoLength.entries.find { it.name == data.getString("length") } ?: VideoLength.ANY,
                    minimumMegapixels = data.getInt("mp"),
                    orientation = MediaOrientation.entries.find { it.name == data.getString("orientation") }
                        ?: MediaOrientation.ANY
                ),
                dateZoneId = if (from < until) data.getString("dateZone") ?: ZoneId.systemDefault().id else null
            )
        }
    }
}

internal data class SearchQueryKey(val normalizedNameQuery: String, val filters: SearchFilterState)
