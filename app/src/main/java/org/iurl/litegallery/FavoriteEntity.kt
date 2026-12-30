package org.iurl.litegallery

import androidx.room.Embedded
import androidx.room.Entity

/** A MediaStore identity. The version belongs to the volume, not to a permission scope. */
data class FavoriteIdentity(
    val volumeName: String,
    val sourceVersion: String,
    val mediaType: String,
    val mediaStoreId: Long,
    val generationAdded: Long,
    val sizeBytes: Long,
    val dateModifiedMs: Long
)

@Entity(
    tableName = "favorites",
    primaryKeys = ["volumeName", "sourceVersion", "mediaType", "mediaStoreId", "generationAdded"]
)
data class FavoriteEntity(
    @Embedded val identity: FavoriteIdentity,
    val addedAtMs: Long,
    val state: String = "active",
    val trashKey: String? = null
)
