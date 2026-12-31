package org.iurl.litegallery

/**
 * One committed result in media order. Group headers and section offsets have no place here.
 * The owning screen invalidates this scope before changing the result or its membership.
 */
internal class SelectionScope(
    val items: List<MediaItemSkeleton>,
    val stats: FolderDisplayStats,
    val displayGeneration: Int,
    val access: LocalMediaAccess,
    val publishedRevision: Long,
    val favoriteRevision: Long? = null,
    val albumRevision: Long? = null,
    val albumId: Long? = null
) {
    init {
        require(items.size == stats.itemCount && stats.unknownSizeCount in 0..items.size)
    }

    fun matches(other: SelectionScope): Boolean =
        items === other.items && stats == other.stats && displayGeneration == other.displayGeneration &&
            access == other.access && publishedRevision == other.publishedRevision &&
            favoriteRevision == other.favoriteRevision && albumRevision == other.albumRevision &&
            albumId == other.albumId
}
