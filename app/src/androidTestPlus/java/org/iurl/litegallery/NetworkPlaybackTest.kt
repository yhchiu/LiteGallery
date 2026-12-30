package org.iurl.litegallery

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.SeekBar
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** Opt in on an emulator with -e share smb or -e share nfs. See docs/network-playback.md. */
class NetworkPlaybackTest {
    private lateinit var viewer: MediaViewerActivity
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val protocol = InstrumentationRegistry.getArguments().getString("share")
    private fun now() = SystemClock.uptimeMillis()
    private fun log(value: String) = Log.i("NetworkPlayback", "$protocol $value")

    @Test
    fun browseAndPlay() {
        assumeTrue(protocol == "smb" || protocol == "nfs")
        val config = NetworkServerConfig(
            id = "", displayName = "Playback fixture", host = "10.0.2.2",
            protocol = protocol!!, share = "lg", isGuest = true, export = "/srv/lg"
        )
        check(NetworkConfigStore.getServerByHost(context, config.host, protocol) == null)
        val saved = NetworkConfigStore.addServer(context, config)
        try {
            fun folder(name: String): String {
                val raw = saved.rootUrl() + "/" + name
                if (InstrumentationRegistry.getArguments().getString("shortcutRoute") != "true") return raw
                val shortcut = NasShortcut.create(saved, raw, name)
                return saved.requestUrl(shortcut.url(saved))
            }
            val photos = scan(folder("photos"))
            check(photos.size == 6 && photos.all { !it.isVideo && it.size > 0 })
            val start = now()
            launch(photos.first()).use { scenario ->
                scenario.onActivity { viewer = it }
                (photos.indices + 0).forEachIndexed { step, index ->
                    val t = if (step == 0) start else now()
                    scenario.onActivity { it.pager.setCurrentItem(index, false) }
                    await("photo $index") {
                        val holder = it.holder()
                        it.pager.currentItem == index &&
                            holder?.itemView?.findViewById<ImageView>(R.id.photoImageView)?.drawable != null
                    }
                    log("photo=$index ms=${now() - t}")
                }
                onMain {
                    val image = checkNotNull(viewer.holder()?.getZoomImageView())
                    image.cycleZoom()
                    check(image.getCurrentZoomLevel() > 1f)
                    image.resetZoom()
                }
            }
            val videos = scan(folder("videos"))
            check(videos.size == 2)
            for (name in listOf("tail.mp4", "fast.mp4")) {
                play(videos.single { it.name == name })
            }
        } finally {
            NetworkConfigStore.deleteServer(context, saved.id)
        }
    }

    private fun scan(folder: String): List<MediaItem> {
        val start = now()
        val items = runBlocking { NetworkMediaSource.scanFolder(context, folder) }
        log("scan=$folder items=${items.size} ms=${now() - start}")
        check(items.all { it.path.substringBeforeLast('/') == folder })
        FolderMediaRepository.put(folder, items)
        return items
    }

    private fun launch(item: MediaItem): ActivityScenario<MediaViewerActivity> =
        ActivityScenario.launch(Intent(context, MediaViewerActivity::class.java)
            .putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, item.path.substringBeforeLast('/'))
            .putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, item.path))

    private val MediaViewerActivity.pager get() = findViewById<ViewPager2>(R.id.viewPager)
    private fun MediaViewerActivity.holder() =
        (pager.getChildAt(0) as RecyclerView).findViewHolderForAdapterPosition(pager.currentItem)
            as? MediaViewerAdapter.MediaViewHolder

    private fun <T> onMain(block: () -> T): T {
        val result = FutureTask(block)
        instrumentation.runOnMainSync(result)
        return result.get()
    }

    private fun await(label: String, condition: (MediaViewerActivity) -> Boolean) {
        val deadline = now() + 15000
        while (true) {
            if (onMain { condition(viewer) }) return
            check(now() < deadline) { "Timed out waiting for $label" }
            SystemClock.sleep(10)
        }
    }

    private fun play(item: MediaItem) {
        val start = now()
        launch(item).use { scenario ->
            scenario.onActivity { viewer = it }
            await("first video frame") {
                (it.holder()?.videoViewHolder?.exoPlayer?.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
            }
            val firstFrame = now() - start
            val player = onMain { checkNotNull(viewer.holder()?.videoViewHolder?.exoPlayer) }
            await("ready") { player.playbackState == Player.STATE_READY }
            log("video=${item.name} frameMs=$firstFrame readyMs=${now() - start}")
            val rendered = AtomicLong()
            var started = 0L
            scenario.onActivity {
                player.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { rendered.set(now()) }
                })
                it.holder()!!.itemView.performClick()
                started = now()
                it.findViewById<View>(R.id.playPauseButton).performClick()
            }
            await("play") { player.isPlaying && player.currentPosition > 0 }
            log("playMs=${now() - started}")
            SystemClock.sleep(3000)
            scenario.onActivity {
                val counters = player.videoDecoderCounters!!
                log("playingMs=${player.currentPosition} rendered=${counters.renderedOutputBufferCount} " +
                    "dropped=${counters.droppedBufferCount}")
                check(player.currentPosition > 2300)
                it.findViewById<View>(R.id.playPauseButton).performClick()
                check(!player.playWhenReady)
            }
            for ((index, fraction) in listOf(.78f, .13f, .92f, .36f, .67f).withIndex()) {
                if (index == 1) scenario.onActivity { it.findViewById<View>(R.id.playPauseButton).performClick() }
                drag(player, fraction, playing = index != 0, rendered = rendered)
            }

            checkCancelledDrag(player, playing = true)
            await("playing again after cancel") { player.isPlaying }
            rapidSeek(player)
            if (item.name == "fast.mp4") checkContinuousPlayback(player)
            val zoom = onMain { checkNotNull(viewer.holder()?.getZoomablePlayerView()) }
            onMain {
                zoom.cycleZoom()
                check(zoom.getCurrentZoomLevel() > 1f)
                zoom.resetZoom()
            }
            // Force a buffer miss and press pause before a new frame is available.
            onMain {
                player.seekTo(2000)
                viewer.findViewById<View>(R.id.playPauseButton).performClick()
                log("pauseDuringSeek=${!player.playWhenReady}")
                check(!player.playWhenReady)
            }
            await("paused after seek") {
                player.playbackState == Player.STATE_READY && player.currentPosition == 2000L && !player.isPlaying
            }
            checkCancelledDrag(player, playing = false)
            if (item.name == "fast.mp4") checkPageSwitches()
        }
    }

    private fun drag(player: ExoPlayer, fraction: Float, playing: Boolean, rendered: AtomicLong) {
        val down = now()
        val delays = mutableListOf<Long>()
        var target = 0L
        var released = 0L
        for (step in 0..20) {
            val before = now()
            onMain {
                val bar = viewer.findViewById<SeekBar>(R.id.progressSeekBar)
                check(bar.isShown && bar.width > 0)
                val action = when (step) {
                    0 -> MotionEvent.ACTION_DOWN
                    20 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val x = bar.paddingLeft + (bar.width - bar.paddingLeft - bar.paddingRight) *
                    (.5f + (fraction - .5f) * step / 20)
                if (step == 20) {
                    rendered.set(0)
                    released = now()
                }
                val event = MotionEvent.obtain(down, now(), action, x, bar.height / 2f, 0)
                try {
                    check(bar.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
                if (step == 10) check(!player.playWhenReady)
                target = player.duration * bar.progress / bar.max
                if (step == 20) check(abs(target - player.duration * fraction) < 1000)
            }
            delays.add(now() - before)
            if (step < 20) SystemClock.sleep(16)
        }
        await("seek to $target") {
            rendered.get() >= released && player.playbackState == Player.STATE_READY &&
                abs(player.currentPosition - target) < 1000 && player.isPlaying == playing
        }
        log("targetMs=$target dragP95Ms=${delays.sorted()[19]} dragMaxMs=${delays.max()} " +
            "frameMs=${rendered.get() - released} readyMs=${now() - released}")
    }

    private fun checkCancelledDrag(player: ExoPlayer, playing: Boolean) = onMain {
        val bar = viewer.findViewById<SeekBar>(R.id.progressSeekBar)
        check(player.playWhenReady == playing)
        val initial = player.currentPosition
        val start = now()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL)) {
            val event = MotionEvent.obtain(start, now(), action, bar.width * .65f, bar.height / 2f, 0)
            try {
                check(bar.dispatchTouchEvent(event))
                if (action != MotionEvent.ACTION_CANCEL) check(!player.playWhenReady)
            } finally {
                event.recycle()
            }
        }
        check(player.playWhenReady == playing)
        val delta = player.currentPosition - initial
        check(if (playing) delta in 0..(now() - start + 100) else delta == 0L)
        log("dragCancelled playing=$playing deltaMs=$delta")
    }

    private fun rapidSeek(player: ExoPlayer) {
        // Several seeks before the preceding network read can finish.
        for (position in listOf(4000L, 98000L, 25000L, 61000L)) {
            onMain { player.seekTo(position) }
            SystemClock.sleep(80)
        }
        await("final rapid seek") {
            player.isPlaying && player.currentPosition in 61000L..62000L
        }
    }

    private fun checkContinuousPlayback(player: ExoPlayer) {
        val baseline = onMain { player.currentPosition }
        val dropped = onMain { player.videoDecoderCounters!!.droppedBufferCount }
        val t = now()
        SystemClock.sleep(12000)
        onMain {
            val elapsed = now() - t
            val advanced = player.currentPosition - baseline
            log("elapsedMs=$elapsed advancedMs=$advanced " +
                "dropped=${player.videoDecoderCounters!!.droppedBufferCount - dropped}")
            check(player.isPlaying && advanced >= elapsed - 500)
        }
    }

    private fun checkPageSwitches() {
        val startIndex = onMain { viewer.pager.currentItem }
        for (index in listOf(1 - startIndex, startIndex)) {
            onMain { viewer.pager.setCurrentItem(index, true) }
            await("switch to video $index") {
                val current = it.holder()?.videoViewHolder?.exoPlayer
                it.pager.scrollState == ViewPager2.SCROLL_STATE_IDLE &&
                    current?.playbackState == Player.STATE_READY &&
                    current.currentMediaItem?.localConfiguration?.uri?.lastPathSegment ==
                    (it.pager.adapter as MediaViewerAdapter).getItem(index).name
            }
            onMain { viewer.findViewById<View>(R.id.playPauseButton).performClick() }
            await("play after video switch") {
                val current = it.holder()?.videoViewHolder?.exoPlayer
                current?.isPlaying == true && current.currentPosition > 300 &&
                    (current.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 1
            }
            onMain { viewer.findViewById<View>(R.id.playPauseButton).performClick() }
        }
    }
}
