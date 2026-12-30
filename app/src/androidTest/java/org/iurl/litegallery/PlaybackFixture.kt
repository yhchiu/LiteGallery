package org.iurl.litegallery

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue

/** Two synthetic videos on a disposable emulator. Never opt in via normal test discovery. */
abstract class PlaybackFixture {
    protected val context = InstrumentationRegistry.getInstrumentation().targetContext
    protected val folder = "/storage/emulated/0/Movies/LitePlayback"
    protected val db by lazy { MediaIndexDatabase.getInstance(context) }
    protected val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(context) }
    protected lateinit var videos: List<MediaItem>

    protected fun entry(index: Int) = runBlocking { db.playbackHistoryDao().entry(videos[index].id) }

    protected fun flush() = runBlocking {
        withContext(Dispatchers.Main) { PlaybackHistoryActions.awaitWrites() }
    }

    protected fun viewer(directory: String = folder, path: String = videos.first().path) = ActivityScenario.launch<MediaViewerActivity>(
        Intent(context, MediaViewerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, path)
            putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, directory)
            putExtra(MediaViewerActivity.EXTRA_CURRENT_POSITION, 0)
        })

    protected fun ActivityScenario<MediaViewerActivity>.await(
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

    protected fun withVideos(enabled: Boolean, block: () -> Unit) {
        assumeTrue(enabled && Build.VERSION.SDK_INT >= 30 && Build.PRODUCT.startsWith("sdk_"))
        check(LocalMediaAccess.scope(context).fullLibrary)
        videos = runBlocking { MediaIndexRepository(context, db).getMediaInFolder(folder) }.sortedBy { it.name }
        check(videos.size == 2 && videos.all { it.isVideo && it.duration >= 25_000 })
        FolderMediaRepository.put(folder, videos)
        try {
            block()
        } finally {
            FolderMediaRepository.invalidate(folder)
        }
    }

    protected fun withAutoResume(block: () -> Unit) {
        check(videos.all { it.duration == 30_000L } && entry(0) == null && entry(1) == null)
        val original = prefs.getString(PLAYBACK_MODE, null)
        try {
            check(prefs.edit().putString(PLAYBACK_MODE, PLAYBACK_AUTO).commit())
            block()
        } finally {
            flush()
            check(prefs.edit().putString(PLAYBACK_MODE, original).commit())
            for (index in videos.indices) {
                val key = entry(index)?.video ?: continue
                runBlocking {
                    db.playbackHistoryDao().remove(key.mediaStoreId, key.sourceVersion, key.generationAdded,
                        key.dateModifiedMs, key.sizeBytes)
                }
            }
        }
    }

    protected fun MediaViewerActivity.pageHolder(page: Int): MediaViewerAdapter.MediaViewHolder {
        val grid = findViewById<ViewPager2>(R.id.viewPager).getChildAt(0) as RecyclerView
        return grid.findViewHolderForAdapterPosition(page) as MediaViewerAdapter.MediaViewHolder
    }

    protected fun ActivityScenario<MediaViewerActivity>.showControls() {
        await("first frame") { host, _ -> host.pageHolder(0).itemView.performClick() }
        await("visible progress bar") { host, _ ->
            host.findViewById<SeekBar>(R.id.progressSeekBar).run { isShown && width > 0 }
        }
    }

    protected fun MediaViewerActivity.progressTouch(action: Int, fraction: Float, thumb: Boolean = false) {
        val bar = findViewById<SeekBar>(R.id.progressSeekBar)
        check(bar.isShown && bar.width > 0)
        val target = if (thumb) bar else findViewById<View>(R.id.videoProgressBar)
        val x = if (thumb) bar.paddingLeft + fraction * (bar.width - bar.paddingLeft - bar.paddingRight)
            else bar.left + fraction * bar.width
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val event = MotionEvent.obtain(downTime, now, action, x, if (thumb) bar.height / 2f else 1f, 0)
        try {
            check(target.dispatchTouchEvent(event)) { "Progress input rejected action=$action" }
        } finally {
            event.recycle()
        }
    }

    private var downTime = 0L
}
