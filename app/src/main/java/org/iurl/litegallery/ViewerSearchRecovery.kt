package org.iurl.litegallery

import android.content.Context

/**
 * One-shot handoff for a Viewer opened before the last page. Android may destroy
 * the stopped search Activity, cancelling its lifecycle job. Keep only the query
 * and validation stamps, never a reference to the Activity or another result list.
 */
internal class ViewerSearchRecovery(
    private val query: MediaSearchQuery,
    private val sortOrder: String,
    private val access: LocalMediaAccess,
    private val revision: Long
) {
    @Volatile private var ownerDestroyed = false

    fun ownerDestroyed() {
        ownerDestroyed = true
    }

    suspend fun recover(context: Context, scanner: MediaScanner): ViewerMediaList? {
        if (!ownerDestroyed || access.mustRefresh) return null
        ownerDestroyed = false
        fun valid() = revision == scanner.publishedRevision && access == LocalMediaAccess.scope(context)
        if (!valid()) return null
        if (BuildConfig.DEBUG) android.util.Log.i("SearchPerf", "viewerRecovery=1")
        return scanner.searchIndexedMediaStreamed(query, sortOrder).readViewerPages(sortOrder) { valid() }
    }
}
