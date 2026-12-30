package org.iurl.litegallery

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import org.junit.Test
import java.lang.ref.WeakReference

/** Fixed playback time on alternating pages, including a cancelled and a committed drag each visit. */
class PlaybackGestureSoakTest : PlaybackFixture() {
    private fun sample(step: Int) {
        Runtime.getRuntime().gc()
        System.runFinalization()
        Runtime.getRuntime().gc()
        SystemClock.sleep(200)
        val heap = Runtime.getRuntime().run { (totalMemory() - freeMemory()) / 1024 }
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        Log.i("GestureSoak", "step=$step javaKiB=$heap nativeKiB=${Debug.getNativeHeapAllocatedSize() / 1024} " +
            "pssKiB=${info.totalPss} elapsed=${SystemClock.elapsedRealtime() - start}")
    }

    private var start = 0L

    private fun exercise(count: Int): WeakReference<ExoPlayer> {
        var shared: ExoPlayer? = null
        viewer().use { screen ->
            screen.showControls()
            repeat(count) { i ->
                val page = i % 2
                val previous = entry(page)
                screen.await("ready $i", page) { host, player ->
                    if (i == 0) shared = player
                    check(shared === player && !player.playWhenReady)
                    if (player.currentPosition != (previous?.positionMs ?: 0L)) return@await false
                    val before = player.currentPosition
                    host.progressTouch(MotionEvent.ACTION_DOWN, .1f)
                    host.progressTouch(MotionEvent.ACTION_MOVE, .8f)
                    host.progressTouch(MotionEvent.ACTION_CANCEL, .8f)
                    check(player.currentPosition == before)
                    host.progressTouch(MotionEvent.ACTION_DOWN, .1f)
                    host.progressTouch(MotionEvent.ACTION_MOVE, .2f)
                    host.progressTouch(MotionEvent.ACTION_UP, .2f)
                    true
                }
                screen.await("seek $i", page) { host, player ->
                    player.currentPosition in 5_965L..6_035L && host.findViewById<View>(R.id.playPauseButton).performClick()
                }
                screen.await("play $i", page) { _, player -> player.isPlaying }
                val deadline = SystemClock.elapsedRealtime() + 10_000
                repeat(5) { tick ->
                    SystemClock.sleep((deadline - (4 - tick) * 2_000 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    check(entry(page) == previous) { "History changed during playback at $i/$tick" }
                }
                var paused = 0L
                screen.await("pause $i", page) { host, player ->
                    if (!player.isPlaying || player.currentPosition < 15_500) return@await false
                    check(player === shared && host.findViewById<View>(R.id.playPauseButton).performClick())
                    paused = player.currentPosition
                    true
                }
                flush()
                val saved = checkNotNull(entry(page))
                check(!saved.completed && saved.positionMs == paused && paused < 20_000)
                if (i == 0 || (i + 1) % 6 == 0) sample(i + 1)
                if (i + 1 < count) screen.onActivity {
                    it.findViewById<ViewPager2>(R.id.viewPager).setCurrentItem(1 - page, false)
                }
            }
        }
        return WeakReference(checkNotNull(shared))
    }

    @Test
    fun play() {
        val count = InstrumentationRegistry.getArguments().getString("playbackSoakCycles")?.toInt() ?: 0
        withVideos(count in 3..180) {
            withAutoResume {
                start = SystemClock.elapsedRealtime()
                val player = exercise(count)
                flush()
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                SystemClock.sleep(1_000)
                sample(-1)
                check(player.get() == null) { "Player still reachable after closing Viewer" }
            }
        }
    }
}
