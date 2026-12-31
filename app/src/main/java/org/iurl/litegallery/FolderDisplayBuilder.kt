package org.iurl.litegallery

import java.math.BigInteger
import java.util.Calendar
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

data class FolderDisplayLabels(
    val unknownDate: String,
    val unknownSize: String,
    val imageType: String,
    val videoType: String,
    val otherType: String,
    val dayZone: java.time.ZoneId? = null,
    val formatSize: (Long) -> String
)

data class FolderDisplayResult(
    val sortedMediaItems: List<MediaItemSkeleton>,
    val displayItems: List<FolderDisplayItem>,
    val fastScrollSections: List<FastScrollSection>,
    val isGrouped: Boolean,
    val stats: FolderDisplayStats
)

data class FolderDisplayStats(
    val itemCount: Int,
    val totalSizeBytes: Long,
    val videoCount: Int,
    val unknownSizeCount: Int = 0,
    // Only populated when the exact total cannot fit in a Long.
    val oversizedTotal: BigInteger? = null
) {
    companion object {
        val EMPTY = FolderDisplayStats(itemCount = 0, totalSizeBytes = 0L, videoCount = 0)
    }
}

object FolderDisplayBuilder {
    private const val TARGET_SIZE_BUCKETS = 5

    // Check for cancellation every this many items so a superseded sort/group switch
    // aborts promptly without paying a check on every single element.
    private const val CANCELLATION_CHECK_INTERVAL = 512

    /**
     * Build the folder display model.
     *
     * [ensureActive] is invoked periodically inside the per-item loops; callers running this
     * on a coroutine can pass `{ coroutineContext.ensureActive() }` so that rapidly switching
     * sort/group cancels a stale build instead of letting it run to completion. It defaults to
     * a no-op for non-coroutine callers (e.g. tests).
     */
    fun build(
        items: List<MediaItemSkeleton>,
        sortOrder: String,
        groupBy: FolderGroupBy,
        labels: FolderDisplayLabels,
        searchQuery: MediaSearchQuery? = null,
        matchingIds: LongArray? = null,
        ensureActive: () -> Unit = {}
    ): FolderDisplayResult {
        val filteredItems = if (searchQuery == null || searchQuery.isEmpty || items.isEmpty()) {
            items
        } else {
            items.filterIndexed { index, item ->
                if (index % CANCELLATION_CHECK_INTERVAL == 0) ensureActive()
                (matchingIds == null || matchingIds.binarySearch(item.id) >= 0) && searchQuery.matches(item)
            }
        }
        ensureActive()
        val stats = buildStats(filteredItems, ensureActive)
        val sortedItems = sortMediaItems(filteredItems, sortOrder)
        ensureActive()
        if (groupBy == FolderGroupBy.NONE || sortedItems.isEmpty()) {
            val flatSections = if (sortedItems.isNotEmpty()) buildIndexForFlatList(sortedItems, sortOrder, labels, ensureActive) else emptyList()
            return FolderDisplayResult(
                sortedMediaItems = sortedItems,
                displayItems = emptyList(),
                fastScrollSections = flatSections,
                isGrouped = false,
                stats = stats
            )
        }

        val dateGroups = if (groupBy == FolderGroupBy.DATE && sortedItems is RandomAccess &&
            (sortOrder == "date_desc" || sortOrder == "date_asc")
        ) buildDateSections(sortedItems, labels, ensureActive) else null
        val groupedDisplay = dateGroups ?: buildDisplayItems(sortedItems, groupBy, labels, ensureActive)
        return FolderDisplayResult(
            sortedMediaItems = sortedItems,
            displayItems = groupedDisplay.displayItems,
            fastScrollSections = groupedDisplay.fastScrollSections,
            isGrouped = true,
            stats = stats
        )
    }

    /** Room normally returns the default search in display order. Check that order
     * while counting and marking month changes, without copying or sorting the list.
     */
    internal fun buildSearch(
        items: List<MediaItemSkeleton>,
        sortOrder: String,
        groupBy: FolderGroupBy,
        labels: FolderDisplayLabels,
        ensureActive: () -> Unit
    ): FolderDisplayResult {
        if (items.isEmpty() || sortOrder != "date_desc" || groupBy != FolderGroupBy.NONE) {
            return build(items, sortOrder, groupBy, labels, ensureActive = ensureActive)
        }

        ensureActive()
        val month = createDateGroupSelector(labels)
        val sections = ArrayList<FastScrollSection>()
        var lastDate = Long.MAX_VALUE
        var lastLabel = ""
        val stats = buildStats(items, ensureActive) { index, item ->
            if (item.dateModified > lastDate) {
                return build(items, sortOrder, groupBy, labels, ensureActive = ensureActive)
            }
            lastDate = item.dateModified
            val title = month(item).title
            if (title != lastLabel) {
                sections.add(FastScrollSection(index, title))
                lastLabel = title
            }
        }
        ensureActive()
        return FolderDisplayResult(items, emptyList(), sections, isGrouped = false, stats = stats)
    }

    private inline fun buildStats(
        items: List<MediaItemSkeleton>,
        ensureActive: () -> Unit,
        visit: (Int, MediaItemSkeleton) -> Unit = { _, _ -> }
    ): FolderDisplayStats {
        var totalSizeBytes = 0L
        var videoCount = 0
        var unknown = 0
        var oversized: BigInteger? = null
        items.forEachIndexed { index, item ->
            if (index % CANCELLATION_CHECK_INTERVAL == 0) ensureActive()
            visit(index, item)
            val size = item.size
            if (size <= 0L) {
                unknown++
            } else if (size <= Long.MAX_VALUE - totalSizeBytes) {
                totalSizeBytes += size
            } else {
                oversized = (oversized ?: BigInteger.valueOf(totalSizeBytes)) + BigInteger.valueOf(size)
                totalSizeBytes = Long.MAX_VALUE
            }
            if (item.isVideo) videoCount++
        }
        return FolderDisplayStats(
            itemCount = items.size,
            totalSizeBytes = totalSizeBytes,
            videoCount = videoCount,
            unknownSizeCount = unknown,
            oversizedTotal = oversized
        )
    }

    private fun buildIndexForFlatList(
        sortedItems: List<MediaItemSkeleton>,
        sortOrder: String,
        labels: FolderDisplayLabels,
        ensureActive: () -> Unit
    ): List<FastScrollSection> {
        val sections = mutableListOf<FastScrollSection>()
        var currentLabel = ""

        // Use a dummy group selector that matches the sort order
        val selector = when (sortOrder) {
            "name_asc", "name_desc" -> createGroupSelector(sortedItems, FolderGroupBy.NAME, labels)
            "size_asc", "size_desc" -> createGroupSelector(sortedItems, FolderGroupBy.SIZE, labels)
            else -> createGroupSelector(sortedItems, FolderGroupBy.DATE, labels) // Default to DATE
        }

        sortedItems.forEachIndexed { i, item ->
            if (i % CANCELLATION_CHECK_INTERVAL == 0) ensureActive()
            val groupInfo = selector(item)
            val label = groupInfo.title
            if (label != currentLabel) {
                sections.add(FastScrollSection(adapterPosition = i, title = label))
                currentLabel = label
            }
        }
        return sections
    }

    fun sortMediaItems(items: List<MediaItemSkeleton>, sortOrder: String): List<MediaItemSkeleton> {
        return when (sortOrder) {
            "date_desc" -> {
                // MediaStore already returns newest first. Keep that immutable snapshot
                // when possible instead of allocating and sorting another reference array.
                var previous = Long.MAX_VALUE
                for (item in items) {
                    if (item.dateModified > previous) return items.sortedByDescending { it.dateModified }
                    previous = item.dateModified
                }
                items
            }
            "date_asc" -> items.sortedBy { it.dateModified }
            "name_asc" -> items.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            "name_desc" -> items.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.name })
            "size_desc" -> items.sortedWith(sizeDescendingComparator)
            "size_asc" -> items.sortedWith(sizeAscendingComparator)
            else -> items.sortedByDescending { it.dateModified }
        }
    }

    private val sizeDescendingComparator = compareBy<MediaItemSkeleton> { it.size <= 0L }
        .thenByDescending { it.size }

    private val sizeAscendingComparator = compareBy<MediaItemSkeleton> { it.size <= 0L }
        .thenBy { it.size }

    // In date order, a month is normally one run. Preserve the general grouping
    // behavior if a local calendar transition ever splits a month into multiple runs.
    private fun buildDateSections(
        items: List<MediaItemSkeleton>,
        labels: FolderDisplayLabels,
        ensureActive: () -> Unit
    ): GroupedDisplayResult? {
        val select = createDateGroupSelector(labels)
        val sections = ArrayList<FastScrollSection>()
        val headers = ArrayList<FolderDisplayItem.Header>()
        val seen = HashSet<GroupInfo>()
        var group = select(items.first())
        var start = 0
        fun finishGroup(end: Int) {
            sections.add(FastScrollSection(start + headers.size, group.title))
            headers.add(FolderDisplayItem.Header(group.key, group.title, end - start))
        }
        for (index in 1 until items.size) {
            if (index % CANCELLATION_CHECK_INTERVAL == 0) ensureActive()
            val next = select(items[index])
            if (next == group) continue
            seen.add(group)
            if (next in seen) return null
            finishGroup(index)
            group = next
            start = index
        }
        finishGroup(items.size)
        return GroupedDisplayResult(DateGroupedRows(items, sections, headers), sections)
    }

    private fun buildDisplayItems(
        sortedItems: List<MediaItemSkeleton>,
        groupBy: FolderGroupBy,
        labels: FolderDisplayLabels,
        ensureActive: () -> Unit
    ): GroupedDisplayResult {
        val groupSelector = createGroupSelector(sortedItems, groupBy, labels)
        val groups = linkedMapOf<GroupInfo, MutableList<FolderDisplayItem.Media>>()
        sortedItems.forEachIndexed { index, item ->
            if (index % CANCELLATION_CHECK_INTERVAL == 0) ensureActive()
            val group = groupSelector(item)
            groups.getOrPut(group) { mutableListOf() }
                .add(FolderDisplayItem.Media(item, mediaIndex = index))
        }

        val displayItems = ArrayList<FolderDisplayItem>(sortedItems.size + groups.size)
        val fastScrollSections = ArrayList<FastScrollSection>(groups.size)
        groups.forEach { (group, media) ->
            fastScrollSections.add(
                FastScrollSection(
                    adapterPosition = displayItems.size,
                    title = group.title
                )
            )
            displayItems.add(FolderDisplayItem.Header(group.key, group.title, media.size))
            displayItems.addAll(media)
        }
        return GroupedDisplayResult(displayItems, fastScrollSections)
    }

    private fun createGroupSelector(
        items: List<MediaItemSkeleton>,
        groupBy: FolderGroupBy,
        labels: FolderDisplayLabels
    ): (MediaItemSkeleton) -> GroupInfo {
        return when (groupBy) {
            FolderGroupBy.DATE -> createDateGroupSelector(labels)
            FolderGroupBy.NAME -> createNameGroupSelector()
            FolderGroupBy.SIZE -> createSizeGroupSelector(items, labels)
            FolderGroupBy.TYPE -> createTypeGroupSelector(labels)
            FolderGroupBy.NONE -> createNoneGroupSelector()
        }
    }

    private fun createNoneGroupSelector(): (MediaItemSkeleton) -> GroupInfo {
        val noneGroup = GroupInfo("none", "")
        return { noneGroup }
    }

    private fun createDateGroupSelector(labels: FolderDisplayLabels): (MediaItemSkeleton) -> GroupInfo {
        labels.dayZone?.let { zone ->
            val unknown = GroupInfo("date:unknown", labels.unknownDate)
            val groups = HashMap<Long, GroupInfo>()
            var first = 0L
            var until = 0L
            var last = unknown
            return { item ->
                val ms = item.dateModified
                if (ms <= 0L) unknown else {
                    if (ms < first || ms >= until) {
                        val day = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
                        first = day.atStartOfDay(zone).toInstant().toEpochMilli()
                        until = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                        last = groups.getOrPut(first) { GroupInfo("day:$day", day.toString().replace('-', '/')) }
                    }
                    last
                }
            }
        }
        val calendar = Calendar.getInstance()
        val groupCache = HashMap<Int, GroupInfo>()
        val unknownGroup = GroupInfo("date:unknown", labels.unknownDate)
        var lastGroup = unknownGroup
        var monthStart = 0L
        var nextMonth = 0L
        return { item ->
            if (item.dateModified <= 0L) {
                unknownGroup
            } else if (item.dateModified >= monthStart && item.dateModified < nextMonth) {
                lastGroup
            } else {
                calendar.timeInMillis = item.dateModified
                val year = calendar.get(Calendar.YEAR)
                val month = calendar.get(Calendar.MONTH) + 1
                val cacheKey = (year * 100) + month
                val group = groupCache.getOrPut(cacheKey) {
                    val monthText = twoDigitMonth(month)
                    GroupInfo(
                        key = "date:$year$monthText",
                        title = "$year/$monthText"
                    )
                }
                // Date-ordered photos often share a month. Cache its local boundaries
                // after two matches so name/size sorts don't calculate them for every item.
                if (group === lastGroup) {
                    calendar.clear()
                    calendar.set(year, month - 1, 1)
                    monthStart = calendar.timeInMillis
                    calendar.clear()
                    calendar.set(year, month, 1)
                    nextMonth = calendar.timeInMillis
                } else {
                    monthStart = 0L
                    nextMonth = 0L
                }
                lastGroup = group
                group
            }
        }
    }

    private fun createNameGroupSelector(): (MediaItemSkeleton) -> GroupInfo {
        val groupCache = HashMap<String, GroupInfo>()
        val fallbackGroup = GroupInfo("name:#", "#")
        return { item ->
            if (item.name.isEmpty()) {
                fallbackGroup
            } else {
                val title = item.name.substring(0, item.name.offsetByCodePoints(0, 1))
                    .uppercase(Locale.getDefault())
                groupCache.getOrPut(title) {
                    GroupInfo("name:$title", title)
                }
            }
        }
    }

    private fun createSizeGroupSelector(
        items: List<MediaItemSkeleton>,
        labels: FolderDisplayLabels
    ): (MediaItemSkeleton) -> GroupInfo {
        var minSize = Long.MAX_VALUE
        var maxSize = Long.MIN_VALUE
        var hasPositiveSize = false
        items.forEach { item ->
            val size = item.size
            if (size > 0L) {
                hasPositiveSize = true
                if (size < minSize) minSize = size
                if (size > maxSize) maxSize = size
            }
        }

        val unknownGroup = GroupInfo("size:unknown", labels.unknownSize)
        if (!hasPositiveSize) {
            return { unknownGroup }
        }

        if (minSize == maxSize) {
            val title = labels.formatSize(minSize)
            val singleSizeGroup = GroupInfo("size:$minSize-$maxSize", title)
            return { item ->
                if (item.size <= 0L) {
                    unknownGroup
                } else {
                    singleSizeGroup
                }
            }
        }

        val step = niceRoundUp(ceil((maxSize - minSize).toDouble() / TARGET_SIZE_BUCKETS).toLong())
            .coerceAtLeast(1L)
        val bucketCount = (((maxSize - minSize) / step) + 1).coerceAtMost(TARGET_SIZE_BUCKETS.toLong()).toInt()
        val bucketGroups = Array<GroupInfo?>(bucketCount) { null }

        return { item ->
            if (item.size <= 0L) {
                unknownGroup
            } else {
                val rawIndex = ((item.size - minSize) / step).toInt()
                val index = rawIndex.coerceIn(0, bucketCount - 1)
                bucketGroups[index] ?: run {
                    val start = minSize + (index * step)
                    val end = if (index == bucketCount - 1) {
                        maxSize
                    } else {
                        (start + step - 1).coerceAtMost(maxSize)
                    }
                    val title = if (start == end) {
                        labels.formatSize(start)
                    } else {
                        "${labels.formatSize(start)} - ${labels.formatSize(end)}"
                    }
                    GroupInfo("size:$start-$end", title).also { bucketGroups[index] = it }
                }
            }
        }
    }

    private fun niceRoundUp(value: Long): Long {
        if (value <= 1L) return 1L
        val exponent = floor(log10(value.toDouble())).toInt()
        val base = 10.0.pow(exponent).toLong().coerceAtLeast(1L)
        val scaled = value.toDouble() / base
        val multiplier = when {
            scaled <= 1.0 -> 1L
            scaled <= 2.0 -> 2L
            scaled <= 5.0 -> 5L
            else -> 10L
        }
        return multiplier * base
    }

    private fun createTypeGroupSelector(labels: FolderDisplayLabels): (MediaItemSkeleton) -> GroupInfo {
        val imageGroup = GroupInfo("type:image", labels.imageType)
        val videoGroup = GroupInfo("type:video", labels.videoType)
        return { item ->
            if (item.isVideo) videoGroup else imageGroup
        }
    }

    private fun twoDigitMonth(month: Int): String {
        return if (month < 10) "0$month" else month.toString()
    }

    private data class GroupInfo(
        val key: String,
        val title: String
    )

    private data class GroupedDisplayResult(
        val displayItems: List<FolderDisplayItem>,
        val fastScrollSections: List<FastScrollSection>
    )
}
