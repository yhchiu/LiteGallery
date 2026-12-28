package org.iurl.litegallery

object HomeFolderFilter {
    fun apply(folders: List<MediaFolder>, query: FolderSearchQuery?): List<MediaFolder> {
        if (query == null || query.isEmpty || folders.isEmpty()) return folders
        // The Plus network shortcut is navigation, not a local folder name.
        return folders.filter { MediaSourceRegistry.isManaged(it.path) || query.matches(it) }
    }
}
