package org.iurl.litegallery

import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

internal const val PLAYBACK_MODE = "playback_history_mode"
internal const val PLAYBACK_OFF = "off"
internal const val PLAYBACK_ASK = "ask"
internal const val PLAYBACK_AUTO = "auto"

internal fun playbackMode(context: Context): String {
    val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    return when (prefs.getString(PLAYBACK_MODE, null)) {
        PLAYBACK_ASK -> PLAYBACK_ASK
        PLAYBACK_AUTO -> PLAYBACK_AUTO
        else -> PLAYBACK_OFF
    }
}

/** Main-thread entry points. Writes outlive the viewer, but hold no Activity, player or view. */
internal object PlaybackHistoryActions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastWrite: Job? = null

    internal fun store(app: Context): PlaybackHistoryStore {
        val db = MediaIndexDatabase.getInstance(app)
        val index = MediaIndexRepository(app, db)
        return PlaybackHistoryStore(db, { playbackMode(app) != PLAYBACK_OFF }, index::readMediaStoreCheckpoint)
    }

    class Session(
        val visit: PlaybackHistoryStore.Visit,
        val loaded: Deferred<PlaybackProgress?>
    )

    fun open(context: Context, item: MediaItem): Session? {
        val visit = store(context.applicationContext).open(item) ?: return null
        val previous = lastWrite
        val loaded = scope.async {
            previous?.join()
            try {
                visit.load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // History is optional. A failed lookup cannot enable writes for this visit.
            }
        }
        return Session(visit, loaded)
    }

    private fun enqueue(app: Context, action: suspend () -> Unit) {
        val previous = lastWrite
        lastWrite = scope.launch {
            previous?.join()
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(app, R.string.playback_history_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun save(context: Context, session: Session, progress: PlaybackProgress) {
        val atMs = System.currentTimeMillis()
        enqueue(context.applicationContext) {
            session.loaded.await()
            session.visit.save(progress, atMs)
        }
    }

    suspend fun awaitWrites() {
        lastWrite?.join()
    }

    /** A process death or disk error may have interrupted the previous disable-and-clear. */
    fun enable(owner: LifecycleOwner, preference: ListPreference, mode: String) {
        val app = preference.context.applicationContext
        preference.isEnabled = false
        owner.lifecycleScope.launch {
            try {
                awaitWrites()
                store(app).clearAll()
                preference.value = mode
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(app, R.string.playback_history_failed, Toast.LENGTH_LONG).show()
            } finally {
                preference.isEnabled = true
            }
        }
    }

    fun remove(context: Context, video: PlaybackVideo) {
        val app = context.applicationContext
        enqueue(app) { store(app).remove(video) }
    }

    fun confirmClear(context: Context, disable: ListPreference? = null) {
        val app = context.applicationContext
        val dialog = AlertDialog.Builder(context)
            .setTitle(if (disable == null) R.string.playback_clear else R.string.playback_disable)
            .setMessage(R.string.playback_clear_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.playback_clear_action) { _, _ ->
                disable?.value = PLAYBACK_OFF
                enqueue(app) {
                    store(app).clearAll()
                    Toast.makeText(app, R.string.playback_cleared, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
        ThemeHelper.applyRuntimeCustomColors(dialog)
    }
}
