package org.iurl.litegallery

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

internal class SearchPage(val event: LoadEvent, val snapshot: SearchSnapshot? = null)

internal class SearchSnapshot(
    val items: List<MediaItemSkeleton>,
    val revision: Long,
    private val sortOrder: String,
    private val groupBy: FolderGroupBy,
    private val labels: FolderDisplayLabels,
    private val prepared: Deferred<FolderDisplayResult>
) {
    suspend fun displayFor(sort: String, group: FolderGroupBy): FolderDisplayResult {
        if (sort == sortOrder && group == groupBy && !prepared.isCancelled) return prepared.await()
        // Grouping can change during a read. Never run two transforms over the same rows.
        prepared.cancelAndJoin()
        return withContext(Dispatchers.Default) { buildDisplay(items, sort, group, labels) }
    }
}

private fun CoroutineScope.buildDisplay(
    items: List<MediaItemSkeleton>,
    sort: String,
    group: FolderGroupBy,
    labels: FolderDisplayLabels
) = FolderDisplayBuilder.buildSearch(items, sort, group, labels) { ensureActive() }

/**
 * Keep the one accumulating list on the producer until the validated final page.
 * Small searches can finish while the Activity is still inflating. Preparing their
 * display here avoids a round trip from the main thread during the first traversal.
 */
internal fun Flow<LoadEvent>.prepareSearchPages(
    sortOrder: String,
    groupBy: FolderGroupBy,
    labels: FolderDisplayLabels,
    publishedRevision: () -> Long
): Flow<SearchPage> = channelFlow<SearchPage> {
    val items = ArrayList<MediaItemSkeleton>()
    var finished = false
    collect { event ->
        check(!finished) { "Unexpected page after search completion" }
        when (event) {
            is LoadEvent.FirstScreen -> {
                // A changed index can restart the search before the final page.
                items.clear()
                items.addAll(event.items)
            }
            is LoadEvent.Progress -> items.addAll(event.deltaItems)
            is LoadEvent.Failed -> finished = true
        }
        val snapshot = if (event is LoadEvent.Progress && event.isFinal) {
            check(items.size == event.totalLoaded) { "Incomplete search result" }
            finished = true
            val revision = publishedRevision()
            // No more writes after the final page. Cancellation also stops this child.
            val display = async(Dispatchers.Default) {
                buildDisplay(items, sortOrder, groupBy, labels)
            }
            SearchSnapshot(items, revision, sortOrder, groupBy, labels, display)
        } else null
        send(SearchPage(event, snapshot))
    }
}.flowOn(Dispatchers.IO)
