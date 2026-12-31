package org.iurl.litegallery

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "virtual_albums")
data class VirtualAlbum(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val rank: Long = 0,
    val createdAt: Long,
    val updatedAt: Long
)

// Same verified identity and file state as favorites, with independent membership and timestamps.
@Entity(tableName = "virtual_album_members", primaryKeys = [
    "albumId", "volumeName", "sourceVersion", "mediaType", "mediaStoreId", "generationAdded"
])
data class AlbumMember(val albumId: Long, @Embedded val entry: FavoriteEntity)

data class AlbumListing(
    val id: Long,
    val name: String,
    val updatedAt: Long,
    val rank: Long,
    val manual: Boolean,
    val definitionVersion: Int?,
    val definitionJson: String?
)
