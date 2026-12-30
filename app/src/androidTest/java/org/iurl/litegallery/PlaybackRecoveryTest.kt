package org.iurl.litegallery

import android.database.sqlite.SQLiteFullException
import android.os.SystemClock
import android.util.Log
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Test
import java.util.concurrent.Callable

/** Opt-in synthetic emulator. Run full, recover, interrupt and restart in that order. */
class PlaybackRecoveryTest : PlaybackFixture() {
    private val store by lazy { PlaybackHistoryActions.store(context) }

    private fun session(): PlaybackHistoryActions.Session {
        val visit = checkNotNull(store.open(videos.first()))
        return PlaybackHistoryActions.Session(visit, CompletableDeferred(runBlocking { visit.load() }))
    }

    private fun save(session: PlaybackHistoryActions.Session, ms: Long) {
        runBlocking {
            withContext(Dispatchers.Main) {
                PlaybackHistoryActions.save(context, session, PlaybackProgress(ms, 30_000, false))
            }
        }
        flush()
    }

    private fun setting(mode: String) {
        ActivityScenario.launch(SettingsActivity::class.java).use { screen ->
            lateinit var preference: ListPreference
            screen.onActivity { host ->
                fun fragment() = host.supportFragmentManager.findFragmentById(R.id.settings_container)
                    as PreferenceFragmentCompat
                fragment().findPreference<Preference>("screen_video")!!.performClick()
                host.supportFragmentManager.executePendingTransactions()
                preference = checkNotNull(fragment().findPreference(PLAYBACK_MODE))
                check(!preference.callChangeListener(mode))
            }
            if (mode == PLAYBACK_OFF) {
                onView(withText(R.string.playback_clear_action)).inRoot(isDialog()).perform(click())
            }
            flush()
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (true) {
                var enabled = false
                screen.onActivity { enabled = preference.isEnabled }
                if (enabled) return
                check(SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(25)
            }
        }
    }

    /** Bound TEMP to its current size. Trigger a real SQLITE_FULL in the same transaction
     * as each history mutation, without filling the AVD or resizing the main database. */
    private fun full() {
        check(playbackMode(context) == PLAYBACK_OFF && entry(0) == null && entry(1) == null)
        setting(PLAYBACK_AUTO)
        val session = session()
        save(session, 6_000)
        val original = checkNotNull(entry(0))
        check(original.positionMs == 6_000L)
        val writer = db.openHelper.writableDatabase
        fun pragma(statement: String) = db.runInTransaction(Callable {
            writer.query("PRAGMA temp.$statement").use { cursor ->
                check(cursor.moveToFirst())
                cursor.getLong(0)
            }
        })
        val ops = listOf("INSERT", "UPDATE", "DELETE")
        val limit = pragma("max_page_count")
        writer.execSQL("CREATE TEMP TABLE full_sink (payload BLOB)")
        val fill = "INSERT INTO full_sink VALUES (zeroblob(1048576))"
        try {
            for (op in ops) {
                writer.execSQL("CREATE TEMP TRIGGER fill_$op AFTER $op ON main.playback_history " +
                    "BEGIN $fill; END")
            }
            val pages = pragma("page_count")
            check(pragma("max_page_count=$pages") == pages)
            try {
                writer.execSQL(fill)
                error("SQLite quota did not take effect")
            } catch (_: SQLiteFullException) {
                Log.i("PlaybackRecovery", "SQLITE_FULL confirmed at TEMP pages=$pages")
            }
            save(session, 11_000)
            check(entry(0) == original)
            setting(PLAYBACK_OFF)
            check(playbackMode(context) == PLAYBACK_OFF && entry(0) == original)
            setting(PLAYBACK_AUTO)
            check(playbackMode(context) == PLAYBACK_OFF && entry(0) == original)
            check(store.pageBlocking() == null)
        } finally {
            pragma("max_page_count=$limit")
            for (op in ops) writer.execSQL("DROP TRIGGER IF EXISTS temp.fill_$op")
            writer.execSQL("DROP TABLE temp.full_sink")
        }
    }

    private fun PlaybackHistoryStore.pageBlocking() = runBlocking { page(0) }

    private fun recover() {
        check(playbackMode(context) == PLAYBACK_OFF && entry(0)?.positionMs == 6_000L)
        check(store.pageBlocking() == null)
        setting(PLAYBACK_AUTO)
        check(playbackMode(context) == PLAYBACK_AUTO && entry(0) == null)
        save(session(), 7_000)
        check(entry(0)?.positionMs == 7_000L)
    }

    private fun interrupt() {
        check(playbackMode(context) == PLAYBACK_AUTO && entry(0)?.positionMs == 7_000L)
        val pending = session()
        runBlocking {
            db.withTransaction {
                check(pending.visit.save(PlaybackProgress(14_000, 30_000, false), 123))
                check(db.playbackHistoryDao().entry(videos.first().id)?.positionMs == 14_000L)
                Log.i("PlaybackRecovery", "UNCOMMITTED_14000")
                SystemClock.sleep(30_000)
                error("Expected the host to stop this disposable test process")
            }
        }
    }

    private fun restart() {
        check(playbackMode(context) == PLAYBACK_AUTO && entry(0)?.positionMs == 7_000L)
        viewer().use { screen ->
            screen.await("committed position") { _, player -> !player.playWhenReady && player.currentPosition == 7_000L }
        }
        save(session(), 9_000)
        check(entry(0)?.positionMs == 9_000L)
        setting(PLAYBACK_OFF)
        check(playbackMode(context) == PLAYBACK_OFF && entry(0) == null && entry(1) == null)
    }

    @Test fun verify() {
        val phase = InstrumentationRegistry.getArguments().getString("playbackRecovery")
        withVideos(phase in listOf("full", "recover", "interrupt", "restart")) {
            when (phase) {
                "full" -> full()
                "recover" -> recover()
                "interrupt" -> interrupt()
                "restart" -> restart()
            }
        }
    }
}
