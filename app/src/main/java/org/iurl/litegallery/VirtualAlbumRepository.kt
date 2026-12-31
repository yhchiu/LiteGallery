package org.iurl.litegallery

import androidx.room.withTransaction

/** Metadata only. Member edits go through the same provider checks as batch favorites. */
internal class VirtualAlbumRepository(private val db: MediaIndexDatabase) {
    private val dao get() = db.albumDao()

    suspend fun save(name: String, original: VirtualAlbum? = null): VirtualAlbum? {
        val title = SavedSearchStore.clean(name)
        val result = db.withTransaction {
            val duplicate = dao.named(title)
            if (duplicate != null && duplicate.id != original?.id) return@withTransaction null
            val now = System.currentTimeMillis()
            if (original == null) {
                val album = VirtualAlbum(name = title, createdAt = now, updatedAt = now)
                album.copy(id = dao.insert(album))
            } else {
                check(dao.get(original.id) == original && original.updatedAt < Long.MAX_VALUE)
                original.copy(name = title, updatedAt = maxOf(now, original.updatedAt + 1)).also {
                    check(dao.update(it) == 1)
                }
            }
        }
        if (result != null && original != null) db.albumRevision.incrementAndGet()
        return result
    }

    suspend fun delete(album: VirtualAlbum) {
        db.withTransaction {
            check(dao.get(album.id) == album && !dao.hasPending(album.id))
            dao.clear(album.id)
            check(dao.delete(album) == 1)
        }
        db.albumRevision.incrementAndGet()
    }
}
