package org.iurl.litegallery

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query

// Visibility always requires a matching, published media row. Never match a path alone.
internal const val VISIBLE = """
    f.volumeName = :volume AND f.sourceVersion = :version
    AND f.state = 'active' AND f.trashKey IS NULL
    AND m.mediaType = f.mediaType AND m.mediaStoreId = f.mediaStoreId
    AND m.generationAdded = f.generationAdded AND m.generationAdded > 0
    AND m.sizeBytes = f.sizeBytes AND m.sizeBytes > 0
    AND m.dateModifiedMs = f.dateModifiedMs AND m.dateModifiedMs > 0
    AND substr(m.path, 1, 1) = '/'
"""

internal const val SKELETON = """
    m.mediaStoreId AS id, m.path, m.name, m.dateModifiedMs AS dateModified,
    m.sizeBytes AS size, m.mediaType = 'video' AS isVideo
"""

internal const val FAVORITE_VISIBLE_SQL = "SELECT " + SKELETON +
    " FROM media_items m CROSS JOIN favorites f WHERE m.path IN (:paths) AND " + VISIBLE

internal const val FAVORITE_PAGE_SQL = "SELECT " + SKELETON +
    " FROM favorites f CROSS JOIN media_items m WHERE f.mediaType = :type AND f.mediaStoreId > :afterId AND " +
    VISIBLE + " ORDER BY f.mediaStoreId LIMIT :limit"

internal const val FAVORITE_PRESENT_SQL = "SELECT EXISTS(SELECT 1 FROM favorites)"

@Dao
interface FavoriteDao {
    @Query(FAVORITE_PRESENT_SQL)
    suspend fun hasEntries(): Boolean

    @Query("""
        SELECT * FROM favorites
        WHERE volumeName = :volume AND sourceVersion = :version AND mediaType = :type
          AND mediaStoreId = :id AND generationAdded = :added
    """)
    suspend fun find(volume: String, version: String, type: String, id: Long, added: Long): FavoriteEntity?

    @Insert
    suspend fun insert(row: FavoriteEntity)

    @Delete
    suspend fun delete(row: FavoriteEntity): Int

    @Insert
    suspend fun insertBatch(rows: List<FavoriteEntity>)

    @Delete
    suspend fun deleteBatch(rows: List<FavoriteEntity>): Int

    @Query("""
        SELECT generationAdded FROM media_items
        WHERE mediaType = :type AND mediaStoreId = :id AND path = :path
          AND sizeBytes = :size AND dateModifiedMs = :modified AND generationAdded > 0
    """)
    suspend fun generation(type: String, id: Long, path: String, size: Long, modified: Long): Long?

    // Start at the unique path index for a small visible window, even with 100k favorites.
    @Query(FAVORITE_VISIBLE_SQL)
    suspend fun visible(volume: String, version: String, paths: List<String>): List<MediaItemSkeleton>

    // For enumeration reverse the join order. The primary key also supplies the seek order.
    @Query(FAVORITE_PAGE_SQL)
    suspend fun page(volume: String, version: String, type: String, afterId: Long, limit: Int): List<MediaItemSkeleton>
}
