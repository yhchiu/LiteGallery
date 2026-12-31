package org.iurl.litegallery

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "saved_searches")
data class SavedSearch(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val definitionVersion: Int,
    val definitionJson: String,
    val showAsAlbum: Boolean = false,
    val rank: Long = 0,
    val updatedAt: Long
) {
    internal fun decode() = SavedSearchCodec.decode(definitionVersion, definitionJson)
}

data class SavedSearchLabel(val id: Long, val name: String)

@Dao
abstract class SavedSearchDao {
    @Query("SELECT id, name FROM saved_searches ORDER BY rank, updatedAt DESC, id DESC")
    abstract suspend fun labels(): List<SavedSearchLabel>

    // Only the open library observes these rows. No join or count against media_items.
    @Query("""
        SELECT * FROM saved_searches WHERE showAsAlbum = 1
        ORDER BY rank, updatedAt DESC, id DESC LIMIT :limit OFFSET :offset
    """)
    abstract fun albums(limit: Int, offset: Int): Flow<List<SavedSearch>>

    @Query("""
        UPDATE saved_searches SET showAsAlbum = :visible, updatedAt = :updated
        WHERE id = :id AND updatedAt = :revision AND showAsAlbum != :visible
    """)
    abstract suspend fun changeVisibility(id: Long, revision: Long, visible: Boolean, updated: Long): Int

    @Query("SELECT * FROM saved_searches WHERE id = :id")
    abstract suspend fun get(id: Long): SavedSearch?

    @Query("SELECT * FROM saved_searches WHERE name = :name COLLATE NOCASE LIMIT 1")
    abstract suspend fun named(name: String): SavedSearch?

    @Insert
    abstract suspend fun insert(row: SavedSearch): Long

    @Update
    abstract suspend fun update(row: SavedSearch): Int

    @Query("DELETE FROM saved_searches WHERE id = :id AND updatedAt = :revision")
    abstract suspend fun delete(id: Long, revision: Long): Int
}

/** Only instantiated on an explicit save or browse. Room serializes the name check with the write. */
internal class SavedSearchStore(private val db: MediaIndexDatabase) {
    private val dao = db.savedSearchDao()

    sealed interface Result {
        data class Saved(val row: SavedSearch) : Result
        data class Conflict(val existing: SavedSearch) : Result
        data object Stale : Result
    }

    suspend fun save(name: String, definition: SavedSearchDefinition, overwrite: SavedSearch? = null): Result {
        val title = clean(name)
        val json = SavedSearchCodec.encode(definition)
        require(SavedSearchCodec.decode(SavedSearchCodec.VERSION, json) == definition)
        return db.withTransaction {
            val existing = dao.named(title)
            if (overwrite == null && existing != null) return@withTransaction Result.Conflict(existing)
            if (overwrite != existing) return@withTransaction Result.Stale
            val row = if (existing == null) {
                val new = SavedSearch(name = title, definitionVersion = SavedSearchCodec.VERSION,
                    definitionJson = json, updatedAt = System.currentTimeMillis())
                new.copy(id = dao.insert(new))
            } else {
                if (existing.decode() == null) return@withTransaction Result.Stale
                existing.copy(name = title, definitionVersion = SavedSearchCodec.VERSION,
                    definitionJson = json, updatedAt = next(existing)).also { check(dao.update(it) == 1) }
            }
            Result.Saved(row)
        }
    }

    suspend fun rename(row: SavedSearch, name: String): Result = db.withTransaction {
        val title = clean(name)
        if (dao.get(row.id) != row) return@withTransaction Result.Stale
        val existing = dao.named(title)
        if (existing != null && existing.id != row.id) return@withTransaction Result.Conflict(existing)
        val renamed = row.copy(name = title, updatedAt = next(row))
        check(dao.update(renamed) == 1)
        Result.Saved(renamed)
    }

    /** A future format can still be unpinned without rewriting its definition. */
    suspend fun setAlbum(row: SavedSearch, visible: Boolean): Boolean {
        if (row.showAsAlbum == visible || (visible && row.decode() == null)) return false
        return dao.changeVisibility(row.id, row.updatedAt, visible, next(row)) == 1
    }

    private fun next(row: SavedSearch): Long {
        check(row.updatedAt < Long.MAX_VALUE)
        return maxOf(System.currentTimeMillis(), row.updatedAt + 1)
    }

    companion object {
        const val NAME_LIMIT = 80
        fun clean(input: String) = input.trim().also {
            require(it.length in 1..NAME_LIMIT && it.none(Char::isISOControl))
        }
    }
}
