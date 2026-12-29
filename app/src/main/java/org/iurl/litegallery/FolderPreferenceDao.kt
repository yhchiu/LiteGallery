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

@Dao
abstract class FolderPreferenceDao {
    @Query("SELECT folderKey FROM folder_preferences WHERE pinned = 1")
    abstract suspend fun pinnedKeys(): List<String>

    @Query("SELECT * FROM folder_preferences WHERE folderKey = :key")
    abstract suspend fun preference(key: String): FolderPreference?

    @Upsert
    abstract suspend fun save(preference: FolderPreference)

    @Delete
    protected abstract suspend fun remove(preference: FolderPreference)

    @Transaction
    open suspend fun setPinned(key: String, pinned: Boolean): List<String> {
        val current = preference(key) ?: FolderPreference(key)
        val next = current.copy(pinned = pinned)
        if (next != current) {
            if (next == FolderPreference(key)) remove(current) else save(next)
        }
        return pinnedKeys()
    }
}
