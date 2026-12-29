package org.iurl.litegallery

import android.content.Context
import androidx.preference.PreferenceManager
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

internal const val HOME_HAS_PINS = "home_has_pins"

/** The validated folder path already includes its mount point or concrete MediaStore volume.
 * It is a display key only. A preference can never add a folder to the authorized list.
 */
internal object FolderPins {
    private val changes = Mutex()

    fun eligible(path: String): Boolean {
        if (MediaSourceRegistry.isManaged(path)) return false
        return if (MediaRefResolver.isVirtualFolder(path)) {
            MediaRefResolver.splitFolder(path) != null
        } else {
            path.startsWith('/') && path.length > 1
        }
    }

    // IO only. Share the lock across Activity recreation and concurrent refreshes.
    suspend fun load(context: Context): Set<String> = changes.withLock {
        MediaIndexDatabase.getInstance(context).folderPreferenceDao().pinnedKeys().toHashSet()
    }

    suspend fun set(context: Context, path: String, pinned: Boolean): Set<String> = changes.withLock {
        require(eligible(path))
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        if (pinned && !prefs.getBoolean(HOME_HAS_PINS, false)) {
            // Persist the hint first. An interrupted transaction can leave an extra read, never a skipped pin.
            if (!prefs.edit().putBoolean(HOME_HAS_PINS, true).commit()) {
                prefs.edit().remove(HOME_HAS_PINS).apply()
                throw IOException("Cannot enable folder pins")
            }
        }
        val keys = MediaIndexDatabase.getInstance(context).folderPreferenceDao().setPinned(path, pinned)
        if (keys.isEmpty()) prefs.edit().remove(HOME_HAS_PINS).commit()
        keys.toHashSet()
    }
}
