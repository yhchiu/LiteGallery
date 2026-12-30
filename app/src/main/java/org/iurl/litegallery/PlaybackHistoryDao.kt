package org.iurl.litegallery

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Upsert

/** Only indexed videos on external_primary are eligible. Never persist a path or URI. */
data class PlaybackVideo(
    val mediaStoreId: Long,
    val sourceVersion: String,
    val generationAdded: Long,
    val dateModifiedMs: Long,
    val sizeBytes: Long
)

@Entity(tableName = "playback_history", primaryKeys = ["mediaStoreId"])
data class PlaybackHistoryEntry(
    @Embedded val video: PlaybackVideo,
    val positionMs: Long,
    val durationMs: Long,
    val lastPlayedAtMs: Long,
    val completed: Boolean
)

data class RecentVideo(
    @Embedded val history: PlaybackHistoryEntry,
    val name: String,
    val path: String
)

@Dao
interface PlaybackHistoryDao {
    @Query("""
        SELECT m.mediaStoreId, s.version AS sourceVersion, m.generationAdded, m.dateModifiedMs, m.sizeBytes
        FROM media_items m JOIN media_sync_state s ON s.volumeName = 'external'
        WHERE m.mediaType = 'video' AND m.mediaStoreId = :id AND m.path = :path
          AND m.sizeBytes = :size AND m.dateModifiedMs = :modified AND m.generationAdded > 0
          AND s.version = :version AND s.generation = :generation
    """)
    suspend fun identify(
        id: Long, path: String, size: Long, modified: Long, version: String, generation: Long
    ): PlaybackVideo?

    @Query("SELECT * FROM playback_history WHERE mediaStoreId = :id")
    suspend fun entry(id: Long): PlaybackHistoryEntry?

    // Start with at most 100 records, then probe the media_items composite primary key.
    @Query("""
        SELECT h.*, m.name, m.path
        FROM playback_history h CROSS JOIN media_items m
        JOIN media_sync_state s ON s.volumeName = 'external'
        WHERE s.version = :version AND s.generation = :generation AND h.sourceVersion = :version
          AND m.mediaType = 'video' AND m.mediaStoreId = h.mediaStoreId
          AND m.generationAdded = h.generationAdded AND m.sizeBytes = h.sizeBytes
          AND m.dateModifiedMs = h.dateModifiedMs
        ORDER BY h.lastPlayedAtMs DESC, h.mediaStoreId DESC LIMIT :limit OFFSET :offset
    """)
    suspend fun recent(version: String, generation: Long, limit: Int, offset: Int): List<RecentVideo>

    @Upsert
    suspend fun save(entry: PlaybackHistoryEntry)

    @Query("""
        DELETE FROM playback_history WHERE mediaStoreId IN (
            SELECT mediaStoreId FROM playback_history
            ORDER BY lastPlayedAtMs DESC, mediaStoreId DESC LIMIT -1 OFFSET 100
        )
    """)
    suspend fun trim()

    @Query("""
        DELETE FROM playback_history WHERE mediaStoreId = :id AND sourceVersion = :version
            AND generationAdded = :added AND dateModifiedMs = :modified AND sizeBytes = :size
    """)
    suspend fun remove(id: Long, version: String, added: Long, modified: Long, size: Long): Int

    @Query("DELETE FROM playback_history")
    suspend fun clearAll()
}
