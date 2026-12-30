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
import kotlinx.coroutines.withContext

internal const val PLAYBACK_MODE = "playback_history_mode"
internal const val PLAYBACK_OFF = "off"
internal const val PLAYBACK_ASK = "ask"
internal const val PLAYBACK_AUTO = "auto"

// Hide history and reject in-flight saves while a confirmed opt-out waits for the writer.
@Volatile private var pendingOptOuts = 0

internal fun playbackMode(context: Context): String {
    if (pendingOptOuts > 0) return PLAYBACK_OFF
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
                val saved = withContext(Dispatchers.IO) {
                    val prefs = PreferenceManager.getDefaultSharedPreferences(app)
                    val ok = prefs.edit().putString(PLAYBACK_MODE, mode).commit()
                    // SharedPreferences changes RAM even if the disk write failed.
                    if (!ok) prefs.edit().putString(PLAYBACK_MODE, PLAYBACK_OFF).commit()
                    ok
                }
                check(saved)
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
                val turnOff = disable != null
                if (turnOff) pendingOptOuts++
                disable?.apply {
                    // Refresh the summary without scheduling an unchecked apply() ahead of commit.
                    val persistent = isPersistent
                    isPersistent = false
                    try {
                        value = PLAYBACK_OFF
                    } finally {
                        isPersistent = persistent
                    }
                }
                enqueue(app) {
                    // Persist the opt-out before clearing. If interrupted now, the next opt-in
                    // must clear first. Even if preferences fail, still attempt to erase rows.
                    try {
                        val saved = !turnOff || withContext(Dispatchers.IO) {
                            PreferenceManager.getDefaultSharedPreferences(app).edit()
                                .putString(PLAYBACK_MODE, PLAYBACK_OFF).commit()
                        }
                        store(app).clearAll()
                        check(saved)
                        Toast.makeText(app, R.string.playback_cleared, Toast.LENGTH_SHORT).show()
                    } finally {
                        if (turnOff) pendingOptOuts--
                    }
                }
            }
            .show()
        ThemeHelper.applyRuntimeCustomColors(dialog)
    }
}
