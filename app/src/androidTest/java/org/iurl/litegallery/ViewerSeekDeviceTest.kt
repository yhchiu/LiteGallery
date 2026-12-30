package org.iurl.litegallery

import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** Opt in with viewerGestures=true on the same disposable emulator as PlaybackHistoryDeviceTest. */
class ViewerSeekDeviceTest : PlaybackFixture() {
    private val enabled get() = InstrumentationRegistry.getArguments().getString("viewerGestures") == "true"

    private class Seeks : Player.Listener {
        var count = 0
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) count++
        }
    }

    @Test fun drag() = withVideos(enabled) {
        check(playbackMode(context) == PLAYBACK_OFF)
        viewer().use { screen ->
            screen.showControls()
            val seeks = Seeks()
            val pts = AtomicLong(-1)
            val frames = VideoFrameMetadataListener { timeUs, _, _, _ -> pts.set(timeUs) }
            screen.await("listen") { _, player ->
                player.addListener(seeks)
                player.setVideoFrameMetadataListener(frames)
                true
            }
            for ((i, thumb) in listOf(false, true).withIndex()) {
                val fraction = if (thumb) .5f else .4f
                var target = 0L
                screen.await("drag $i") { host, player ->
                    val bar = host.findViewById<SeekBar>(R.id.progressSeekBar)
                    val old = player.currentPosition
                    host.progressTouch(MotionEvent.ACTION_DOWN, .1f, thumb)
                    host.progressTouch(MotionEvent.ACTION_MOVE, .8f, thumb)
                    check(bar.progress > 700 && player.currentPosition == old && seeks.count == i)
                    host.progressTouch(MotionEvent.ACTION_CANCEL, .8f, thumb)
                    check(player.currentPosition == old && seeks.count == i && !player.playWhenReady)
                    check(abs(bar.progress - old * bar.max / player.duration) <= 1)
                    host.progressTouch(MotionEvent.ACTION_DOWN, .1f, thumb)
                    repeat(12) { host.progressTouch(MotionEvent.ACTION_MOVE, it / 20f, thumb) }
                    check(player.currentPosition == old && seeks.count == i)
                    host.progressTouch(MotionEvent.ACTION_UP, fraction, thumb)
                    target = player.currentPosition
                    check(abs(target - player.duration * fraction) <= 60)
                    true
                }
                screen.await("render requested frame $i") { _, player ->
                    check(seeks.count == i + 1 && !player.playWhenReady)
                    player.currentPosition == target && abs(pts.get() - target * 1_000) <= 42_000
                }
            }
            screen.await("start old drag") { host, player ->
                player.removeListener(seeks)
                player.clearVideoFrameMetadataListener(frames)
                host.progressTouch(MotionEvent.ACTION_DOWN, .1f)
                host.findViewById<ViewPager2>(R.id.viewPager).setCurrentItem(1, false)
                true
            }
            screen.await("late up", 1) { host, player ->
                host.progressTouch(MotionEvent.ACTION_MOVE, .8f)
                host.progressTouch(MotionEvent.ACTION_UP, .8f)
                check(player.currentPosition == 0L && !player.playWhenReady)
                true
            }
        }
        flush()
        check(entry(0) == null && entry(1) == null)
    }

    private fun ActivityScenario<MediaViewerActivity>.rotate(orientation: Int, expected: Long) {
        onActivity { check(it.findViewById<View>(R.id.rotateButton).performClick()) }
        SystemClock.sleep(250)
        await("orientation=$orientation") { host, player ->
            host.resources.configuration.orientation == orientation && !player.playWhenReady &&
                player.currentPosition == expected
        }
    }

    // TEMP objects exist only on the disposable test process's writer connection.
    // Read inside a transaction so WAL cannot route the count to a separate reader.
    private fun countWrites(test: (() -> Int) -> Unit) {
        val writer = db.openHelper.writableDatabase
        val operations = listOf("INSERT", "UPDATE", "DELETE")
        writer.execSQL("CREATE TEMP TABLE viewer_writes (n INTEGER NOT NULL)")
        try {
            writer.execSQL("INSERT INTO viewer_writes VALUES (0)")
            for (op in operations) {
                writer.execSQL("CREATE TEMP TRIGGER viewer_$op AFTER $op ON main.playback_history " +
                    "BEGIN UPDATE viewer_writes SET n = n + 1; END")
            }
            test {
                db.runInTransaction(Callable {
                    writer.query("SELECT n FROM viewer_writes").use { cursor ->
                        check(cursor.moveToFirst())
                        cursor.getInt(0)
                    }
                })
            }
        } finally {
            for (op in operations) writer.execSQL("DROP TRIGGER IF EXISTS temp.viewer_$op")
            writer.execSQL("DROP TABLE temp.viewer_writes")
        }
    }

    @Test fun writes() = withVideos(enabled) {
        withAutoResume {
            countWrites { count ->
                viewer().use { screen ->
                    screen.showControls()
                    screen.await("start playback") { host, _ ->
                        host.findViewById<View>(R.id.playPauseButton).performClick()
                    }
                    screen.await("play") { _, player -> player.isPlaying }
                    SystemClock.sleep(12_000)
                    flush()
                    check(count() == 0)
                    screen.await("pause") { host, player ->
                        check(player.isPlaying && player.currentPosition > 11_000)
                        host.findViewById<View>(R.id.playPauseButton).performClick()
                    }
                    flush()
                    check(count() == 1 && entry(0) != null)
                }
                flush()
                check(count() == 1)
                Log.i("ViewerWrites", "12s playback=0 pause=1 close=0")
            }
        }
    }

    @Test fun lifecycle() = withVideos(enabled) {
        withAutoResume {
            viewer().use { screen ->
                screen.showControls()
                screen.await("play") { host, player ->
                    player.seekTo(6_000)
                    host.findViewById<View>(R.id.playPauseButton).performClick()
                }
                val atPause = AtomicLong(-1L)
                screen.await("drag during playback") { host, player ->
                    if (!player.isPlaying || player.currentPosition < 6_500) return@await false
                    host.progressTouch(MotionEvent.ACTION_DOWN, .2f, true)
                    host.progressTouch(MotionEvent.ACTION_MOVE, .5f, true)
                    check(player.playWhenReady)
                    player.addListener(object : Player.Listener {
                        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                            if (!playWhenReady) atPause.compareAndSet(-1L, player.currentPosition)
                        }
                    })
                    true
                }
                screen.moveToState(Lifecycle.State.STARTED)
                flush()
                val saved = checkNotNull(entry(0))
                check(saved.positionMs in 6_500..12_000)
                screen.onActivity { host ->
                    val player = checkNotNull(host.pageHolder(0).videoViewHolder?.exoPlayer)
                    val paused = player.currentPosition
                    host.progressTouch(MotionEvent.ACTION_UP, .7f, true)
                    Log.i("ViewerPause", "saved=${saved.positionMs} before=$paused after=${player.currentPosition}")
                    check(!player.playWhenReady && player.currentPosition == paused)
                    // The renderer can finish an in-flight frame after the pause callback.
                    check(abs(atPause.get() - saved.positionMs) <= 42)
                    check(abs(paused - saved.positionMs) <= 42) { "Saved ${saved.positionMs}, paused $paused" }
                }
                screen.moveToState(Lifecycle.State.CREATED)
                screen.moveToState(Lifecycle.State.RESUMED)
                screen.await("resume paused after stop") { _, player ->
                    !player.playWhenReady && player.currentPosition == saved.positionMs
                }
                screen.rotate(Configuration.ORIENTATION_LANDSCAPE, saved.positionMs)
                screen.rotate(Configuration.ORIENTATION_PORTRAIT, saved.positionMs)
                flush()
                check(entry(0) == saved && entry(1) == null)
            }
        }
    }
}
