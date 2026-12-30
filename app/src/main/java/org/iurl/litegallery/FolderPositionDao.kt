package org.iurl.litegallery

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert

/** One opt-in anchor per local folder. No file path, grid snapshot or foreign key to the index. */
@Entity(tableName = "folder_positions")
data class FolderPosition(
    @PrimaryKey val folderKey: String,
    val sourceVersion: String,
    val mediaType: String,
    val mediaStoreId: Long,
    val generationAdded: Long,
    val adapterHint: Int,
    val offsetPx: Int,
    val sortOrder: String,
    val groupBy: String,
    val viewMode: String,
    val spanCount: Int,
    val widthPx: Int,
    val densityDpi: Int,
    val updatedAtMs: Long
)

data class FolderPositionMatch(
    @Embedded val saved: FolderPosition,
    @Embedded(prefix = "row_") val item: MediaItemSkeleton
)

@Dao
interface FolderPositionDao {
    // Read the anchor and the matching published row in a single SQLite snapshot.
    @Query("""
        SELECT p.*, m.mediaStoreId AS row_id, m.path AS row_path, m.name AS row_name,
               m.dateModifiedMs AS row_dateModified, m.sizeBytes AS row_size,
               m.mediaType = 'video' AS row_isVideo
        FROM folder_positions p
        JOIN media_items m ON m.mediaType = p.mediaType AND m.mediaStoreId = p.mediaStoreId
        JOIN folder_index f ON f.path = p.folderKey
        JOIN media_sync_state s ON s.volumeName = 'external'
        WHERE p.folderKey = :folder AND p.sourceVersion = :version AND s.version = :version
          AND s.generation = :generation AND f.itemCount = :count
          AND p.mediaType IN ('image', 'video') AND p.mediaStoreId > 0 AND p.generationAdded > 0
          AND m.folderPath = p.folderKey AND m.generationAdded = p.generationAdded
    """)
    suspend fun match(folder: String, version: String, generation: Long, count: Int): FolderPositionMatch?

    @Query("SELECT * FROM folder_positions WHERE folderKey = :key")
    suspend fun position(key: String): FolderPosition?

    @Upsert
    suspend fun save(row: FolderPosition)

    @Query("DELETE FROM folder_positions WHERE folderKey = :key")
    suspend fun clear(key: String)

    @Query("DELETE FROM folder_positions")
    suspend fun clearAll()

    @Query("""
        SELECT * FROM media_items
        WHERE mediaType = :type AND mediaStoreId = :id AND folderPath = :folder
    """)
    suspend fun publishedItem(folder: String, type: String, id: Long): MediaIndexEntity?
}
