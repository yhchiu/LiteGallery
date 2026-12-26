package org.iurl.litegallery

internal object MediaMetadataPolicy {
    // Photo grids and lists only render the thumbnail and name. A metadata
    // lookup would cause a second bind and thumbnail request with no UI change.
    fun needsPrefetch(item: MediaItemSkeleton, mode: MediaAdapter.ViewMode): Boolean =
        item.isVideo || mode == MediaAdapter.ViewMode.DETAILED

    fun needsDetailedMetadata(item: MediaItem): Boolean {
        return item.size <= 0L ||
            item.width <= 0 ||
            item.height <= 0 ||
            (item.isVideo && item.duration <= 0L)
    }
}
