package org.iurl.litegallery

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SupportSQLiteQuery

@Dao
interface MediaIndexDao {

    @Query("SELECT COUNT(*) FROM media_items")
    suspend fun getMediaCount(): Int

    @Query("SELECT * FROM media_sync_state WHERE volumeName = :volumeName LIMIT 1")
    suspend fun getSyncState(volumeName: String): MediaSyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncState(state: MediaSyncStateEntity)

    @Query("SELECT * FROM folder_index ORDER BY name COLLATE NOCASE ASC")
    suspend fun getFolders(): List<FolderIndexEntity>

    @Query(
        """
        SELECT * FROM media_items
        WHERE folderPath = :folderPath
        ORDER BY dateModifiedMs DESC, name COLLATE NOCASE ASC
        """
    )
    suspend fun getMediaInFolder(folderPath: String): List<MediaIndexEntity>

    @Query("SELECT * FROM folder_index WHERE path = :folderPath")
    suspend fun getFolder(folderPath: String): FolderIndexEntity?

    // Seek from the last row to keep work bounded on later pages.
    // MediaStore's file IDs are unique within the single volume used by this path.
    @Query("""
        SELECT mediaStoreId AS id, path, name, dateModifiedMs AS dateModified,
               sizeBytes AS size, mediaType = 'video' AS isVideo
        FROM media_items
        WHERE folderPath = :folderPath AND dateModifiedMs <= :date
          AND (dateModifiedMs < :date OR mediaStoreId > :afterId)
        ORDER BY dateModifiedMs DESC, mediaStoreId ASC
        LIMIT :limit
    """)
    suspend fun skeletonPage(folderPath: String, date: Long, afterId: Long, limit: Int): List<MediaItemSkeleton>

    @Query("SELECT * FROM media_index_build WHERE id = 1")
    suspend fun getBuild(): MediaIndexBuild?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveBuild(build: MediaIndexBuild)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun stageMedia(rows: List<PendingMedia>)

    @Query("DELETE FROM media_index_build")
    suspend fun clearBuild()

    @Query("DELETE FROM pending_media")
    suspend fun clearPending()

    @Query("SELECT COUNT(*) FROM pending_media")
    suspend fun pendingCount(): Int

    @Query("SELECT * FROM pending_media LIMIT 128")
    suspend fun pendingPreview(): List<PendingMedia>

    @Query("""
        INSERT OR REPLACE INTO media_items (
            mediaType, mediaStoreId, path, folderPath, name, dateModifiedMs, sizeBytes,
            mimeType, durationMs, width, height, generationAdded, generationModified,
            lastSeenScanId, updatedAtMs
        )
        SELECT mediaType, mediaStoreId, path, folderPath, name, dateModifiedMs, sizeBytes,
               mimeType, durationMs, width, height, generationAdded, generationModified,
               lastSeenScanId, updatedAtMs
        FROM pending_media
    """)
    suspend fun publishPending()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMedia(items: List<MediaIndexEntity>)

    @Query("SELECT mediaStoreId FROM media_items WHERE mediaType = :mediaType")
    suspend fun getMediaIdsByType(mediaType: String): List<Long>

    @Query("SELECT DISTINCT folderPath FROM media_items WHERE mediaType = :mediaType AND mediaStoreId IN (:ids)")
    suspend fun getFolderPathsByIds(mediaType: String, ids: List<Long>): List<String>

    @Query("DELETE FROM media_items WHERE mediaType = :mediaType AND mediaStoreId IN (:ids)")
    suspend fun deleteMediaByIds(mediaType: String, ids: List<Long>): Int

    @Query("SELECT folderPath FROM media_items WHERE path = :path LIMIT 1")
    suspend fun getFolderPathByPath(path: String): String?

    @Query("SELECT DISTINCT folderPath FROM media_items WHERE path IN (:paths)")
    suspend fun getFolderPathsByPaths(paths: List<String>): List<String>

    @Query("DELETE FROM media_items")
    suspend fun clearMedia()

    @Query("DELETE FROM folder_index")
    suspend fun clearFolderIndex()

    @Query("DELETE FROM folder_index WHERE path = :folderPath")
    suspend fun deleteFolderIndexByPath(folderPath: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolders(folders: List<FolderIndexEntity>)

    @Query(
        """
        SELECT
            m.folderPath AS path,
            COUNT(*) AS itemCount,
            SUM(CASE WHEN m.mediaType = 'image' THEN 1 ELSE 0 END) AS imageCount,
            SUM(CASE WHEN m.mediaType = 'video' THEN 1 ELSE 0 END) AS videoCount,
            SUM(CASE WHEN m.sizeBytes > 0 THEN m.sizeBytes ELSE 0 END) AS totalSizeBytes,
            MAX(m.dateModifiedMs) AS latestDateModifiedMs,
            (
                SELECT latest.path
                FROM media_items AS latest
                WHERE latest.folderPath = m.folderPath
                ORDER BY latest.dateModifiedMs DESC, latest.name COLLATE NOCASE ASC
                LIMIT 1
            ) AS thumbnail
        FROM media_items AS m
        GROUP BY m.folderPath
        """
    )
    suspend fun getFolderAggregates(): List<FolderAggregateRow>

    @Query(
        """
        SELECT
            m.folderPath AS path,
            COUNT(*) AS itemCount,
            SUM(CASE WHEN m.mediaType = 'image' THEN 1 ELSE 0 END) AS imageCount,
            SUM(CASE WHEN m.mediaType = 'video' THEN 1 ELSE 0 END) AS videoCount,
            SUM(CASE WHEN m.sizeBytes > 0 THEN m.sizeBytes ELSE 0 END) AS totalSizeBytes,
            MAX(m.dateModifiedMs) AS latestDateModifiedMs,
            (
                SELECT latest.path
                FROM media_items AS latest
                WHERE latest.folderPath = m.folderPath
                ORDER BY latest.dateModifiedMs DESC, latest.name COLLATE NOCASE ASC
                LIMIT 1
            ) AS thumbnail
        FROM media_items AS m
        WHERE m.folderPath = :folderPath
        GROUP BY m.folderPath
        """
    )
    suspend fun getFolderAggregateForFolder(folderPath: String): FolderAggregateRow?

    @Query("DELETE FROM media_items WHERE path = :path")
    suspend fun deleteMediaByPath(path: String): Int

    @Query(
        """
        UPDATE media_items SET
            name = :name,
            path = :newPath,
            folderPath = :folderPath,
            dateModifiedMs = :dateModifiedMs,
            sizeBytes = :sizeBytes,
            mimeType = :mimeType,
            durationMs = :durationMs,
            width = :width,
            height = :height,
            updatedAtMs = :updatedAtMs
        WHERE path = :oldPath
        """
    )
    suspend fun updateMediaByPath(
        oldPath: String,
        newPath: String,
        folderPath: String,
        name: String,
        dateModifiedMs: Long,
        sizeBytes: Long,
        mimeType: String,
        durationMs: Long,
        width: Int,
        height: Int,
        updatedAtMs: Long
    ): Int

    @Query(
        """
        UPDATE media_items SET
            sizeBytes = CASE WHEN :sizeBytes > 0 THEN :sizeBytes ELSE sizeBytes END,
            width = CASE WHEN :width > 0 THEN :width ELSE width END,
            height = CASE WHEN :height > 0 THEN :height ELSE height END,
            durationMs = CASE WHEN :durationMs > 0 THEN :durationMs ELSE durationMs END,
            updatedAtMs = :updatedAtMs
        WHERE path = :path
        """
    )
    suspend fun updateMetadataByPath(
        path: String,
        sizeBytes: Long,
        width: Int,
        height: Int,
        durationMs: Long,
        updatedAtMs: Long
    ): Int

    @Query("SELECT * FROM media_items WHERE path IN (:paths)")
    suspend fun findByPaths(paths: List<String>): List<MediaIndexEntity>

    @Query("SELECT * FROM media_items WHERE mediaStoreId = :id LIMIT 1")
    suspend fun findById(id: Long): MediaIndexEntity?

    @Query("""
        SELECT * FROM media_items
        WHERE (:nameLikePattern IS NULL OR name LIKE :nameLikePattern ESCAPE '\' COLLATE NOCASE)
            AND (:mediaType IS NULL OR mediaType = :mediaType)
            AND (:dateStartMs IS NULL OR dateModifiedMs >= :dateStartMs)
            AND (:dateEndMs IS NULL OR dateModifiedMs < :dateEndMs)
            AND (:sizeMinBytes IS NULL OR (sizeBytes > 0 AND sizeBytes >= :sizeMinBytes))
            AND (:sizeMaxBytes IS NULL OR (sizeBytes > 0 AND sizeBytes <= :sizeMaxBytes))
        ORDER BY dateModifiedMs DESC, name COLLATE NOCASE ASC
        LIMIT :limit
    """)
    suspend fun searchMedia(
        nameLikePattern: String?,
        mediaType: String?,
        dateStartMs: Long?,
        dateEndMs: Long?,
        sizeMinBytes: Long?,
        sizeMaxBytes: Long?,
        limit: Int
    ): List<MediaIndexEntity>

    @RawQuery
    suspend fun matchingMediaIds(query: SupportSQLiteQuery): List<Long>

    @RawQuery
    suspend fun searchMediaWindow(query: SupportSQLiteQuery): List<MediaItemSkeleton>

    @Query("""
        SELECT * FROM media_items 
        WHERE folderPath = :folderPath 
        ORDER BY dateModifiedMs DESC, name COLLATE NOCASE ASC 
        LIMIT :limit OFFSET :offset
    """)
    suspend fun loadWindow(folderPath: String, offset: Int, limit: Int): List<MediaIndexEntity>

    @Query("""
        SELECT COUNT(*) FROM media_items 
        WHERE folderPath = :folderPath AND (
            dateModifiedMs > (SELECT dateModifiedMs FROM media_items WHERE path = :targetPath)
            OR (dateModifiedMs = (SELECT dateModifiedMs FROM media_items WHERE path = :targetPath) 
                AND name COLLATE NOCASE < (SELECT name FROM media_items WHERE path = :targetPath))
        )
    """)
    suspend fun findIndexOfPath(folderPath: String, targetPath: String): Int
}
