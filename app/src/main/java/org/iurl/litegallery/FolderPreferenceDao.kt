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

data class HomeFolderChoice(val folderKey: String, val pinned: Boolean, val hidden: Boolean)

@Dao
abstract class FolderPreferenceDao {
    @Query("SELECT folderKey, pinned, hidden FROM folder_preferences WHERE pinned = 1 OR hidden = 1")
    abstract suspend fun homeChoices(): List<HomeFolderChoice>

    @Query("SELECT * FROM folder_preferences WHERE folderKey = :key")
    abstract suspend fun preference(key: String): FolderPreference?

    @Upsert
    abstract suspend fun save(preference: FolderPreference)

    @Delete
    protected abstract suspend fun remove(preference: FolderPreference)

    @Transaction
    open suspend fun change(key: String, pinned: Boolean? = null, hidden: Boolean? = null): List<HomeFolderChoice> {
        val current = preference(key) ?: FolderPreference(key)
        val next = current.copy(pinned = pinned ?: current.pinned, hidden = hidden ?: current.hidden)
        if (next != current) {
            if (next == FolderPreference(key)) remove(current) else save(next)
        }
        return homeChoices()
    }

    @Query("DELETE FROM folder_preferences WHERE hidden = 1 AND pinned = 0 AND customRank IS NULL AND coverRef IS NULL")
    protected abstract suspend fun deleteHiddenOnly()

    @Query("UPDATE folder_preferences SET hidden = 0 WHERE hidden = 1")
    protected abstract suspend fun clearHidden()

    @Transaction
    open suspend fun resetHidden(): List<HomeFolderChoice> {
        deleteHiddenOnly()
        clearHidden()
        return homeChoices()
    }
}
