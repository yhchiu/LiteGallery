package org.iurl.litegallery

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn

/** Rebuild only the missing Viewer list. Nothing is published to the album cache. */
internal suspend fun recoverViewerFolder(
    context: Context,
    scanner: MediaScanner,
    folder: String,
    sortOrder: String,
    access: LocalMediaAccess?,
    targetPath: String?,
    targetId: Long,
    video: Boolean
): ViewerMediaList? {
    if (access == null || access == LocalMediaAccess.NONE || targetPath.isNullOrBlank()) return null
    val revision = scanner.publishedRevision
    fun valid() = revision == scanner.publishedRevision && access == LocalMediaAccess.scope(context)
    if (!valid()) return null
    if (BuildConfig.DEBUG) android.util.Log.i("IndexPerf", "viewerFolderRecovery=1")
    // Use the same checkpoint checks and exact folder filter as the grid. A changing
    // selection must be read from MediaStore even if the permission flags are unchanged.
    val pages = scanner.scanMediaInFolderStreamed(
        folder, useIndex = !access.mustRefresh, allowFullFallback = false
    ).flowOn(Dispatchers.IO)
    return pages.readViewerPages(sortOrder) { rows ->
        valid() && rows.any { it.path == targetPath && it.id == targetId && it.isVideo == video }
    }
}

internal suspend fun Flow<LoadEvent>.readViewerPages(
    sortOrder: String,
    valid: (List<MediaItemSkeleton>) -> Boolean
): ViewerMediaList? {
    val rows = ArrayList<MediaItemSkeleton>()
    var complete = false
    collect { event ->
        when (event) {
            is LoadEvent.FirstScreen -> {
                // A failed Room checkpoint can restart this stream from MediaStore.
                rows.clear()
                complete = false
                rows.addAll(event.items)
            }
            is LoadEvent.Progress -> {
                rows.addAll(event.deltaItems)
                complete = event.isFinal && rows.size == event.totalLoaded
            }
            is LoadEvent.Failed -> throw event.error
        }
    }
    if (!complete || rows.isEmpty()) return null
    currentCoroutineContext().ensureActive()
    val sorted = FolderDisplayBuilder.sortMediaItems(rows, sortOrder)
    currentCoroutineContext().ensureActive()
    return if (valid(sorted)) ViewerMediaList.fromSkeletons(sorted) else null
}
