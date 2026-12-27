package org.iurl.litegallery

import java.io.File

/** Keep one cover per discovered folder. Counts and sizes only become final on publication. */
internal class IndexPreview {
    private val covers = linkedMapOf<String, MediaFolder>()
    private var published = 0
    private var lastUpdate = 0L

    fun add(batch: List<MediaIndexEntity>, elapsedMs: Long): List<MediaFolder>? {
        for (item in batch) {
            covers.getOrPut(item.folderPath) {
                MediaFolder(
                    name = File(item.folderPath).name,
                    path = item.folderPath,
                    itemCount = 0,
                    thumbnail = item.path,
                    latestDateModifiedMs = item.dateModifiedMs,
                    indexing = true
                )
            }
        }
        if (covers.size == published || (published > 0 && elapsedMs - lastUpdate < 500)) return null
        lastUpdate = elapsedMs
        published = covers.size
        return covers.values.toList()
    }
}
