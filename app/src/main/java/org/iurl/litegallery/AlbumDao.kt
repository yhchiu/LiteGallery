package org.iurl.litegallery

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

internal const val ALBUM_PAGE_SQL = "SELECT " + SKELETON +
    " FROM virtual_album_members f CROSS JOIN media_items m WHERE f.albumId = :albumId " +
    "AND f.mediaType = :type AND f.mediaStoreId > :afterId AND " + VISIBLE + " ORDER BY f.mediaStoreId LIMIT :limit"

@Dao
interface AlbumDao {
    @Query("""
        SELECT id, name, updatedAt, rank, 1 AS manual, NULL AS definitionVersion, NULL AS definitionJson
        FROM virtual_albums
        UNION ALL
        SELECT id, name, updatedAt, rank, 0 AS manual, definitionVersion, definitionJson
        FROM saved_searches WHERE :shortcuts AND showAsAlbum = 1
        ORDER BY rank, updatedAt DESC, manual DESC, id DESC LIMIT :limit OFFSET :offset
    """)
    fun library(limit: Int, offset: Int, shortcuts: Boolean = AlbumFeatures.SMART_SHORTCUTS): Flow<List<AlbumListing>>

    @Query("SELECT EXISTS(SELECT 1 FROM virtual_albums)")
    suspend fun hasAlbums(): Boolean

    @Query("SELECT * FROM virtual_albums ORDER BY name COLLATE NOCASE, id LIMIT :limit OFFSET :offset")
    suspend fun choices(limit: Int, offset: Int): List<VirtualAlbum>

    @Query("SELECT * FROM virtual_albums WHERE id = :id")
    suspend fun get(id: Long): VirtualAlbum?

    @Query("SELECT * FROM virtual_albums WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun named(name: String): VirtualAlbum?

    @Insert suspend fun insert(row: VirtualAlbum): Long
    @Update suspend fun update(row: VirtualAlbum): Int
    @Delete suspend fun delete(row: VirtualAlbum): Int

    @Query("DELETE FROM virtual_album_members WHERE albumId = :id")
    suspend fun clear(id: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM virtual_album_members WHERE albumId = :id)")
    suspend fun hasMembers(id: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM virtual_album_members WHERE albumId = :id AND state = 'pending')")
    suspend fun hasPending(id: Long): Boolean

    @Insert suspend fun add(rows: List<AlbumMember>)
    @Update suspend fun updateMembers(rows: List<AlbumMember>): Int
    @Delete suspend fun remove(rows: List<AlbumMember>): Int

    @Query(ALBUM_PAGE_SQL)
    suspend fun page(albumId: Long, volume: String, version: String, type: String, afterId: Long, limit: Int): List<MediaItemSkeleton>

    @Query("""
        SELECT * FROM virtual_album_members WHERE albumId = :albumId AND volumeName = 'external_primary'
        AND sourceVersion = :version AND mediaType = :type AND mediaStoreId IN (:ids)
    """)
    suspend fun candidates(albumId: Long, version: String, type: String, ids: List<Long>): List<AlbumMember>

    // Probe each album's composite primary key for a bounded file operation. No reverse media index.
    @Query("""
        SELECT * FROM virtual_album_members WHERE albumId IN (SELECT id FROM virtual_albums)
        AND volumeName = 'external_primary' AND sourceVersion = :version
        AND mediaType = :type AND mediaStoreId IN (:ids)
    """)
    suspend fun memberships(version: String, type: String, ids: List<Long>): List<AlbumMember>
}
