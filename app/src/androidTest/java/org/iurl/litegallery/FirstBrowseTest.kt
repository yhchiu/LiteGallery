package org.iurl.litegallery

import android.app.Activity
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.GeneralSwipeAction
import androidx.test.espresso.action.Press
import androidx.test.espresso.action.Swipe
import androidx.test.espresso.matcher.ViewMatchers.isRoot
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.text.NumberFormat
import java.util.concurrent.FutureTask

/** Use firstBrowseImages on a fresh pre-granted install, or refreshImages after indexing. */
class FirstBrowseTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun now() = SystemClock.elapsedRealtime()

    private fun <T> onMain(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun resumed(): Activity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).singleOrNull()

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = now() + 120_000
        while (!onMain(condition)) {
            check(now() < deadline) { "Timed out waiting for $label" }
            SystemClock.sleep(16)
        }
    }

    private fun visibleThumbnail(row: View): Boolean {
        val image = row.findViewById<ImageView>(R.id.thumbnailImageView) ?: return false
        return row.isClickable && image.isShown && image.width > 0 && image.drawable is BitmapDrawable
    }

    /** Fresh, fully granted LiteGalleryBench photo fixture. Recreate before Room publishes. */
    @Test
    fun recreateDuringIndexPreview() {
        val expected = InstrumentationRegistry.getArguments().getString("recreateIndexImages")?.toIntOrNull() ?: 0
        assumeTrue(expected >= 1000)
        check(LocalMediaAccess.scope(instrumentation.targetContext).fullLibrary)
        val actions = intArrayOf(R.id.openPhotos, R.id.openVideos, R.id.searchFolders)
        val formatted = NumberFormat.getNumberInstance().format(expected)

        fun awaitPreview() = await("preview with inactive shortcuts") {
            val home = resumed() as? MainActivity ?: return@await false
            val total = home.findViewById<TextView>(R.id.overviewTotal) ?: return@await false
            if (!total.isShown) return@await false
            check(total.text == "…") { "Expected a fresh index still in progress" }
            check(actions.none { home.findViewById<View>(it).isEnabled })
            val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
            (0 until grid.childCount).any { i ->
                val row = grid.getChildAt(i)
                row.findViewById<TextView>(R.id.folderNameTextView)?.text == "LiteGalleryBench" &&
                    visibleThumbnail(row)
            }
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitPreview()
            val db = MediaIndexDatabase.getInstance(instrumentation.targetContext)
            check(db.previews.subscriptionCount.value == 1)
            scenario.recreate()
            awaitPreview()
            check(db.previews.subscriptionCount.value == 1) { "Previous home still collecting previews" }
            await("published counts and shortcuts") {
                val home = resumed() as? MainActivity ?: return@await false
                val total = home.findViewById<TextView>(R.id.overviewTotal) ?: return@await false
                total.isShown && total.text == formatted &&
                    home.findViewById<TextView>(R.id.statPhotos).text == formatted &&
                    actions.all { home.findViewById<View>(it).isEnabled }
            }
            check(db.previews.subscriptionCount.value == 0) { "Preview collector survived publication" }
            check(db.previews.value.isEmpty())
            check(runBlocking { db.mediaIndexDao().getMediaCount() } == expected)
        }
    }

    @Test
    fun browseWhileLoading() {
        val args = InstrumentationRegistry.getArguments()
        val refresh = args.containsKey("refreshImages")
        val expected = args.getString(if (refresh) "refreshImages" else "firstBrowseImages")?.toIntOrNull() ?: 0
        assumeTrue(expected >= 1000)
        val album = "/storage/emulated/0/Pictures/LiteGalleryBench"
        if (refresh) FolderMediaRepository.invalidate(album)
        val started = now()
        ActivityScenario.launch(MainActivity::class.java).use {
            var coverAt = 0L
            var tapAt = 0L
            var selected = ""
            var selectedIndex = -1
            var folder: FolderViewActivity? = null
            var viewer: MediaViewerActivity? = null
            try {
                await("decoded, clickable cover") {
                    val home = resumed() as? MainActivity ?: return@await false
                    val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                    val row = (0 until grid.childCount).map { grid.getChildAt(it) }.firstOrNull {
                        it.findViewById<TextView>(R.id.folderNameTextView)?.text?.toString() == "LiteGalleryBench" &&
                            visibleThumbnail(it)
                    } ?: return@await false
                    coverAt = now()
                    row.performClick()
                }
                if (refresh) {
                    await("complete grid") {
                        folder = resumed() as? FolderViewActivity
                        folder != null && FolderMediaRepository.getCompleteSkeleton(album)?.items?.size == expected
                    }
                    // The expanded album header clips part of the grid. Swipe within its
                    // visible bounds, using the window as the Espresso action target.
                    val rect = onMain {
                        val grid = checkNotNull(folder).findViewById<RecyclerView>(R.id.recyclerView)
                        Rect().also { check(grid.getGlobalVisibleRect(it)) }
                    }
                    val x = rect.exactCenterX()
                    onView(isRoot()).perform(GeneralSwipeAction(
                        Swipe.SLOW,
                        { floatArrayOf(x, rect.top + rect.height() * 0.2f) },
                        { floatArrayOf(x, rect.bottom - rect.height() * 0.08f) },
                        Press.FINGER
                    ))
                    await("refresh in progress") {
                        folder?.findViewById<SwipeRefreshLayout>(R.id.swipeRefresh)?.isRefreshing == true
                    }
                }
                await("decoded thumbnail") {
                    val activity = resumed() as? FolderViewActivity ?: return@await false
                    folder = activity
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    for (i in 0 until grid.childCount) {
                        val row = grid.getChildAt(i)
                        if (!visibleThumbnail(row)) continue
                        val position = grid.getChildAdapterPosition(row)
                        val adapter = grid.adapter ?: continue
                        if (position !in 0 until adapter.itemCount) continue
                        when (adapter) {
                            is MediaAdapter -> {
                                selectedIndex = position
                                selected = adapter.getItem(position).path
                            }
                            is GroupedMediaAdapter -> {
                                val media = adapter.getItem(position) as? FolderDisplayItem.Media ?: continue
                                selectedIndex = media.mediaIndex
                                selected = media.skeleton.path
                            }
                            else -> continue
                        }
                        if (selectedIndex == 0 && (refresh || args.getString("skipFirst") == "true")) continue
                        if (refresh) {
                            check(activity.findViewById<SwipeRefreshLayout>(R.id.swipeRefresh).isRefreshing)
                        }
                        tapAt = now()
                        return@await row.performClick()
                    }
                    false
                }
                fun isSelectedPageVisible(requireComplete: Boolean): Boolean {
                    val activity = resumed() as? MediaViewerActivity ?: return false
                    viewer = activity
                    val pager = activity.findViewById<ViewPager2>(R.id.viewPager)
                    val adapter = pager.adapter as? MediaViewerAdapter ?: return false
                    if (requireComplete && adapter.itemCount != expected) return false
                    if (requireComplete && refresh && pager.currentItem != selectedIndex) return false
                    if (adapter.currentList.getOrNull(pager.currentItem)?.path != selected) return false
                    val page = (pager.getChildAt(0) as RecyclerView)
                        .findViewHolderForAdapterPosition(pager.currentItem)?.itemView ?: return false
                    val image = page.findViewById<ImageView>(R.id.photoImageView)
                    return image.isShown && image.drawable is BitmapDrawable
                }
                await("selected photo") { isSelectedPageVisible(false) }
                val photoAt = now()
                val dao = MediaIndexDatabase.getInstance(instrumentation.targetContext).mediaIndexDao()
                val early = runBlocking { dao.getSyncState("external") == null }
                Log.i("FirstBrowse", "coverMs=${coverAt - started} gridMs=${tapAt - coverAt} " +
                    "photoMs=${photoAt - tapAt} early=$early refresh=$refresh index=$selectedIndex")
                await("same photo in complete album") { isSelectedPageVisible(true) }
                if (refresh) {
                    check(!early && photoAt - tapAt <= 3000) { "Refresh blocked the selected photo" }
                    await("refresh completion") {
                        folder?.findViewById<SwipeRefreshLayout>(R.id.swipeRefresh)?.isRefreshing == false
                    }
                    check(onMain { isSelectedPageVisible(true) })
                }
                val deadline = now() + 120_000
                runBlocking {
                    while (dao.getSyncState("external") == null) {
                        check(now() < deadline) { "Index did not commit" }
                        kotlinx.coroutines.delay(100)
                    }
                    check(dao.getFolders().single { it.path == album }.itemCount == expected)
                }
                if (args.getString("requireEarly") == "true") check(early) { "Photo waited for indexing" }
            } finally {
                onMain {
                    viewer?.finish()
                    folder?.finish()
                }
            }
        }
    }
}
