package org.iurl.litegallery

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.StringReader
import java.io.StringWriter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Every key, including nullable ones, must be present. No defaulting a damaged filter to "all". */
internal object SavedSearchCodec {
    const val VERSION = 1
    private const val MAX_JSON = 32768
    private val types = mapOf("all" to MediaTypeFilter.ALL, "image" to MediaTypeFilter.IMAGES,
        "video" to MediaTypeFilter.VIDEOS)
    private val lengths = mapOf("any" to VideoLength.ANY, "short" to VideoLength.SHORT,
        "medium" to VideoLength.MEDIUM, "long" to VideoLength.LONG)
    private val directions = mapOf("any" to MediaOrientation.ANY, "landscape" to MediaOrientation.LANDSCAPE,
        "portrait" to MediaOrientation.PORTRAIT, "square" to MediaOrientation.SQUARE)

    private fun <T> Map<String, T>.code(value: T) = entries.single { it.value == value }.key

    fun encode(rule: SavedSearchDefinition): String {
        val filters = rule.filters
        val details = filters.details
        val zone = filters.dateZoneId?.let(ZoneId::of)
        val range = filters.dateRange
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(requireNotNull(zone)).toLocalDate()
        val start = range?.let { day(it.startMsInclusive) }
        val end = range?.let { day(it.endMsExclusive - 1) }
        if (range != null) {
            require(SearchDateRangeConverter.localDateRangeToTimeRange(
                requireNotNull(start), requireNotNull(end), requireNotNull(zone)) == range)
        }
        val out = StringWriter()
        JsonWriter(out).use { json ->
            json.beginObject()
            json.name("name").value(rule.nameQuery)
            json.name("type").value(types.code(filters.typeFilter))
            json.name("folder").value(details.folderPath)
            json.name("extension").value(details.extension)
            json.name("length").value(lengths.code(details.length))
            json.name("mp").value(details.minimumMegapixels.toString())
            json.name("orientation").value(directions.code(details.orientation))
            // Use decimal strings so a JSON reader can never round a 64-bit endpoint via Double.
            json.name("minBytes").value(filters.sizeRangeBytes?.first?.toString())
            json.name("maxBytes").value(filters.sizeRangeBytes?.last?.toString())
            json.name("firstDay").value(start?.toString())
            json.name("lastDay").value(end?.toString())
            json.name("zone").value(zone?.id)
            json.name("sort").value(rule.sort)
            json.name("group").value(rule.group.preferenceValue)
            json.endObject()
        }
        return out.toString().also { require(it.length <= MAX_JSON) }
    }

    fun decode(version: Int, text: String): SavedSearchDefinition? {
        if (version != VERSION || text.length !in 1..MAX_JSON) return null
        return try {
            parse(text)
        } catch (_: Exception) {
            null
        }
    }

    private fun parse(text: String): SavedSearchDefinition {
        val values = mutableMapOf<String, String?>()
        JsonReader(StringReader(text)).use { json ->
            json.beginObject()
            while (json.hasNext()) {
                val key = json.nextName()
                require(key !in values && values.size < 14)
                values[key] = when (json.peek()) {
                    JsonToken.NULL -> { json.nextNull(); null }
                    JsonToken.STRING -> json.nextString()
                    else -> error("Unsupported saved search field")
                }
            }
            json.endObject()
            require(json.peek() == JsonToken.END_DOCUMENT)
        }
        fun field(key: String) = requireNotNull(values.getValue(key))
        val zone = values.getValue("zone")?.let(ZoneId::of)
        val first = values.getValue("firstDay")?.let(LocalDate::parse)
        val last = values.getValue("lastDay")?.let(LocalDate::parse)
        val dates = if (first == null && last == null && zone == null) null else {
            requireNotNull(SearchDateRangeConverter.localDateRangeToTimeRange(
                requireNotNull(first), requireNotNull(last), requireNotNull(zone)))
        }
        val min = values.getValue("minBytes")?.toLong()
        val max = values.getValue("maxBytes")?.toLong()
        val size = if (min == null && max == null) null else requireNotNull(min)..requireNotNull(max)
        val details = SearchDetails(values.getValue("folder"), field("extension"),
            lengths.getValue(field("length")), field("mp").toInt(), directions.getValue(field("orientation")))
        val filters = SearchFilterState(types.getValue(field("type")), dates, size, details, zone?.id)
        return SavedSearchDefinition(field("name"), filters, field("sort"),
            FolderGroupBy.entries.single { it.preferenceValue == field("group") })
    }
}
