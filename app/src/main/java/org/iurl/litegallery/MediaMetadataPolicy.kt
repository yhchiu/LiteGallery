package org.iurl.litegallery

internal object MediaMetadataPolicy {
    // Photo grids and lists only render the thumbnail and name. A metadata
    // lookup would cause a second bind and thumbnail request with no UI change.
    fun needsPrefetch(item: MediaItemSkeleton, mode: MediaAdapter.ViewMode): Boolean =
        item.isVideo || mode == MediaAdapter.ViewMode.DETAILED

    // During a partial load the final media mix is unknown. Never suppress video
    // durations based on a previous page or on the first batch of a new load.
    fun needsPrefetchWindow(stats: FolderDisplayStats?, mode: MediaAdapter.ViewMode): Boolean =
        mode == MediaAdapter.ViewMode.DETAILED || stats == null || stats.videoCount > 0

    fun needsDetailedMetadata(item: MediaItem): Boolean {
        return item.size <= 0L ||
            item.width <= 0 ||
            item.height <= 0 ||
            (item.isVideo && item.duration <= 0L)
    }
}
