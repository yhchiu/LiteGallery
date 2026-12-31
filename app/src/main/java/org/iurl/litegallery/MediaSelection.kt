package org.iurl.litegallery

import java.math.BigInteger

/** Main-thread state. Store inclusions in normal mode and exclusions in select-all mode. */
internal class MediaSelection(val scope: SelectionScope) {
    private var exceptions = HashSet<Int>()
    private var all = false
    val count get() = if (all) scope.stats.itemCount - exceptions.size else exceptions.size
    val isAllSelected get() = count > 0 && count == scope.stats.itemCount

    var unknownSizeCount = 0
        private set
    var knownBytes = 0L
        private set
    var oversizedTotal: BigInteger? = null
        private set

    fun contains(index: Int): Boolean = index in scope.items.indices && (all != (index in exceptions))

    fun toggle(index: Int) {
        val size = scope.items[index].size
        val addingException = exceptions.add(index)
        if (!addingException) exceptions.remove(index)
        val selected = all != addingException
        if (size <= 0L) {
            unknownSizeCount += if (selected) 1 else -1
        } else {
            val delta = if (selected) size else -size
            if (oversizedTotal != null || delta > Long.MAX_VALUE - knownBytes) {
                val exact = (oversizedTotal ?: BigInteger.valueOf(knownBytes)) + BigInteger.valueOf(delta)
                oversizedTotal = exact.takeIf { it.bitLength() > 63 }
                knownBytes = if (oversizedTotal == null) exact.toLong() else Long.MAX_VALUE
            } else {
                knownBytes += delta
            }
        }
        // Discard a large table when the user manually reaches either extreme.
        if (exceptions.size == scope.stats.itemCount) selectAll(!all)
    }

    fun selectAll(selected: Boolean) {
        all = selected
        // HashSet.clear would visit its backing table.
        exceptions = HashSet()
        knownBytes = if (selected) scope.stats.totalSizeBytes else 0L
        unknownSizeCount = if (selected) scope.stats.unknownSizeCount else 0
        oversizedTotal = if (selected) scope.stats.oversizedTotal else null
    }

    /** The controller freezes toggles until this worker stops. Never retain a second full list. */
    suspend fun forEachBatch(limit: Int, consume: suspend (List<MediaItemSkeleton>) -> Unit) {
        require(limit > 0)
        var buffer = ArrayList<MediaItemSkeleton>(limit)
        suspend fun append(index: Int) {
            buffer.add(scope.items[index])
            if (buffer.size == limit) {
                consume(buffer)
                buffer = ArrayList(limit)
            }
        }
        if (all) {
            for (i in scope.items.indices) {
                if (exceptions.isEmpty() || i !in exceptions) append(i)
            }
        } else {
            for (i in exceptions) append(i)
        }
        if (buffer.isNotEmpty()) consume(buffer)
    }

    /** A bounded action such as sharing can ask for a small list in media order. */
    fun selectedItems(limit: Int): List<MediaItemSkeleton>? {
        if (count > limit) return null
        return if (all) {
            scope.items.filterIndexed { index, _ -> index !in exceptions }
        } else {
            exceptions.sorted().map { scope.items[it] }
        }
    }
}
