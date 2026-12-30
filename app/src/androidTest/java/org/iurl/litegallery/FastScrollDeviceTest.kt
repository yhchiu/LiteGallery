package org.iurl.litegallery

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.appbar.AppBarLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Opt in with -e fastScrollItems N (LiteGalleryBench) and/or -e fastScrollVideos N
 * (all indexed videos) on a fully granted test device with position memory off.
 */
class FastScrollDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()

    @Test
    fun album() = albumWithHeader(expanded = false)

    @Test
    fun albumBelowVisibleHeader() = albumWithHeader(expanded = true)

    private fun albumWithHeader(expanded: Boolean) {
        val count = args.getString("fastScrollItems")?.toIntOrNull() ?: 0
        assumeTrue(count >= 200)
        val path = "/storage/emulated/0/Pictures/LiteGalleryBench"
        val intent = Intent(context, FolderViewActivity::class.java)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, path)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteGalleryBench")
        ActivityScenario.launch<FolderViewActivity>(intent).use { drag(it, count, expanded) }
    }

    @Test
    fun videoSearch() {
        val count = args.getString("fastScrollVideos")?.toIntOrNull() ?: 0
        assumeTrue(count >= 200)
        runBlocking { MediaIndexRepository(context).getFolders() }
        val intent = GlobalSearchResultsActivity.createIntent(context, "", MediaTypeFilter.VIDEOS, null, null, count)
        ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { drag(it, count) }
    }

    private fun <T : Activity> drag(screen: ActivityScenario<T>, count: Int, expanded: Boolean = false) {
        lateinit var list: RecyclerView
        lateinit var thumb: FolderFastScrollerView
        screen.onActivity {
            list = it.findViewById(R.id.recyclerView)
            thumb = it.findViewById(R.id.fastScrollerView)
            (it.findViewById<View>(R.id.heroContainer).parent as AppBarLayout).setExpanded(expanded, false)
        }
        val deadline = SystemClock.uptimeMillis() + 60_000
        var ready = false
        while (!ready) {
            check(SystemClock.uptimeMillis() < deadline) { "Waiting for $count items" }
            SystemClock.sleep(100)
            screen.onActivity {
                ready = list.isShown && !list.isLayoutRequested && !list.hasPendingAdapterUpdates() &&
                    it.findViewById<View>(R.id.folderStatsTextView).isShown && (list.adapter?.itemCount ?: 0) >= count
            }
        }

        var start = 0L
        var previous = RecyclerView.NO_POSITION
        var previousTop = 0
        var previousProgress = 0f
        var reversals = 0
        var drift = 0
        val visible = Rect()
        fun send(action: Int, progress: Float) {
            val drawn = CountDownLatch(1)
            screen.onActivity {
                val density = thumb.resources.displayMetrics.density
                if (action == MotionEvent.ACTION_DOWN) {
                    start = SystemClock.uptimeMillis()
                    thumb.show()
                    check(thumb.getLocalVisibleRect(visible))
                }
                // Centre of the 48dp thumb at either end of the inset track.
                val center = 28f * density
                val y = center + progress * (visible.bottom - 2 * center)
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, thumb.width - 10f * density, y, 0)
                try { check(thumb.dispatchTouchEvent(event)) } finally { event.recycle() }
                thumb.doOnPreDraw {
                    val layout = list.layoutManager as LinearLayoutManager
                    val first = layout.findFirstVisibleItemPosition()
                    val top = checkNotNull(layout.findViewByPosition(first)).top
                    if (previous != RecyclerView.NO_POSITION) {
                        val direction = if (first != previous) first.compareTo(previous) else previousTop.compareTo(top)
                        if (progress == previousProgress && direction != 0) drift++
                        if (direction * (progress - previousProgress) < 0f) reversals++
                    }
                    previousProgress = progress
                    previous = first
                    previousTop = top
                    drawn.countDown()
                }
                thumb.invalidate()
            }
            check(drawn.await(5, TimeUnit.SECONDS))
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (step in 1..40) {
            send(MotionEvent.ACTION_MOVE, step / 40f)
            if (step % 4 == 0) send(MotionEvent.ACTION_MOVE, step / 40f)
        }
        screen.onActivity {
            val layout = list.layoutManager as LinearLayoutManager
            val last = layout.itemCount - 1
            val bottom = layout.findViewByPosition(last)?.bottom
            val viewport = Rect()
            check(list.getLocalVisibleRect(viewport))
            check(reversals == 0 && drift == 0 && bottom != null &&
                bottom <= viewport.bottom && viewport.bottom == visible.bottom && !list.canScrollVertically(1)) {
                "reversals=$reversals drift=$drift lastFullyVisible=${layout.findLastCompletelyVisibleItemPosition()}/$last " +
                    "bottom=$bottom track=${visible.bottom} viewport=${viewport.bottom}"
            }
        }
        send(MotionEvent.ACTION_UP, 1f)
        // Re-grab in the middle of a section, then reverse and return to the top.
        send(MotionEvent.ACTION_DOWN, 1f)
        send(MotionEvent.ACTION_MOVE, 0.57f)
        send(MotionEvent.ACTION_UP, 0.57f)
        send(MotionEvent.ACTION_DOWN, 0.57f)
        send(MotionEvent.ACTION_MOVE, 0.56f)
        send(MotionEvent.ACTION_MOVE, 0f)
        send(MotionEvent.ACTION_UP, 0f)
        screen.onActivity {
            check(reversals == 0 && drift == 0 && previous == 0 && !list.canScrollVertically(-1)) {
                "reversals=$reversals drift=$drift firstVisible=$previous"
            }
        }
    }
}
