package org.iurl.litegallery

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Opt in with -e albumImages N after seeding the benchmark album. Uses the default date grid. */
class LargeFolderTest {
    @Test
    fun jumpAcrossDateGroups() {
        val count = InstrumentationRegistry.getArguments().getString("albumImages")?.toIntOrNull() ?: 0
        assumeTrue(count >= 1000)
        val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        FolderMediaRepository.invalidate(folder)
        val intent = Intent(context, FolderViewActivity::class.java)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteGalleryBench")
        ActivityScenario.launch<FolderViewActivity>(intent).use { scenario ->
            val deadline = SystemClock.uptimeMillis() + 120_000
            while (FolderMediaRepository.getCompleteSkeleton(folder) == null) {
                check(SystemClock.uptimeMillis() < deadline) { "Album did not finish loading" }
                SystemClock.sleep(100)
            }
            val items = checkNotNull(FolderMediaRepository.getCompleteSkeleton(folder)).items
            check(items.size == count)
            for (i in 1 until count) check(items[i - 1].dateModified >= items[i].dateModified)
            // Time from requesting an off-screen row until the layout containing it
            // is about to be drawn. The thumbnail decode can finish later.
            for (percent in listOf(99, 10, 90, 25, 75, 50, 95, 0)) {
                val done = CountDownLatch(1)
                scenario.onActivity { activity ->
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    val manager = grid.layoutManager as GridLayoutManager
                    val adapter = grid.adapter as GroupedMediaAdapter
                    var target = (adapter.itemCount - 1) * percent / 100
                    if (adapter.getItem(target) is FolderDisplayItem.Header) target++
                    val media = adapter.getItem(target) as FolderDisplayItem.Media
                    check(media.skeleton == items[media.mediaIndex])
                    val start = SystemClock.uptimeMillis()
                    grid.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                        override fun onPreDraw(): Boolean {
                            val view = manager.findViewByPosition(target) ?: return true
                            if (view.bottom <= 0 || view.top >= grid.height) return true
                            grid.viewTreeObserver.removeOnPreDrawListener(this)
                            Log.i("LargeFolderTest", "items=$count target=$target layoutMs=${SystemClock.uptimeMillis() - start}")
                            done.countDown()
                            return true
                        }
                    })
                    manager.scrollToPositionWithOffset(target, 0)
                }
                check(done.await(10, TimeUnit.SECONDS)) { "Could not reach $percent%" }
                SystemClock.sleep(350)
            }
        }
    }
}
