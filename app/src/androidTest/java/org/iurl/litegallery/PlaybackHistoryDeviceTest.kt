package org.iurl.litegallery

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in disposable emulator only. Run save and restore in separate instrumentation processes. */
class PlaybackHistoryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = "/storage/emulated/0/Movies/LitePlayback"
    private val db by lazy { MediaIndexDatabase.getInstance(context) }
    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(context) }
    private lateinit var videos: List<MediaItem>

    private fun entry(index: Int) = runBlocking { db.playbackHistoryDao().entry(videos[index].id) }

    private fun flush() = runBlocking {
        withContext(Dispatchers.Main) { PlaybackHistoryActions.awaitWrites() }
    }

    private fun viewer() = ActivityScenario.launch<MediaViewerActivity>(
        Intent(context, MediaViewerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, videos.first().path)
            putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, folder)
            putExtra(MediaViewerActivity.EXTRA_CURRENT_POSITION, 0)
        })

    private fun ActivityScenario<MediaViewerActivity>.await(
        label: String, page: Int = 0, condition: (MediaViewerActivity, ExoPlayer) -> Boolean
    ) {
        val until = SystemClock.elapsedRealtime() + 15_000L
        var status = "No player"
        while (SystemClock.elapsedRealtime() < until) {
            var done = false
            onActivity { host ->
                val pager = host.findViewById<ViewPager2>(R.id.viewPager)
                if (pager.currentItem != page || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return@onActivity
                val holder = (pager.getChildAt(0) as RecyclerView)
                    .findViewHolderForAdapterPosition(page) as? MediaViewerAdapter.MediaViewHolder
                val player = holder?.videoViewHolder?.exoPlayer ?: return@onActivity
                check(player.playerError == null)
                status = "state=${player.playbackState} pos=${player.currentPosition} playing=${player.isPlaying}"
                if (player.playbackState != Player.STATE_READY ||
                    (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) == 0) return@onActivity
                check(player.currentMediaItem?.localConfiguration?.uri?.path == videos[page].path)
                done = condition(host, player)
            }
            if (done) return
            SystemClock.sleep(40)
        }
        error("Timeout waiting for $label ($status)")
    }

    private fun ActivityScenario<MediaViewerActivity>.startAndPause() {
        await("first frame") { host, player ->
            check(!player.playWhenReady && player.currentPosition == 0L)
            player.seekTo(6_000)
            host.findViewById<View>(R.id.playPauseButton).performClick()
        }
        await("playing") { host, player ->
            player.isPlaying && player.currentPosition >= 6_300 &&
                host.findViewById<View>(R.id.playPauseButton).performClick()
        }
        flush()
    }

    private fun openVideoSettings(screen: ActivityScenario<SettingsActivity>): ListPreference {
        lateinit var mode: ListPreference
        screen.onActivity { host ->
            fun settings() = host.supportFragmentManager.findFragmentById(R.id.settings_container)
                as PreferenceFragmentCompat
            settings().findPreference<Preference>("screen_video")!!.performClick()
            host.supportFragmentManager.executePendingTransactions()
            mode = checkNotNull(settings().findPreference<ListPreference>(PLAYBACK_MODE))
        }
        return mode
    }

    private fun save() {
        check(playbackMode(context) == PLAYBACK_OFF && entry(0) == null && entry(1) == null)
        viewer().use { it.startAndPause() }
        flush()
        check(entry(0) == null)
        ActivityScenario.launch(SettingsActivity::class.java).use { screen ->
            val mode = openVideoSettings(screen)
            screen.onActivity {
                check(mode.value == PLAYBACK_OFF && !mode.callChangeListener(PLAYBACK_AUTO))
            }
            val until = SystemClock.elapsedRealtime() + 5_000
            while (playbackMode(context) != PLAYBACK_AUTO && SystemClock.elapsedRealtime() < until) {
                SystemClock.sleep(40)
            }
            check(playbackMode(context) == PLAYBACK_AUTO)
        }
        viewer().use { screen ->
            screen.startAndPause()
            val paused = checkNotNull(entry(0))
            check(paused.positionMs in 6_300..12_000 && !paused.completed)
            var shared: ExoPlayer? = null
            screen.await("change page") { host, player ->
                shared = player
                host.findViewById<ViewPager2>(R.id.viewPager).setCurrentItem(1, false)
                true
            }
            screen.await("shared player", 1) { _, player ->
                check(player === shared && !player.playWhenReady && player.currentPosition == 0L)
                player.seekTo(7_000)
                true
            }
            screen.await("seek without playback", 1) { _, player -> player.currentPosition == 7_000L }
            flush()
            check(entry(0) == paused && entry(1) == null)
        }
        flush()
        check(entry(1) == null)
    }

    private fun restore() {
        val saved = checkNotNull(entry(0))
        check(playbackMode(context) == PLAYBACK_AUTO)
        viewer().use { screen ->
            screen.await("restore") { _, player -> !player.playWhenReady && player.currentPosition == saved.positionMs }
            screen.recreate()
            screen.await("recreate") { _, player -> !player.playWhenReady && player.currentPosition == saved.positionMs }
        }
        flush()
        check(entry(0) == saved)
        check(prefs.edit().putString(PLAYBACK_MODE, PLAYBACK_ASK).commit())
        viewer().use { screen ->
            screen.await("paused prompt") { _, player -> !player.playWhenReady && player.currentPosition == 0L }
            onView(withText(R.string.playback_resume)).inRoot(isDialog()).perform(click())
            screen.await("confirmation") { host, player ->
                if (player.playWhenReady || player.currentPosition != saved.positionMs) return@await false
                player.seekTo(player.duration - 1_200)
                host.findViewById<View>(R.id.playPauseButton).performClick()
            }
            screen.await("playing to end") { _, player -> player.isPlaying }
            screen.await("end reset") { _, player -> !player.playWhenReady && player.currentPosition == 0L }
        }
        flush()
        val end = checkNotNull(entry(0))
        check(end.completed && end.positionMs == end.durationMs && entry(1) == null)
        ActivityScenario.launch(SettingsActivity::class.java).use { screen ->
            val pref = openVideoSettings(screen)
            screen.onActivity {
                check(pref.value == PLAYBACK_ASK)
                check(!pref.callChangeListener(PLAYBACK_OFF))
            }
            onView(withText(R.string.playback_clear_action)).inRoot(isDialog()).perform(click())
            flush()
            check(playbackMode(context) == PLAYBACK_OFF && entry(0) == null)
        }
    }

    @Test
    fun verifyPlaybackHistory() {
        val action = InstrumentationRegistry.getArguments().getString("playbackCase")
        assumeTrue(Build.VERSION.SDK_INT >= 30 && action in listOf("save", "restore") &&
            Build.PRODUCT.startsWith("sdk_"))
        check(LocalMediaAccess.scope(context).fullLibrary)
        videos = runBlocking { MediaIndexRepository(context, db).getMediaInFolder(folder) }.sortedBy { it.name }
        check(videos.size == 2 && videos.all { it.isVideo && it.duration >= 25_000 })
        FolderMediaRepository.put(folder, videos)
        try {
            if (action == "save") save() else restore()
        } finally {
            FolderMediaRepository.invalidate(folder)
        }
    }
}
