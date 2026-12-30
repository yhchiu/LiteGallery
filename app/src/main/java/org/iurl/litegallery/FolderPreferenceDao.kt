package org.iurl.litegallery

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/** Only customized local folders have a row. No foreign key to the rebuildable index. */
@Entity(tableName = "folder_preferences")
data class FolderPreference(
    @PrimaryKey val folderKey: String,
    val pinned: Boolean = false,
    val hidden: Boolean = false,
    val customRank: Long? = null,
    val coverRef: String? = null
)

data class HomeFolderChoice(
    val folderKey: String,
    val pinned: Boolean,
    val hidden: Boolean,
    val customRank: Long? = null
)

data class FolderRankChange(val key: String, val pinned: Boolean, val previous: Long?, val rank: Long)

@Dao
abstract class FolderPreferenceDao {
    @Query("SELECT folderKey, pinned, hidden, NULL AS customRank FROM folder_preferences WHERE pinned = 1 OR hidden = 1")
    abstract suspend fun homeChoices(): List<HomeFolderChoice>

    @Query("""
        SELECT folderKey, pinned, hidden, customRank FROM folder_preferences
        WHERE pinned = 1 OR hidden = 1 OR customRank IS NOT NULL
    """)
    abstract suspend fun orderedChoices(): List<HomeFolderChoice>

    suspend fun choices(custom: Boolean) = if (custom) orderedChoices() else homeChoices()

    @Query("SELECT * FROM folder_preferences WHERE folderKey = :key")
    abstract suspend fun preference(key: String): FolderPreference?

    @Upsert
    abstract suspend fun save(preference: FolderPreference)

    @Query("SELECT * FROM folder_preferences WHERE folderKey IN (:keys)")
    abstract suspend fun preferences(keys: List<String>): List<FolderPreference>

    @Upsert
    protected abstract suspend fun saveAll(rows: List<FolderPreference>)

    // Fetch only edited keys, with room under the bind limit on older Android versions.
    // Check the draft against the latest committed rows before changing just the rank.
    @Transaction
    open suspend fun saveRanks(changes: List<FolderRankChange>): List<HomeFolderChoice> {
        for (batch in changes.chunked(500)) {
            val current = preferences(batch.map { it.key }).associateBy { it.folderKey }
            saveAll(batch.map { edit ->
                val row = current[edit.key] ?: FolderPreference(edit.key)
                check(!row.hidden && row.pinned == edit.pinned && row.customRank == edit.previous)
                row.copy(customRank = edit.rank)
            })
        }
        return orderedChoices()
    }

    @Delete
    protected abstract suspend fun remove(preference: FolderPreference)

    // Re-read inside the transaction so a concurrent pin, hide or reorder is never overwritten.
    @Transaction
    open suspend fun changeCover(key: String, expected: String?, replacement: String?): Boolean {
        val row = preference(key) ?: FolderPreference(key)
        if (row.coverRef != expected || (row.hidden && replacement != null)) return false
        if (expected != replacement) {
            val next = row.copy(coverRef = replacement)
            if (next == FolderPreference(key)) remove(row) else save(next)
        }
        return true
    }

    @Transaction
    open suspend fun change(
        key: String,
        pinned: Boolean? = null,
        hidden: Boolean? = null,
        custom: Boolean = false
    ): List<HomeFolderChoice> {
        val current = preference(key) ?: FolderPreference(key)
        val next = current.copy(pinned = pinned ?: current.pinned, hidden = hidden ?: current.hidden)
        if (next != current) {
            if (next == FolderPreference(key)) remove(current) else save(next)
        }
        return choices(custom)
    }

    @Query("DELETE FROM folder_preferences WHERE hidden = 1 AND pinned = 0 AND customRank IS NULL AND coverRef IS NULL")
    protected abstract suspend fun deleteHiddenOnly()

    @Query("UPDATE folder_preferences SET hidden = 0 WHERE hidden = 1")
    protected abstract suspend fun clearHidden()

    @Transaction
    open suspend fun resetHidden(custom: Boolean = false): List<HomeFolderChoice> {
        deleteHiddenOnly()
        clearHidden()
        return choices(custom)
    }
}
