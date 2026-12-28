package org.iurl.litegallery

import android.content.Intent
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.animation.LinearInterpolator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import com.bumptech.glide.Glide
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Opt in only on the dedicated 720 x 1280, fully granted, photo-only benchmark device. */
class P0RegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val expected = InstrumentationRegistry.getArguments().getString("p0Images")?.toIntOrNull() ?: 0
    private val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"

    @Test
    fun firstIndex() {
        assumeTrue(expected >= 1000)
        val name = "first-index-${UUID.randomUUID()}.db"
        val start = SystemClock.elapsedRealtime()
        val db = Room.databaseBuilder(context, MediaIndexDatabase::class.java, name).build()
        try {
            val folders = runBlocking { MediaIndexRepository(context, db).getFolders() }
            val elapsed = SystemClock.elapsedRealtime() - start
            val album = folders.single()
            check(album.path == folder && album.itemCount == expected && album.imageCount == expected)
            check(runBlocking { db.mediaIndexDao().getMediaCount() } == expected)
            Log.i("P0Bench", "firstIndexMs=$elapsed rows=$expected")
        } finally {
            db.close()
            check(context.deleteDatabase(name))
        }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun withIndexedAlbum(block: (ActivityScenario<FolderViewActivity>) -> Unit) {
        runBlocking { MediaIndexRepository(context).synchronizeIndexIfNeeded() }
        val intent = Intent(context, FolderViewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteGalleryBench")
        ActivityScenario.launch<FolderViewActivity>(intent).use { scenario ->
            val deadline = SystemClock.elapsedRealtime() + 90_000
            while (FolderMediaRepository.getCompleteSkeleton(folder)?.items?.size != expected) {
                check(SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(50)
            }
            SystemClock.sleep(2000)
            block(scenario)
        }
    }

    @Test
    fun switchingGroupingDropsInactiveRowsAndPreservesOrder() {
        assumeTrue(expected >= 1000)
        withIndexedAlbum { scenario ->
            lateinit var grid: RecyclerView
            lateinit var grouped: GroupedMediaAdapter
            lateinit var flat: MediaAdapter
            val source = checkNotNull(FolderMediaRepository.getCompleteSkeleton(folder)).items
            scenario.onActivity { screen ->
                grid = screen.findViewById(R.id.recyclerView)
                grouped = grid.adapter as GroupedMediaAdapter
            }
            fun select(label: Int, ready: () -> Boolean) {
                scenario.onActivity { check(it.findViewById<android.view.View>(R.id.groupStatusChip).performClick()) }
                onView(withText(label)).inRoot(isDialog()).perform(click())
                val deadline = SystemClock.elapsedRealtime() + 15_000
                while (true) {
                    var done = false
                    scenario.onActivity { done = ready() }
                    if (done) return
                    check(SystemClock.elapsedRealtime() < deadline) { "Grouping change timed out" }
                    SystemClock.sleep(50)
                }
            }
            select(R.string.group_none) { grid.adapter is MediaAdapter && grid.adapter?.itemCount == expected }
            scenario.onActivity {
                flat = grid.adapter as MediaAdapter
                check(grouped.itemCount == 0)
                check(flat.getItem(0) == source.first() && flat.getItem(expected - 1) == source.last())
            }
            select(R.string.group_date) { grid.adapter === grouped && grouped.itemCount > expected }
            scenario.onActivity {
                check(flat.itemCount == 0)
                check((grouped.getItem(1) as FolderDisplayItem.Media).skeleton == source.first())
                check((grouped.currentList.last() as FolderDisplayItem.Media).skeleton == source.last())
            }
        }
    }

    /** Keep the destroyed grid reachable like a pending framework callback and
     * evict its snapshot. Only the test asks for collections, outside timing runs. */
    @Test
    fun destroyedAlbumReleasesRows() {
        assumeTrue(expected >= 1000)
        lateinit var grid: RecyclerView
        lateinit var display: WeakReference<List<FolderDisplayItem>>
        lateinit var snapshot: WeakReference<List<MediaItemSkeleton>>
        withIndexedAlbum { scenario ->
            scenario.onActivity { screen ->
                val id = screen.resources.getIdentifier("recyclerView", "id", screen.packageName)
                grid = screen.findViewById(id)
                val rows = (grid.adapter as GroupedMediaAdapter).currentList
                check((rows.last() as FolderDisplayItem.Media).mediaIndex == expected - 1)
                val manager = grid.layoutManager as GridLayoutManager
                manager.spanSizeLookup.getSpanIndex(rows.lastIndex, manager.spanCount)
                display = WeakReference(rows)
                snapshot = WeakReference(checkNotNull(FolderMediaRepository.getCompleteSkeleton(folder)).items)
            }
        }
        instrumentation.waitForIdleSync()
        FolderMediaRepository.invalidate(folder)
        repeat(3) {
            Runtime.getRuntime().gc()
            SystemClock.sleep(1500)
        }
        instrumentation.runOnMainSync { check(grid.adapter == null) }
        val displayRows = display.get()?.size ?: 0
        val snapshotRows = snapshot.get()?.size ?: 0
        Log.i("P0Released", "displayRows=$displayRows snapshotRows=$snapshotRows")
        check(displayRows == 0 && snapshotRows == 0) {
            "Closed grid retained $displayRows display and $snapshotRows source rows after eviction"
        }
    }

    @Test
    fun indexedScroll() {
        assumeTrue(expected >= 1000)
        val motion = InstrumentationRegistry.getArguments().getString("p0Motion", "short")
        require(motion == "short" || motion == "long" || motion == "fixed" || motion == "fixedLong")
        val long = motion == "long" || motion == "fixedLong"
        val probe = if (InstrumentationRegistry.getArguments().getString("p0Probe") == "true") {
            ScrollThumbnailProbe()
        } else null
        check(context.resources.displayMetrics.widthPixels == 720)
        withIndexedAlbum { scenario ->
            var distance = 0L
            lateinit var grid: RecyclerView
            scenario.onActivity { screen ->
                // Resolve on the installed target so a benchmark can also run against an older build.
                val id = screen.resources.getIdentifier("recyclerView", "id", screen.packageName)
                grid = screen.findViewById(id)
                val rows = when (val adapter = grid.adapter) {
                    is MediaAdapter -> adapter.itemCount
                    is GroupedMediaAdapter ->
                        (adapter.currentList.lastOrNull() as? FolderDisplayItem.Media)?.mediaIndex?.plus(1)
                    else -> null
                }
                check(grid.isShown && rows == expected) { "Expected $expected visible album rows, got $rows" }
                if (probe != null) Glide.with(screen).addDefaultRequestListener(probe)
                grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        distance += kotlin.math.abs(dy)
                    }
                })
            }
            val frames = "dumpsys gfxinfo ${context.packageName}"
            fun allocated() = checkNotNull(Debug.getRuntimeStat("art.gc.bytes-allocated")).toLong()
            fun collections() = checkNotNull(Debug.getRuntimeStat("art.gc.gc-count")).toLong()
            val bytes = allocated()
            val gc = collections()
            shell("$frames reset")
            if (motion == "fixed" || motion == "fixedLong") {
                // Equal work without input injection or fling velocity differences.
                val linear = LinearInterpolator()
                val steps = if (long) 30 else 10
                val pixels = if (long) 1200 else 360
                repeat(steps * 2) { step ->
                    val idle = CountDownLatch(1)
                    scenario.onActivity {
                        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                                if (newState != RecyclerView.SCROLL_STATE_IDLE) return
                                recyclerView.removeOnScrollListener(this)
                                idle.countDown()
                            }
                        })
                        grid.smoothScrollBy(0, if (step < steps) pixels else -pixels, linear, 300)
                    }
                    check(idle.await(5, TimeUnit.SECONDS)) { "Scroll $step never settled" }
                    scenario.onActivity {
                        check(distance == (step + 1L) * pixels) { "Unexpected distance $distance" }
                    }
                    SystemClock.sleep(100)
                }
            } else {
                val startY = if (long) 1090 else 1040
                val endY = if (long) 816 else 922
                for ((a, b) in listOf(startY to endY, endY to startY)) {
                    repeat(if (long) 30 else 10) {
                        shell("input swipe 360 $a 360 $b 60")
                        SystemClock.sleep(300)
                    }
                }
            }
            SystemClock.sleep(1000)
            val report = shell(frames)
            fun number(label: String) = report.lineSequence().first { it.trimStart().startsWith(label) }
                .substringAfter(':').trim().takeWhile { it.isDigit() }.toInt()
            val count = number("Total frames rendered")
            scenario.onActivity { check(distance > 0 && count > 20) }
            if (probe != null) scenario.onActivity { probe.report() }
            val p95 = number("95th percentile")
            val p99 = number("99th percentile")
            val jank = number("Janky frames")
            Log.i("P0Bench", "frames=$count jank=$jank p95Ms=$p95 p99Ms=$p99 distance=$distance " +
                "motion=$motion pssKiB=${Debug.getPss()} allocatedBytes=${allocated() - bytes} gc=${collections() - gc}")
            if (InstrumentationRegistry.getArguments().getString("p0Memory") == "true") {
                sampleOpenGrid()
            }
        }
    }

    /** Separate diagnostic with the album still open. Never force GC during scrolling. */
    private fun sampleOpenGrid() {
        val runtime = Runtime.getRuntime()
        for (round in 0..3) {
            if (round > 0) {
                runtime.gc()
                SystemClock.sleep(1500)
            }
            val heap = (runtime.totalMemory() - runtime.freeMemory()) / 1024
            val gc = Debug.getRuntimeStat("art.gc.gc-count")
            Log.i("P0GridMemory", "round=$round heapKiB=$heap pssKiB=${Debug.getPss()} " +
                "nativeKiB=${Debug.getNativeHeapAllocatedSize() / 1024} gc=$gc")
        }
    }
}
