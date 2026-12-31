package org.iurl.litegallery

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update

enum class MediaChangeAction { RENAME, TRASH, RESTORE, DELETE, PURGE }

/** Unresolved mutations of a favorite or manual album member. No path, Intent or file payload. */
@Entity(tableName = "pending_media_changes")
data class PendingMediaChange(
    @PrimaryKey val operationId: String,
    val action: MediaChangeAction,
    val createdAtMs: Long,
    val requestId: String? = null,
    @Embedded val source: FavoriteIdentity
)

@Dao
interface MediaChangeDao {
    @Insert
    suspend fun insert(row: PendingMediaChange)

    @Update
    suspend fun update(row: FavoriteEntity): Int

    @Query("""
        SELECT * FROM pending_media_changes WHERE volumeName = 'external_primary'
        AND sourceVersion = :version AND mediaType = :type AND mediaStoreId IN (:ids)
    """)
    suspend fun pendingFor(version: String, type: String, ids: List<Long>): List<PendingMediaChange>

    @Query("SELECT * FROM pending_media_changes WHERE operationId = :id")
    suspend fun pending(id: String): PendingMediaChange?

    @Query("SELECT * FROM pending_media_changes WHERE operationId > :after ORDER BY operationId LIMIT 64")
    suspend fun unresolved(after: String): List<PendingMediaChange>

    @Query("UPDATE pending_media_changes SET requestId = :request WHERE operationId = :id AND requestId IS NULL")
    suspend fun attach(id: String, request: String): Int

    @Query("""
        SELECT * FROM pending_media_changes WHERE requestId = :request AND operationId > :after
        ORDER BY operationId LIMIT 64
    """)
    suspend fun awaiting(request: String, after: String): List<PendingMediaChange>

    @Query("DELETE FROM pending_media_changes WHERE operationId = :id")
    suspend fun complete(id: String): Int

    @Query("""
        SELECT * FROM favorites WHERE volumeName = 'external_primary' AND sourceVersion = :version
        AND mediaType = :type AND mediaStoreId IN (:ids)
    """)
    suspend fun candidates(version: String, type: String, ids: List<Long>): List<FavoriteEntity>

    @Query("SELECT folderKey FROM folder_preferences WHERE coverRef = :reference")
    suspend fun covers(reference: String): List<String>

    @Query("""
        SELECT * FROM folder_positions WHERE mediaType = :type AND mediaStoreId = :id
          AND generationAdded = :added
    """)
    suspend fun positions(type: String, id: Long, added: Long): List<FolderPosition>
}
