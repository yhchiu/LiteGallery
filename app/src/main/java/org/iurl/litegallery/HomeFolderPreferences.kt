package org.iurl.litegallery

import android.content.Context
import androidx.preference.PreferenceManager
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

internal const val HOME_HAS_PINS = "home_has_pins"

internal const val HOME_HAS_HIDDEN = "home_has_hidden"

internal sealed interface FolderEdit {
    data class Pin(val path: String, val pinned: Boolean) : FolderEdit
    data class Hide(val path: String, val hidden: Boolean) : FolderEdit
    object ResetHidden : FolderEdit
}

internal data class HomeFolderRules(
    val pinned: Set<String> = emptySet(),
    val hidden: Set<String> = emptySet(),
    val hiddenUnavailable: Boolean = false,
    val ranks: Map<String, Long> = emptyMap()
) {
    fun visible(folders: List<MediaFolder>): List<MediaFolder> = when {
        hiddenUnavailable -> folders.filter { MediaSourceRegistry.isManaged(it.path) }
        hidden.isEmpty() -> folders
        else -> folders.filterNot { it.path in hidden && HomeFolderPreferences.eligible(it.path) }
    }

    // Never list a stored key unless the current grant and mounted volumes still supply it.
    fun restorable(folders: List<MediaFolder>): List<MediaFolder> = folders.filter {
        !it.indexing && it.path in hidden && HomeFolderPreferences.eligible(it.path)
    }

    companion object {
        val EMPTY = HomeFolderRules()

        fun from(rows: List<HomeFolderChoice>): HomeFolderRules {
            if (rows.isEmpty()) return EMPTY
            val pinned = HashSet<String>()
            val hidden = HashSet<String>()
            var ranks: HashMap<String, Long>? = null
            for (row in rows) {
                if (row.pinned) pinned.add(row.folderKey)
                if (row.hidden) hidden.add(row.folderKey)
                if (row.customRank != null) {
                    if (ranks == null) ranks = HashMap()
                    ranks[row.folderKey] = row.customRank
                }
            }
            return HomeFolderRules(pinned, hidden, ranks = ranks.orEmpty())
        }
    }
}

/** The validated folder path already includes its mount point or concrete MediaStore volume.
 * It is a display key only. A preference can never add a folder to the authorized list.
 */
internal object HomeFolderPreferences {
    private val changes = Mutex()

    fun eligible(path: String): Boolean {
        if (MediaSourceRegistry.isManaged(path)) return false
        return if (MediaRefResolver.isVirtualFolder(path)) {
            MediaRefResolver.splitFolder(path) != null
        } else {
            path.startsWith('/') && path.length > 1
        }
    }

    fun needsRead(context: Context): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        // During recreation a writer could still be committing the very first hint.
        return changes.isLocked || prefs.getBoolean(HOME_HAS_PINS, false) || prefs.getBoolean(HOME_HAS_HIDDEN, false)
    }

    // IO only. Share the lock across Activity recreation and concurrent refreshes.
    suspend fun load(context: Context, custom: Boolean = false): HomeFolderRules = changes.withLock {
        HomeFolderRules.from(MediaIndexDatabase.getInstance(context).folderPreferenceDao().choices(custom))
    }

    suspend fun saveOrder(context: Context, draft: FolderOrderDraft): HomeFolderRules = changes.withLock {
        val updates = draft.changes()
        if (updates.isEmpty()) return@withLock draft.rules
        val dao = MediaIndexDatabase.getInstance(context).folderPreferenceDao()
        HomeFolderRules.from(dao.saveRanks(updates))
    }

    suspend fun save(context: Context, edit: FolderEdit, custom: Boolean = false): HomeFolderRules = changes.withLock {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val dao = MediaIndexDatabase.getInstance(context).folderPreferenceDao()
        fun enable(key: String) {
            // Persist the hint before Room can commit a rule. A crash can leave one extra read.
            if (!prefs.getBoolean(key, false) && !prefs.edit().putBoolean(key, true).commit()) {
                prefs.edit().remove(key).apply()
                throw IOException("Cannot enable home folder preferences")
            }
        }
        val rows = when (edit) {
            is FolderEdit.Pin -> {
                require(eligible(edit.path))
                if (edit.pinned) enable(HOME_HAS_PINS)
                dao.change(edit.path, pinned = edit.pinned, custom = custom)
            }
            is FolderEdit.Hide -> {
                require(eligible(edit.path))
                if (edit.hidden) enable(HOME_HAS_HIDDEN)
                dao.change(edit.path, hidden = edit.hidden, custom = custom)
            }
            FolderEdit.ResetHidden -> dao.resetHidden(custom)
        }
        val rules = HomeFolderRules.from(rows)
        if (rules.pinned.isEmpty() && prefs.contains(HOME_HAS_PINS)) prefs.edit().remove(HOME_HAS_PINS).commit()
        if (rules.hidden.isEmpty() && prefs.contains(HOME_HAS_HIDDEN)) prefs.edit().remove(HOME_HAS_HIDDEN).commit()
        rules
    }
}
