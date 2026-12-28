package org.iurl.litegallery

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.recyclerview.widget.RecyclerView
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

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

    @Test
    fun indexedScroll() {
        assumeTrue(expected >= 1000)
        val motion = InstrumentationRegistry.getArguments().getString("p0Motion", "short")
        require(motion == "short" || motion == "long")
        val long = motion == "long"
        check(context.resources.displayMetrics.widthPixels == 720)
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
            var distance = 0L
            scenario.onActivity { screen ->
                // Resolve on the installed target so a benchmark can also run against an older build.
                val id = screen.resources.getIdentifier("recyclerView", "id", screen.packageName)
                val grid = screen.findViewById<RecyclerView>(id)
                val rows = when (val adapter = grid.adapter) {
                    is MediaAdapter -> adapter.itemCount
                    is GroupedMediaAdapter ->
                        (adapter.currentList.lastOrNull() as? FolderDisplayItem.Media)?.mediaIndex?.plus(1)
                    else -> null
                }
                check(grid.isShown && rows == expected) { "Expected $expected visible album rows, got $rows" }
                grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        distance += kotlin.math.abs(dy)
                    }
                })
            }
            val frames = "dumpsys gfxinfo ${context.packageName}"
            shell("$frames reset")
            val startY = if (long) 1090 else 1040
            val endY = if (long) 816 else 922
            for ((a, b) in listOf(startY to endY, endY to startY)) {
                repeat(if (long) 30 else 10) {
                    shell("input swipe 360 $a 360 $b 60")
                    SystemClock.sleep(300)
                }
            }
            SystemClock.sleep(1000)
            val report = shell(frames)
            fun number(label: String) = report.lineSequence().first { it.trimStart().startsWith(label) }
                .substringAfter(':').trim().takeWhile { it.isDigit() }.toInt()
            val count = number("Total frames rendered")
            scenario.onActivity { check(distance > 0 && count > 20) }
            val p95 = number("95th percentile")
            val p99 = number("99th percentile")
            val jank = number("Janky frames")
            Log.i("P0Bench", "frames=$count jank=$jank p95Ms=$p95 p99Ms=$p99 distance=$distance " +
                "motion=$motion pssKiB=${android.os.Debug.getPss()}")
        }
    }
}
