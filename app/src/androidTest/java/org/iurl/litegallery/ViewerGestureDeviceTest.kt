package org.iurl.litegallery

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Route real pointer streams through ViewPager2 and its RecyclerView, not directly to a detector. */
class ViewerGestureDeviceTest : PlaybackFixture() {
    private val enabled get() = InstrumentationRegistry.getArguments().getString("viewerGestures") == "true"

    private class Touch(private val screen: ActivityScenario<MediaViewerActivity>) {
        private var start = 0L

        fun send(action: Int, fractionX: Float, fractionY: Float, x2: Float? = null) {
            screen.onActivity { host ->
                val pager = host.findViewById<ViewPager2>(R.id.viewPager)
                val now = SystemClock.uptimeMillis()
                if (action == MotionEvent.ACTION_DOWN) start = now
                val count = if (x2 == null) 1 else 2
                val properties = Array(count) { index ->
                    MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER }
                }
                val coords = Array(count) { index ->
                    MotionEvent.PointerCoords().apply {
                        x = (if (index == 0) fractionX else checkNotNull(x2)) * pager.width
                        y = fractionY * pager.height
                        pressure = 1f
                        size = 1f
                    }
                }
                val event = MotionEvent.obtain(start, now, action, count, properties, coords, 0, 0,
                    1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                try {
                    check(pager.dispatchTouchEvent(event)) { "Pager rejected action $action" }
                } finally {
                    event.recycle()
                }
            }
            SystemClock.sleep(16)
        }

        fun tap() {
            send(MotionEvent.ACTION_DOWN, .2f, .32f)
            send(MotionEvent.ACTION_UP, .2f, .32f)
        }

        fun pinch(cancel: Boolean) {
            val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            send(MotionEvent.ACTION_DOWN, .4f, .32f)
            send(MotionEvent.ACTION_POINTER_DOWN or second, .4f, .32f, .6f)
            for (i in 1..10) send(MotionEvent.ACTION_MOVE, .4f - .03f * i, .32f, .6f + .03f * i)
            send(MotionEvent.ACTION_POINTER_UP or second, .1f, .32f, .9f)
            send(MotionEvent.ACTION_MOVE, .1f, .75f)
            send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, .1f, .75f)
        }

        fun swipePage() {
            send(MotionEvent.ACTION_DOWN, .85f, .32f)
            for (i in 1..10) send(MotionEvent.ACTION_MOVE, .85f - .07f * i, .32f)
            send(MotionEvent.ACTION_UP, .15f, .32f)
        }

        fun controls(show: Boolean) {
            val from = if (show) .65f else .3f
            val sign = if (show) -1 else 1
            send(MotionEvent.ACTION_DOWN, .2f, from)
            for (i in 1..10) send(MotionEvent.ACTION_MOVE, .2f, from + sign * .03f * i)
            send(MotionEvent.ACTION_UP, .2f, from + sign * .3f)
            screen.onActivity {
                check(it.findViewById<View>(R.id.videoProgressBar).isShown == show) {
                    "Swipe should set controls to $show"
                }
            }
        }
    }

    private fun ActivityScenario<MediaViewerActivity>.checkZoomAndPaging(video: Boolean) {
        val input = Touch(this)
        input.pinch(cancel = !video)
        onActivity { host ->
            val pager = host.findViewById<ViewPager2>(R.id.viewPager)
            val holder = host.pageHolder(0)
            val scale = if (video) holder.getZoomablePlayerView()!!.getCurrentZoomLevel()
                else holder.getZoomImageView()!!.getCurrentZoomLevel()
            check(scale > 1f && !pager.isUserInputEnabled && pager.currentItem == 0) { "Zoom lost at $scale" }
            // An image request or video size change in a hidden sibling must not unlock the pager.
            if (video) holder.getZoomImageView()!!.resetZoom()
            else holder.itemView.findViewById<ZoomablePlayerView>(R.id.playerView).resetZoom()
            check(!pager.isUserInputEnabled)
        }
        input.swipePage()
        onActivity { host ->
            val pager = host.findViewById<ViewPager2>(R.id.viewPager)
            check(pager.currentItem == 0 && !pager.isUserInputEnabled)
            val holder = host.pageHolder(0)
            if (video) holder.getZoomablePlayerView()!!.resetZoom() else holder.getZoomImageView()!!.resetZoom()
            check(pager.isUserInputEnabled)
        }
        input.swipePage()
    }

    @Test fun taps() = withVideos(enabled) {
        viewer().use { screen ->
            screen.await("first frame") { _, player -> !player.playWhenReady }
            val input = Touch(screen)
            input.tap()
            screen.await("single tap opens controls") { host, player ->
                !player.playWhenReady && host.findViewById<View>(R.id.videoProgressBar).isShown
            }
            input.tap()
            SystemClock.sleep(70)
            input.tap()
            screen.await("double tap plays") { host, player ->
                player.isPlaying && player.currentPosition > 500 &&
                    host.findViewById<View>(R.id.videoProgressBar).isShown
            }
            screen.await("frame mode") { host, player ->
                val toggle = host.findViewById<SwitchCompat>(R.id.frameForwardModeSwitch)
                toggle.performClick()
                check(toggle.isChecked && !player.playWhenReady)
                // The playback thread can finish a frame after the pause callback.
                player.seekTo(1_000L)
                true
            }
            screen.await("fixed position") { _, player -> player.currentPosition == 1_000L }
            input.tap()
            screen.await("single tap steps one frame") { host, player ->
                !player.playWhenReady && player.currentPosition == 1_033L &&
                    host.findViewById<View>(R.id.videoProgressBar).isShown
            }
        }
    }

    @Test fun video() = withVideos(enabled) {
        viewer().use { screen ->
            screen.await("first frame") { _, player -> !player.playWhenReady }
            val input = Touch(screen)
            for (show in listOf(true, true, false, false)) input.controls(show)
            screen.checkZoomAndPaging(video = true)
            screen.await("next video", 1) { host, player ->
                !player.playWhenReady && player.currentPosition == 0L &&
                    !host.findViewById<View>(R.id.videoProgressBar).isShown
            }
        }
    }

    private fun ActivityScenario<MediaViewerActivity>.awaitImage(page: Int) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            var ready = false
            onActivity { host ->
                val pager = host.findViewById<ViewPager2>(R.id.viewPager)
                val holder = (pager.getChildAt(0) as RecyclerView).findViewHolderForAdapterPosition(page)
                ready = pager.currentItem == page && pager.scrollState == ViewPager2.SCROLL_STATE_IDLE &&
                    holder?.itemView?.findViewById<ZoomImageView>(R.id.photoImageView)?.drawable != null
            }
            if (ready) return
            SystemClock.sleep(40)
        }
        error("Photo $page not ready")
    }

    @Test fun photo() = withVideos(enabled) {
        val photos = "/storage/emulated/0/Pictures/LiteGalleryBench"
        val rows = runBlocking { db.mediaIndexDao().skeletonPage(photos, Long.MAX_VALUE, 0, 2) }
        check(rows.size == 2 && rows.none { it.isVideo })
        FolderMediaRepository.put(photos, rows.map { it.toMediaItem() })
        try {
            viewer(photos, rows.first().path).use { screen ->
                screen.awaitImage(0)
                screen.checkZoomAndPaging(video = false)
                screen.awaitImage(1)
            }
        } finally {
            FolderMediaRepository.invalidate(photos)
        }
    }
}
