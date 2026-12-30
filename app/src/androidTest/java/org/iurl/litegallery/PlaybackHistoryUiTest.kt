package org.iurl.litegallery

import android.app.Activity
import android.content.ContentUris
import android.os.Build
import android.os.Debug
import android.util.Log
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.widget.TextView
import androidx.media3.common.Player
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference

/** Opt in only on a disposable emulator with an empty playback table and 21 indexed test videos. */
class PlaybackHistoryUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = "/storage/emulated/0/Movies/LitePlaybackPages"

    private fun await(label: String, action: (Activity) -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < until) {
            var done = false
            instrumentation.runOnMainSync {
                val screen = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED).singleOrNull()
                if (screen != null) done = action(screen)
            }
            if (done) return
            SystemClock.sleep(50)
        }
        error("Timeout waiting for $label")
    }

    private fun row(name: String, count: Int, action: (Activity, View) -> Unit) {
        await("page with $name") { host ->
            if (host !is PlaybackHistoryActivity) return@await false
            val list = host.findViewById<RecyclerView>(R.id.historyItems)
            if (!list.isShown || list.adapter?.itemCount != count) return@await false
            val item = list.findViewHolderForAdapterPosition(0)?.itemView ?: return@await false
            if (item.findViewById<TextView>(R.id.videoName).text != name) return@await false
            action(host, item)
            true
        }
    }

    private fun message(id: Int, action: (Activity) -> Unit) {
        await("status $id") { host ->
            if (host !is PlaybackHistoryActivity) return@await false
            val message = host.findViewById<TextView>(R.id.status)
            if (!message.isShown || message.text != host.getString(id)) return@await false
            check(host.findViewById<RecyclerView>(R.id.historyItems).adapter == null)
            action(host)
            true
        }
    }

    @Test
    fun restricted() {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT >= 30 &&
            InstrumentationRegistry.getArguments().getString("playbackCase") == "restricted")
        check(LocalMediaAccess.scope(context).mustRefresh)
        check(playbackMode(context) == PLAYBACK_AUTO)
        ActivityScenario.launch(PlaybackHistoryActivity::class.java).use {
            message(R.string.playback_history_unavailable) { host ->
                check(host.findViewById<View>(R.id.clearHistory).isShown)
                check(!host.findViewById<View>(R.id.pages).isShown)
            }
        }
    }

    private fun openSettingsHistory(host: Activity) {
        check(host is SettingsActivity)
        val settings = host.supportFragmentManager.findFragmentById(R.id.settings_container)
            as PreferenceFragmentCompat
        settings.findPreference<Preference>("view_playback_history")!!.performClick()
    }

    /** Optional steady-state comparison. Only weak references to closed screens survive a visit. */
    private fun repeatVisits(first: MediaItem, count: Int) {
        val queue = ReferenceQueue<Activity>()
        val closed = mutableListOf<WeakReference<Activity>>()
        val collected = mutableSetOf<java.lang.ref.Reference<out Activity>>()
        // Calling WeakReference.get() here can itself pin the last Activity on the
        // instrumentation thread stack until the next collection.
        fun notCollected(): List<Int> {
            while (true) collected.add(queue.poll() ?: break)
            return closed.indices.filter { closed[it] !in collected }
        }
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        for (i in -1..count) {
            val frames = PlaybackViewerPerformanceTest.Frames(6_000L)
            var tap = 0L
            instrumentation.runOnMainSync { monitor.addLifecycleCallback(frames.lifecycle) }
            try {
                row(first.name, 20) { _, item ->
                    tap = SystemClock.elapsedRealtime()
                    check(item.performClick())
                }
                if (!frames.ready.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    var detail = ""
                    instrumentation.runOnMainSync { detail = frames.detail() }
                    error("Visit $i did not reach the saved position. $detail")
                }
                await("finish viewer") { host ->
                    if (host !is MediaViewerActivity) return@await false
                    frames.detach()
                    closed.add(WeakReference(host, queue))
                    host.finish()
                    true
                }
            } finally {
                instrumentation.runOnMainSync { monitor.removeLifecycleCallback(frames.lifecycle) }
            }
            row(first.name, 20) { host, _ ->
                closed.add(WeakReference(host, queue))
                host.finish()
            }
            await("video settings") { it is SettingsActivity }
            Log.i("HistoryVisits", "i=$i verifyMs=${frames.start - tap} firstMs=${frames.firstMs} targetMs=${frames.targetMs}")
            if (i >= 0 && (i % 5 == 0 || i == count)) {
                instrumentation.waitForIdleSync()
                Runtime.getRuntime().gc()
                System.runFinalization()
                SystemClock.sleep(300)
                Runtime.getRuntime().gc()
                val info = Debug.MemoryInfo()
                Debug.getMemoryInfo(info)
                val runtime = Runtime.getRuntime()
                val heap = (runtime.totalMemory() - runtime.freeMemory()) / 1024
                val live = notCollected()
                Log.i("HistoryVisits", "i=$i javaKiB=$heap nativeKiB=${Debug.getNativeHeapAllocatedSize() / 1024} " +
                    "pssKiB=${info.totalPss} live=${live.size} indices=$live latest=${closed.lastIndex}")
                if (i == count && live.isNotEmpty()) {
                    SystemClock.sleep(2_000)
                    instrumentation.waitForIdleSync()
                    Runtime.getRuntime().gc()
                    System.runFinalization()
                    SystemClock.sleep(300)
                    Runtime.getRuntime().gc()
                    val retained = notCollected()
                    Log.i("HistoryVisits", "afterIdle=${retained.size} indices=$retained latest=${closed.lastIndex}")
                }
            }
            await("open history") { host ->
                if (host !is SettingsActivity) return@await false
                openSettingsHistory(host)
                true
            }
        }
    }

    @Test
    fun manage() {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT >= 30 &&
            InstrumentationRegistry.getArguments().getString("playbackCase") == "manage")
        val db = MediaIndexDatabase.getInstance(context)
        fun count() = db.openHelper.readableDatabase.query("SELECT count(*) FROM playback_history").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        val videos = runBlocking { MediaIndexRepository(context, db).getMediaInFolder(folder) }.sortedBy { it.id }
        check(count() == 0 && videos.size == 21 && videos.all { it.isVideo && it.duration == 30_000L })
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val before = prefs.getString(PLAYBACK_MODE, null)
        val first = videos.last()
        val last = videos.first()
        try {
            check(prefs.edit().putString(PLAYBACK_MODE, PLAYBACK_AUTO).commit())
            runBlocking {
                val store = PlaybackHistoryActions.store(context)
                for ((i, video) in videos.withIndex()) {
                    val session = checkNotNull(store.open(video))
                    session.load()
                    val end = video == last
                    val progress = PlaybackProgress(if (end) 30_000 else 6_000, 30_000, end)
                    check(session.save(progress, 1_700_000_000_000L + i))
                }
            }
            ActivityScenario.launch(SettingsActivity::class.java).use { screen ->
                screen.onActivity { host ->
                    fun settings() = host.supportFragmentManager.findFragmentById(R.id.settings_container)
                        as PreferenceFragmentCompat
                    settings().findPreference<Preference>("screen_video")!!.performClick()
                    host.supportFragmentManager.executePendingTransactions()
                    openSettingsHistory(host)
                }
                InstrumentationRegistry.getArguments().getString("historyVisits")?.toInt()?.let {
                    repeatVisits(first, it.coerceIn(5, 50))
                }
                row(first.name, 20) { host, _ ->
                    check(!host.findViewById<View>(R.id.previousPage).isEnabled)
                    check(host.findViewById<View>(R.id.nextPage).performClick())
                }
                row(last.name, 1) { host, item ->
                    check(!host.findViewById<View>(R.id.nextPage).isEnabled)
                    check(item.findViewById<TextView>(R.id.playedAt).text.contains(
                        host.getString(R.string.playback_history_complete)))
                    host.recreate()
                }
                instrumentation.waitForIdleSync()
                row(last.name, 1) { _, item -> item.findViewById<View>(R.id.removeHistory).performClick() }
                onView(withId(android.R.id.button2)).inRoot(isDialog()).perform(click())
                check(count() == 21)
                row(last.name, 1) { _, item -> item.findViewById<View>(R.id.removeHistory).performClick() }
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                row(first.name, 20) { host, _ ->
                    check(!host.findViewById<View>(R.id.pages).isShown)
                }
                check(count() == 20 && File(last.path).isFile)
                // A provider change invalidates visible filenames immediately, without reindexing.
                val uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                context.contentResolver.notifyChange(ContentUris.withAppendedId(uri, first.id), null, 0)
                message(R.string.playback_history_changed) { it.findViewById<View>(R.id.refresh).performClick() }
                row(first.name, 20) { _, item -> item.performClick() }
                await("verified single video at saved position") { host ->
                    if (host !is MediaViewerActivity) return@await false
                    val pager = host.findViewById<ViewPager2>(R.id.viewPager)
                    if (pager.adapter?.itemCount != 1) return@await false
                    val holder = (pager.getChildAt(0) as RecyclerView)
                        .findViewHolderForAdapterPosition(0) as? MediaViewerAdapter.MediaViewHolder
                    val player = holder?.videoViewHolder?.exoPlayer ?: return@await false
                    if (player.playbackState != Player.STATE_READY || player.currentPosition != 6_000L) return@await false
                    check(!player.playWhenReady && player.currentMediaItem?.localConfiguration?.uri?.path == first.path)
                    host.finish()
                    true
                }
                row(first.name, 20) { host, _ -> host.findViewById<View>(R.id.clearHistory).performClick() }
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                message(R.string.playback_history_empty) { }
                check(count() == 0 && playbackMode(context) == PLAYBACK_AUTO)
                check(prefs.edit().putString(PLAYBACK_MODE, PLAYBACK_OFF).commit())
                message(R.string.playback_history_off) { it.finish() }
            }
        } finally {
            runBlocking { db.playbackHistoryDao().clearAll() }
            check(prefs.edit().putString(PLAYBACK_MODE, before).commit())
        }
    }
}
