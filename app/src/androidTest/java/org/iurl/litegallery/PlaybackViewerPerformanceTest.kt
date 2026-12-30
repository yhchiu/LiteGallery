package org.iurl.litegallery

import android.content.Intent
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.ViewTreeObserver
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Disposable emulator only. Uses the same viewer and v7 data on both sides of the history UI change. */
class PlaybackViewerPerformanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = "/storage/emulated/0/Movies/LitePlayback"

    internal class Frames(private val expectedMs: Long) {
        var start = 0L
            private set
        private var player: ExoPlayer? = null
        val ready = CountDownLatch(1)
        var firstMs = -1L
        var targetMs = -1L
        @Volatile private var lastPts = -1L
        @Volatile private var firstPts = -1L

        // Reading currentPosition in a first-frame callback can report a pending seek while
        // the frame still belongs to time zero. Check the renderer timestamp instead.
        private val metadata = VideoFrameMetadataListener { ptsUs, _, _, _ ->
            val elapsed = SystemClock.elapsedRealtime() - start
            lastPts = ptsUs
            if (firstMs < 0) {
                firstPts = ptsUs
                firstMs = elapsed
            }
            if (ptsUs == expectedMs * 1000L && targetMs < 0) {
                targetMs = elapsed
                ready.countDown()
            }
        }

        val lifecycle = ActivityLifecycleCallback { activity, stage ->
            if (activity !is MediaViewerActivity) return@ActivityLifecycleCallback
            if (stage == Stage.PRE_ON_CREATE) start = SystemClock.elapsedRealtime()
            if (stage == Stage.CREATED) {
                val pager = activity.findViewById<ViewPager2>(R.id.viewPager)
                val grid = pager.getChildAt(0) as RecyclerView
                val listener = object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        val holder = grid.findViewHolderForAdapterPosition(0) as? MediaViewerAdapter.MediaViewHolder
                        val video = holder?.videoViewHolder?.exoPlayer ?: return true
                        grid.viewTreeObserver.removeOnPreDrawListener(this)
                        check((video.videoDecoderCounters?.renderedOutputBufferCount ?: 0) == 0)
                        player = video
                        video.setVideoFrameMetadataListener(metadata)
                        return true
                    }
                }
                grid.viewTreeObserver.addOnPreDrawListener(listener)
            }
        }

        fun detail() = "position=${player?.currentPosition} state=${player?.playbackState} " +
            "duration=${player?.duration} buffered=${player?.bufferedPosition} " +
            "rendered=${player?.videoDecoderCounters?.renderedOutputBufferCount} " +
            "firstPts=$firstPts lastPts=$lastPts firstMs=$firstMs"

        fun detach() {
            val current = checkNotNull(player)
            current.clearVideoFrameMetadataListener(metadata)
            check(!current.playWhenReady && current.currentPosition == expectedMs) { detail() }
            player = null
        }
    }

    private fun sampleMemory(mode: String, iteration: Int) {
        instrumentation.waitForIdleSync()
        Runtime.getRuntime().gc()
        System.runFinalization()
        SystemClock.sleep(300)
        Runtime.getRuntime().gc()
        val runtime = Runtime.getRuntime()
        val heap = (runtime.totalMemory() - runtime.freeMemory()) / 1024
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        Log.i(TAG, "mode=$mode i=$iteration javaKiB=$heap nativeKiB=${Debug.getNativeHeapAllocatedSize() / 1024} pssKiB=${info.totalPss}")
    }

    @Test
    fun measure() {
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("playbackPerf")
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT >= 30 &&
            (mode == PLAYBACK_OFF || mode == PLAYBACK_AUTO))
        val count = args.getString("playbackLoops")?.toInt()?.coerceIn(5, 100) ?: 10
        val db = MediaIndexDatabase.getInstance(context)
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val before = prefs.getString(PLAYBACK_MODE, null)
        val rows = runBlocking { MediaIndexRepository(context, db).getMediaInFolder(folder) }.sortedBy { it.name }
        check(rows.size == 2 && rows.all { it.isVideo && it.duration == 30_000L })
        val target = rows.first()
        val dao = db.playbackHistoryDao()
        val index = db.mediaIndexDao()
        val original = runBlocking { dao.entry(target.id) }
        check(original == null)
        val expected = if (mode == PLAYBACK_AUTO) 6_000L else 0L
        val entry = runBlocking {
            val source = checkNotNull(index.getSyncState("external"))
            val key = checkNotNull(dao.identify(target.id, target.path, target.size, target.dateModified,
                checkNotNull(source.version), source.generation))
            PlaybackHistoryEntry(key, 6_000, 30_000, System.currentTimeMillis(), false)
        }
        try {
            val setting = checkNotNull(mode)
            check(prefs.edit().putString(PLAYBACK_MODE, setting).commit())
            if (expected != 0L) runBlocking { dao.save(entry) }
            FolderMediaRepository.put(folder, rows)
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            for (i in -1..count) {
                val frames = Frames(expected)
                instrumentation.runOnMainSync { monitor.addLifecycleCallback(frames.lifecycle) }
                try {
                    val intent = Intent(context, MediaViewerActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, folder)
                        putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, target.path)
                    }
                    ActivityScenario.launch<MediaViewerActivity>(intent).use {
                        val rendered = frames.ready.await(10, TimeUnit.SECONDS)
                        it.onActivity {
                            check(rendered) { "No target frame at $expected. ${frames.detail()}" }
                            frames.detach()
                        }
                    }
                } finally {
                    instrumentation.runOnMainSync { monitor.removeLifecycleCallback(frames.lifecycle) }
                }
                Log.i(TAG, "mode=$setting i=$i firstMs=${frames.firstMs} targetMs=${frames.targetMs}")
                if (i >= 0 && (i % 5 == 0 || i == count)) sampleMemory(setting, i)
            }
            check(runBlocking { dao.entry(target.id) } == if (expected == 0L) null else entry)
        } finally {
            FolderMediaRepository.invalidate(folder)
            check(prefs.edit().putString(PLAYBACK_MODE, before).commit())
            val key = entry.video
            runBlocking { dao.remove(key.mediaStoreId, key.sourceVersion, key.generationAdded, key.dateModifiedMs, key.sizeBytes) }
        }
    }

    private companion object { const val TAG = "ViewerFrames" }
}
