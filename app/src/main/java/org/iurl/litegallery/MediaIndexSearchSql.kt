package org.iurl.litegallery

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery

object MediaIndexSearchSql {
    fun buildQuery(
        query: MediaSearchQuery,
        sortOrder: String,
        limit: Int,
        offset: Int = 0,
        after: MediaItemSkeleton? = null
    ): SupportSQLiteQuery {
        val sql = StringBuilder(
            "SELECT mediaStoreId AS id, path, name, dateModifiedMs AS dateModified, " +
                "sizeBytes AS size, mediaType = 'video' AS isVideo FROM media_items"
        )
        val args = mutableListOf<Any>()
        val where = mutableListOf<String>()

        MediaSearchSql.likePatternForNormalizedName(query.normalizedNameQuery)?.let { pattern ->
            where += "name COLLATE NOCASE LIKE ? ESCAPE '\\'"
            args += pattern
        }

        mediaTypeFor(query.typeFilter)?.let { mediaType ->
            where += "mediaType = ?"
            args += mediaType
        }

        query.dateRange?.let { range ->
            if (range.startMsInclusive <= 0L) where += "dateModifiedMs > 0"
            where += "dateModifiedMs >= ?"
            args += range.startMsInclusive
            where += "dateModifiedMs < ?"
            args += range.endMsExclusive
        }

        query.sizeRangeBytes?.let { range ->
            where += "sizeBytes > 0"
            where += "sizeBytes >= ?"
            args += range.first
            where += "sizeBytes <= ?"
            args += range.last
        }

        query.details.folderPath?.let {
            where += "folderPath = ?"
            args += it
        }
        if (query.details.extension.isNotEmpty()) {
            where += "name COLLATE NOCASE LIKE ? ESCAPE '\\'"
            args += MediaSearchSql.likePatternForNormalizedName("*." + query.details.extension)!!
        }
        addMetadataFilters(query.details, where, args)

        if (after != null) {
            require(sortOrder == "date_desc" && offset == 0)
            // The outer bound gives SQLite a range on the existing date index. Continue
            // within a tied date in exactly the same collation and order as ORDER BY.
            where += """dateModifiedMs <= ? AND
                (dateModifiedMs < ? OR name COLLATE NOCASE > ? OR
                  (name COLLATE NOCASE = ? AND path > ?))"""
            args += after.dateModified
            args += after.dateModified
            args += after.name
            args += after.name
            args += after.path
        }

        if (where.isNotEmpty()) {
            sql.append(" WHERE ")
            sql.append(where.joinToString(" AND "))
        }

        sql.append(" ORDER BY ")
        sql.append(orderByClause(sortOrder))
        sql.append(" LIMIT ?")
        args += limit.coerceAtLeast(0)
        if (offset > 0) {
            sql.append(" OFFSET ?")
            args += offset
        }

        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    // Local folders already have every skeleton. Only fetch IDs when an active
    // filter requires fields that the in-memory list deliberately omits.
    internal fun metadataIds(folderPath: String, details: SearchDetails): SupportSQLiteQuery {
        val clauses = mutableListOf("folderPath = ?")
        val args = mutableListOf<Any>(folderPath)
        addMetadataFilters(details, clauses, args)
        return SimpleSQLiteQuery(
            "SELECT mediaStoreId FROM media_items WHERE " + clauses.joinToString(" AND "),
            args.toTypedArray()
        )
    }

    private fun addMetadataFilters(
        details: SearchDetails,
        where: MutableList<String>,
        args: MutableList<Any>
    ) {
        details.length.range?.let {
            where += "mediaType = 'video' AND durationMs BETWEEN ? AND ?"
            args += it.first
            args += it.last
        }
        if (details.minimumMegapixels > 0 || details.orientation != MediaOrientation.ANY) {
            where += "width > 0 AND height > 0"
        }
        if (details.minimumMegapixels > 0) {
            where += "width * height >= ?"
            args += details.minimumMegapixels * 1_000_000L
        }
        when (details.orientation) {
            MediaOrientation.ANY -> Unit
            MediaOrientation.LANDSCAPE -> where += "width > height"
            MediaOrientation.PORTRAIT -> where += "width < height"
            MediaOrientation.SQUARE -> where += "width = height"
        }
    }

    private fun mediaTypeFor(filter: MediaTypeFilter): String? {
        return when (filter) {
            MediaTypeFilter.IMAGES -> MEDIA_INDEX_TYPE_IMAGE
            MediaTypeFilter.VIDEOS -> MEDIA_INDEX_TYPE_VIDEO
            MediaTypeFilter.ALL -> null
        }
    }

    private fun orderByClause(sortOrder: String): String {
        return when (sortOrder) {
            "date_asc" -> "dateModifiedMs ASC, name COLLATE NOCASE ASC, path ASC"
            "name_asc" -> "name COLLATE NOCASE ASC, dateModifiedMs DESC, path ASC"
            "name_desc" -> "name COLLATE NOCASE DESC, dateModifiedMs DESC, path ASC"
            "size_desc" -> "CASE WHEN sizeBytes > 0 THEN 0 ELSE 1 END ASC, sizeBytes DESC, name COLLATE NOCASE ASC, path ASC"
            "size_asc" -> "CASE WHEN sizeBytes > 0 THEN 0 ELSE 1 END ASC, sizeBytes ASC, name COLLATE NOCASE ASC, path ASC"
            else -> "dateModifiedMs DESC, name COLLATE NOCASE ASC, path ASC"
        }
    }
}
