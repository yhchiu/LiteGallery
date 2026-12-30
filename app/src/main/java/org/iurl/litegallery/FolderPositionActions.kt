package org.iurl.litegallery

import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal const val REMEMBER_POSITIONS = "remember_folder_positions"

/** Main-thread entry points. Only an application context and small drafts survive a screen. */
internal object FolderPositionActions {
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastWrite: Job? = null

    fun store(context: Context): FolderPositionStore {
        val app = context.applicationContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(app)
        return FolderPositionStore(MediaIndexDatabase.getInstance(app),
            { prefs.getBoolean(REMEMBER_POSITIONS, false) }, { LocalMediaAccess.scope(app) })
    }

    // Preserve the order of pause, clear and immediate reopen without blocking first paint.
    private fun enqueue(app: Context, action: suspend () -> Unit) {
        val previous = lastWrite
        lastWrite = writes.launch {
            previous?.join()
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(app, R.string.folder_position_write_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    suspend fun awaitWrites() {
        lastWrite?.join()
    }

    fun save(context: Context, visit: FolderPositionStore.Visit) {
        enqueue(context.applicationContext) { visit.flush() }
    }

    fun confirmClear(context: Context, folder: String? = null) {
        val app = context.applicationContext
        val title = if (folder == null) R.string.folder_positions_clear_all else R.string.folder_position_clear
        val message = if (folder == null) R.string.folder_positions_clear_all_message
            else R.string.folder_position_clear_message
        val dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.folder_positions_confirm) { _, _ ->
                enqueue(app) {
                    val store = store(app)
                    if (folder == null) store.clearAll() else store.clear(folder)
                    Toast.makeText(app, R.string.folder_positions_cleared, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
        ThemeHelper.applyRuntimeCustomColors(dialog)
    }
}
