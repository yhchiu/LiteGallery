package org.iurl.litegallery

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.FutureTask

/** Opt in on a dedicated, fully granted device with the perf-bench.sh JPEG fixture. */
class SearchPerformanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val count = args.getString("searchImages")?.toIntOrNull() ?: 0
    private fun now() = SystemClock.elapsedRealtime()

    private fun <T> onMain(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun resumed(): Activity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).singleOrNull()

    private fun await(label: String, condition: () -> Boolean) {
        val start = now()
        while (!onMain(condition)) {
            check(now() - start < 120_000) { "Timeout waiting for $label" }
            SystemClock.sleep(16)
        }
    }

    @Test
    fun searchAndOpen() {
        assumeTrue(count >= 1000)
        exerciseResultGrid()
    }

    @Test
    fun fastScrollOpensTheCorrectResultAndReturnsToItsRow() {
        assumeTrue(count == 100_000)
        val context = instrumentation.targetContext
        runBlocking { MediaIndexRepository(context).synchronizeIndexIfNeeded() }
        val intent = GlobalSearchResultsActivity.createIntent(context, "IMG", MediaTypeFilter.ALL,
            null, null, count).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { scenario ->
            fun grid() = (resumed() as? GlobalSearchResultsActivity)?.findViewById<RecyclerView>(R.id.recyclerView)
            await("committed search and layout") {
                val list = grid() ?: return@await false
                list.isShown && !list.isLayoutRequested && !list.hasPendingAdapterUpdates() &&
                    (list.adapter?.itemCount ?: 0) >= count &&
                    resumed()?.findViewById<View>(R.id.folderStatsTextView)?.isShown == true
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { it.dragGridThumbFromTop() }
            var adapterPosition = -1
            var mediaPosition = -1
            var path = ""
            await("jump and open") {
                val list = grid() ?: return@await false
                val first = (list.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                if (first !in 50_000..70_000 || list.hasPendingAdapterUpdates()) return@await false
                val rows = list.adapter
                adapterPosition = first
                when (rows) {
                    is MediaAdapter -> {
                        path = rows.getItem(first).path
                        mediaPosition = first
                    }
                    is GroupedMediaAdapter -> {
                        if (rows.getItem(first) is FolderDisplayItem.Header) adapterPosition++
                        val cell = rows.getItem(adapterPosition) as FolderDisplayItem.Media
                        path = cell.skeleton.path
                        mediaPosition = cell.mediaIndex
                    }
                    else -> return@await false
                }
                list.findViewHolderForAdapterPosition(adapterPosition)?.itemView?.performClick() == true
            }
            await("selected result in Viewer") {
                val viewer = resumed() as? MediaViewerActivity ?: return@await false
                val pager = viewer.findViewById<ViewPager2>(R.id.viewPager)
                val rows = pager.adapter as? MediaViewerAdapter ?: return@await false
                if (rows.itemCount != count || pager.currentItem != mediaPosition) return@await false
                check(rows.currentList[mediaPosition].path == path)
                viewer.finish()
                true
            }
            await("same visible result after return") {
                val row = grid()?.findViewHolderForAdapterPosition(adapterPosition)?.itemView
                row?.getGlobalVisibleRect(Rect()) == true
            }
        }
    }

    /** Freeze the actual result page rather than constructing a Viewer intent in the test. */
    @Test
    fun openFromGridBeforeSecondPage() {
        assumeTrue(count >= 1000)
        val paused = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        MediaIndexRepository.afterFirstSearchPageForTest = {
            paused.complete(Unit)
            withTimeout(60_000L) { resume.await() }
        }
        try {
            exerciseResultGrid {
                check(paused.isCompleted)
                resume.complete(Unit)
            }
        } finally {
            MediaIndexRepository.afterFirstSearchPageForTest = null
            resume.complete(Unit)
        }
    }

    @Test
    fun replacingInitialSearchCancelsItsProducerAndCannotPublishOldResults() {
        assumeTrue(count >= 1000)
        val context = instrumentation.targetContext
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val firstPageCalls = java.util.concurrent.atomic.AtomicInteger()
        MediaIndexRepository.afterFirstSearchPageForTest = {
            firstPageCalls.incrementAndGet()
            started.complete(Unit)
            try {
                release.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled.complete(Unit)
                throw e
            }
        }
        try {
            val intent = GlobalSearchResultsActivity.createIntent(context, "IMG", MediaTypeFilter.ALL,
                null, null, count).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { scenario ->
                await("initial page and editor") {
                    val activity = resumed() as? GlobalSearchResultsActivity ?: return@await false
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    val editor = activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
                        .menu.findItem(R.id.action_search)?.actionView
                    started.isCompleted && editor?.isLaidOut == true && grid.isShown &&
                        grid.adapter?.itemCount == MediaIndexRepository.SEARCH_FIRST_PAGE
                }
                scenario.onActivity { activity ->
                    val toolbar = activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
                    (toolbar.menu.findItem(R.id.action_search).actionView as androidx.appcompat.widget.SearchView)
                        .setQuery("IMG_000100.jpg", true)
                }
                await("replacement and cancellation of initial producer") {
                    val activity = resumed() as? GlobalSearchResultsActivity ?: return@await false
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    cancelled.isCompleted && grid.isShown &&
                        grid.smallResult(1)?.name == "IMG_000100.jpg"
                }
                check(firstPageCalls.get() == 1)
            }
        } finally {
            MediaIndexRepository.afterFirstSearchPageForTest = null
            release.complete(Unit)
        }
    }

    private fun exerciseResultGrid(onEarlyPhoto: (() -> Unit)? = null) {
        val context = instrumentation.targetContext
        val repo = MediaIndexRepository(context)
        runBlocking { repo.synchronizeIndexIfNeeded() }
        val intent = GlobalSearchResultsActivity.createIntent(
            context, "IMG_", MediaTypeFilter.ALL, null, null, count
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val start = now()
        ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use {
            var target = ""
            var viewer: MediaViewerActivity? = null
            var tapAt = 0L
            try {
                await("second thumbnail") {
                    val screen = resumed() as? GlobalSearchResultsActivity ?: return@await false
                    val grid = screen.findViewById<RecyclerView>(R.id.recyclerView)
                    val adapter = grid.adapter as? MediaAdapter ?: return@await false
                    if (adapter.itemCount < 2) return@await false
                    if (onEarlyPhoto != null) check(adapter.itemCount == MediaIndexRepository.SEARCH_FIRST_PAGE)
                    if (onEarlyPhoto == null && args.getString("waitForAll") == "true" &&
                        !screen.findViewById<android.view.View>(R.id.folderStatsTextView).isShown) return@await false
                    val row = grid.findViewHolderForAdapterPosition(1)?.itemView ?: return@await false
                    val thumb = row.findViewById<ImageView>(R.id.thumbnailImageView)
                    if (thumb.drawable !is BitmapDrawable || !thumb.getGlobalVisibleRect(Rect())) return@await false
                    target = adapter.getItem(1).path
                    tapAt = now()
                    row.performClick()
                }
                fun visible(complete: Boolean): Boolean {
                    val activity = resumed() as? MediaViewerActivity ?: return false
                    viewer = activity
                    val pager = activity.findViewById<ViewPager2>(R.id.viewPager)
                    val adapter = pager.adapter as? MediaViewerAdapter ?: return false
                    if (complete && (adapter.itemCount != count || pager.currentItem != 1)) return false
                    if (adapter.currentList.getOrNull(pager.currentItem)?.path != target) return false
                    val page = (pager.getChildAt(0) as RecyclerView)
                        .findViewHolderForAdapterPosition(pager.currentItem)?.itemView ?: return false
                    val photo = page.findViewById<ImageView>(R.id.photoImageView)
                    return photo.isShown && photo.drawable is BitmapDrawable
                }
                await("visible photo") { visible(false) }
                val drawnAt = now()
                val early = onMain { !visible(true) }
                if (onEarlyPhoto != null) {
                    check(early)
                    onEarlyPhoto()
                }
                await("same photo with all search results") { visible(true) }
                Log.i("SearchTest", "rows=$count tapMs=${tapAt-start} photoMs=${drawnAt-tapAt} " +
                    "completeMs=${now()-start} early=$early")
                if (args.getString("requireEarly") == "true") check(early)
            } finally {
                onMain { viewer?.finish() }
            }
        }
    }

    @Test
    fun pausedSearchOpensSecondPhotoAndExtendsViewer() {
        assumeTrue(count >= 1000)
        val context = instrumentation.targetContext
        val repo = MediaIndexRepository(context)
        val key = FolderMediaRepository.newSearchKey()
        runBlocking {
            repo.synchronizeIndexIfNeeded()
            val first = CompletableDeferred<MediaItemSkeleton>()
            val resume = CompletableDeferred<Unit>()
            val load = launch(Dispatchers.IO) {
                val items = ArrayList<MediaItemSkeleton>()
                val query = MediaSearchQuery("IMG_000*", NameMatcher.compile("IMG_000*"))
                check(repo.streamSearchPages(query, "date_desc", { event ->
                    when (event) {
                        is LoadEvent.FirstScreen -> {
                            items.addAll(event.items)
                            first.complete(items[1])
                            resume.await()
                        }
                        is LoadEvent.Progress -> items.addAll(event.deltaItems)
                        is LoadEvent.Failed -> throw event.error
                    }
                }) { true })
                check(items.size == 1000)
                FolderMediaRepository.putSkeleton(key, items)
            }
            try {
                val item = withTimeout(20_000) { first.await() }
                FolderMediaRepository.handOffWhileLoading(key, item, load)
                val intent = Intent(context, MediaViewerActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, item.path)
                    putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, key)
                    putExtra(MediaViewerActivity.EXTRA_CURRENT_POSITION, 1)
                }
                ActivityScenario.launch<MediaViewerActivity>(intent).use {
                    fun selected(size: Int, index: Int): Boolean {
                        val viewer = resumed() as? MediaViewerActivity ?: return false
                        val pager = viewer.findViewById<ViewPager2>(R.id.viewPager)
                        val adapter = pager.adapter as? MediaViewerAdapter ?: return false
                        if (adapter.itemCount != size || pager.currentItem != index ||
                            adapter.currentList.getOrNull(index)?.path != item.path) return false
                        val page = (pager.getChildAt(0) as RecyclerView)
                            .findViewHolderForAdapterPosition(index)?.itemView ?: return false
                        return page.findViewById<ImageView>(R.id.photoImageView).drawable is BitmapDrawable
                    }
                    await("photo before second page") { selected(1, 0) }
                    resume.complete(Unit)
                    await("same photo after second page") { selected(1000, 1) }
                }
            } finally {
                load.cancel()
                FolderMediaRepository.invalidate(key)
            }
        }
    }

    // Final results may include headers. Avoid counting an unbounded, superseded result.
    private fun RecyclerView.smallResult(expected: Int): MediaItemSkeleton? = when (val rows = adapter) {
        is MediaAdapter -> rows.takeIf { it.itemCount == expected }?.getItem(0)
        is GroupedMediaAdapter -> if (rows.itemCount in (expected + 1)..(2 * expected) &&
            rows.currentList.count { it is FolderDisplayItem.Media } == expected
        ) (rows.currentList[1] as? FolderDisplayItem.Media)?.skeleton else null
        else -> null
    }

    @Test
    fun combinedFiltersSurviveRecreationAndSupersededQueries() {
        assumeTrue(count >= 1000)
        val context = instrumentation.targetContext
        val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"
        val intent = GlobalSearchResultsActivity.createIntent(context, "IMG_0001*",
            MediaTypeFilter.IMAGES, null, null, count, SearchDetails(
                folderPath = folder, extension = "JPG", orientation = MediaOrientation.LANDSCAPE
            )).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { scenario ->
            fun complete(expected: Int): Boolean {
                val activity = resumed() as? GlobalSearchResultsActivity ?: return false
                val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                return grid.isShown && grid.smallResult(expected) != null &&
                    activity.findViewById<android.view.View>(R.id.folderStatsTextView).isShown
            }
            await("scoped landscape JPEG results") { complete(100) }
            scenario.recreate()
            await("restored filters") { complete(100) }
            scenario.onActivity { activity ->
                val type = activity.findViewById<android.widget.TextView>(R.id.searchTypeChip)
                check(type.isShown && type.text == activity.getString(R.string.search_chip_type_images))
                check(activity.findViewById<android.view.View>(R.id.searchClearChip).isShown)
                val toolbar = activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
                val search = toolbar.menu.findItem(R.id.action_search).actionView as androidx.appcompat.widget.SearchView
                search.setQuery("IMG*", true)
                search.setQuery("IMG_000100.jpg", true)
            }
            await("latest query") { complete(1) }
            scenario.onActivity { activity ->
                activity.findViewById<android.view.View>(R.id.searchClearChip).performClick()
                check(!activity.findViewById<RecyclerView>(R.id.recyclerView).isShown)
            }
        }
    }

    @Test
    fun firstVisibleEditorAfterRecreationAcceptsNewSubmission() {
        assumeTrue(count >= 1000)
        val intent = GlobalSearchResultsActivity.createIntent(instrumentation.targetContext, "IMG",
            MediaTypeFilter.IMAGES, null, null, count).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { scenario ->
            await("initial grid") {
                val grid = resumed()?.findViewById<RecyclerView>(R.id.recyclerView)
                grid?.isShown == true && grid.adapter?.itemCount == count
            }
            var submitted = false
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            val onCreate = ActivityLifecycleCallback { activity, stage ->
                if (activity !is GlobalSearchResultsActivity || stage != Stage.CREATED) return@ActivityLifecycleCallback
                val toolbar = activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
                toolbar.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        val search = toolbar.menu.findItem(R.id.action_search)?.actionView
                            as? androidx.appcompat.widget.SearchView ?: return true
                        if (!search.isShown || !search.isLaidOut) return true
                        toolbar.viewTreeObserver.removeOnPreDrawListener(this)
                        search.setQuery("IMG_000100.jpg", true)
                        submitted = true
                        return true
                    }
                })
            }
            onMain { monitor.addLifecycleCallback(onCreate) }
            try {
                scenario.recreate()
                await("new submission on first visible frame") {
                    val activity = resumed() as? GlobalSearchResultsActivity ?: return@await false
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    val editor = activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
                        .menu.findItem(R.id.action_search)?.actionView as? androidx.appcompat.widget.SearchView
                    val adapter = grid.adapter as? MediaAdapter ?: return@await false
                    submitted && editor?.query?.toString() == "IMG_000100.jpg" &&
                        grid.isShown && adapter.itemCount == 1 && adapter.getItem(0).name == "IMG_000100.jpg"
                }
            } finally {
                onMain { monitor.removeLifecycleCallback(onCreate) }
            }
        }
    }

    @Test
    fun folderResultsKeepTheirOwnViewerOrderAndClearBackToAlbum() {
        assumeTrue(count >= 1000)
        val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"
        val context = instrumentation.targetContext
        runBlocking { MediaIndexRepository(context).synchronizeIndexIfNeeded() }
        val intent = Intent(context, FolderViewActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
            putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteGalleryBench")
        }
        FolderMediaRepository.invalidate(folder)
        ActivityScenario.launch<FolderViewActivity>(intent).use { scenario ->
            await("complete source folder") {
                FolderMediaRepository.getCompleteSkeleton(folder)?.items?.size == count
            }
            scenario.onActivity { activity ->
                val toolbar = activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
                val action = toolbar.menu.findItem(R.id.action_search)
                check(activity.findViewById<android.view.View>(R.id.searchTypeChip) == null)
                check(action.expandActionView())
                check(activity.findViewById<android.view.View>(R.id.searchTypeChip).isShown)
                check(activity.findViewById<View>(R.id.folderClearFiltersButton) == null)
                (action.actionView as SearchView).setQuery("unmatched_clear_test", true)
            }
            await("clear empty album results") {
                val folderScreen = resumed() as? FolderViewActivity ?: return@await false
                val clear = folderScreen.findViewById<View>(R.id.folderClearFiltersButton) ?: return@await false
                clear.isShown && clear.performClick()
            }
            await("album restored") {
                val folderScreen = resumed() as? FolderViewActivity ?: return@await false
                folderScreen.findViewById<RecyclerView>(R.id.recyclerView).isShown
            }
            scenario.onActivity { activity ->
                val item = activity.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search)
                (item.actionView as SearchView).setQuery("IMG_0001*", true)
            }
            var selected = ""
            await("filtered subset") {
                val folderScreen = resumed() as? FolderViewActivity ?: return@await false
                val grid = folderScreen.findViewById<RecyclerView>(R.id.recyclerView)
                val adapter = grid.adapter as? GroupedMediaAdapter ?: return@await false
                if (adapter.itemCount !in 101..200 ||
                    adapter.currentList.count { it is FolderDisplayItem.Media } != 100) return@await false
                val position = adapter.currentList.indexOfFirst { it is FolderDisplayItem.Media && it.mediaIndex == 1 }
                val row = grid.findViewHolderForAdapterPosition(position)?.itemView ?: return@await false
                selected = (adapter.getItem(position) as FolderDisplayItem.Media).skeleton.path
                row.performClick()
            }
            var viewer: MediaViewerActivity? = null
            try {
                await("filtered viewer") {
                    val activity = resumed() as? MediaViewerActivity ?: return@await false
                    viewer = activity
                    val pager = activity.findViewById<ViewPager2>(R.id.viewPager)
                    val adapter = pager.adapter as? MediaViewerAdapter ?: return@await false
                    adapter.itemCount == 100 && pager.currentItem == 1 && adapter.currentList[1].path == selected
                }
            } finally {
                onMain { viewer?.finish() }
            }
            await("return to folder") { resumed() is FolderViewActivity }
            scenario.onActivity { it.findViewById<android.view.View>(R.id.searchClearChip).performClick() }
            await("clear to complete grid") {
                val activity = resumed() as? FolderViewActivity ?: return@await false
                val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                val adapter = grid.adapter as? GroupedMediaAdapter ?: return@await false
                (adapter.currentList.lastOrNull() as? FolderDisplayItem.Media)?.mediaIndex == count - 1 &&
                    FolderMediaRepository.getCompleteSkeleton(folder)?.items?.size == count
            }
        }
    }

    /** Dedicated fixture only. A nonempty video sample must be supplied for the video case. */
    @Test
    fun homeSubmissionToFirstResults() {
        val mode = args.getString("homeCase")
        assumeTrue(mode == "images" || mode == "videos")
        val videos = mode == "videos"
        val expected = if (videos) args.getString("searchVideos")?.toIntOrNull() ?: 0 else count
        check(expected > 0)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("indexed home album") {
                val home = resumed() as? MainActivity ?: return@await false
                val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                val total = home.findViewById<android.widget.TextView>(R.id.overviewTotal)
                total != null && total.text != "…" && grid.isShown && (0 until grid.childCount).any {
                    grid.getChildAt(it).findViewById<android.widget.TextView>(R.id.folderNameTextView)
                        ?.text?.toString() == "LiteGalleryBench"
                }
            }
            lateinit var search: androidx.appcompat.widget.SearchView
            var expandMs = 0L
            var dispatchMs = 0L
            scenario.onActivity { home ->
                val toolbar = home.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
                val action = toolbar.menu.findItem(R.id.action_search)
                val start = SystemClock.elapsedRealtime()
                check(action.expandActionView())
                expandMs = SystemClock.elapsedRealtime() - start
                search = action.actionView as androidx.appcompat.widget.SearchView
                if (videos) {
                    repeat(2) { check(home.findViewById<android.view.View>(R.id.searchTypeChip).performClick()) }
                } else {
                    search.setQuery("IMG", false)
                }
            }
            // A real user submits after the editor and keyboard have been laid out.
            await("home editor") { search.isShown && search.isLaidOut && !search.isLayoutRequested }
            instrumentation.waitForIdleSync()
            val probe = if (args.getString("traceThumb") == "true") {
                FirstThumbnailProbe(GlobalSearchResultsActivity::class.java, videos)
            } else null
            try {
                scenario.onActivity {
                    probe?.start()
                    val icon = search.findViewById<android.view.View>(androidx.appcompat.R.id.search_mag_icon)
                    val clicked = now()
                    check(icon.performClick())
                    dispatchMs = now() - clicked
                }
                await("complete home search") {
                    val results = resumed() as? GlobalSearchResultsActivity ?: return@await false
                    val grid = results.findViewById<RecyclerView>(R.id.recyclerView)
                    val adapter = grid.adapter as? MediaAdapter ?: return@await false
                    if (!grid.isShown || !results.findViewById<android.view.View>(R.id.folderStatsTextView).isShown) {
                        return@await false
                    }
                    check(adapter.itemCount == expected) { "Expected $expected rows, got ${adapter.itemCount}" }
                    check(adapter.getItem(0).isVideo == videos)
                    val row = grid.findViewHolderForAdapterPosition(0)?.itemView ?: return@await false
                    val thumbnail = row.findViewById<ImageView>(R.id.thumbnailImageView)
                    thumbnail.drawable is BitmapDrawable && thumbnail.getGlobalVisibleRect(Rect())
                }
                if (probe != null) await("first thumbnail frame submitted") { probe.committed }
                Log.i("QuickFilterTest", "expandMs=$expandMs dispatchMs=$dispatchMs")
            } finally {
                onMain {
                    probe?.stop()
                    (resumed() as? GlobalSearchResultsActivity)?.finish()
                }
            }
        }
    }

    /** Instrumentation only. Use the photo and video fixtures described in p0-validation.md. */
    @Test
    fun homeOrAlbumFirstThumbnail() {
        val mode = args.getString("thumbCase")
        assumeTrue(mode in listOf("home", "albumPhotos", "albumVideos"))
        val home = mode == "home"
        val videos = mode == "albumVideos"
        val screen = if (home) MainActivity::class.java else FolderViewActivity::class.java
        val intent = Intent(instrumentation.targetContext, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!home) {
            val album = if (videos) "Movies/LiteGalleryP0Bench" else "Pictures/LiteGalleryBench"
            intent.putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, "/storage/emulated/0/$album")
            intent.putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, album.substringAfter('/'))
        }
        val probe = FirstThumbnailProbe(screen, videos)
        onMain { probe.start() }
        try {
            ActivityScenario.launch<Activity>(intent).use {
                await("visible first frame") { probe.committed }
            }
        } finally {
            onMain { probe.stop() }
        }
    }

    /** Requires an enabled software keyboard, including when an emulator has a hardware keyboard. */
    @Test
    fun homeSearchTransfersFocusAndCollapsesOnReturn() {
        assumeTrue(args.getString("searchIme") == "true" && count >= 1000)
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 30)
        fun keyboardVisible(screen: Activity) = screen.window.decorView.rootWindowInsets
            ?.isVisible(android.view.WindowInsets.Type.ime())
        fun searchItem(screen: Activity) = screen.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
            .menu.findItem(R.id.action_search)
        ActivityScenario.launch(MainActivity::class.java).use {
            await("home menu") {
                val home = resumed() as? MainActivity ?: return@await false
                searchItem(home) != null && home.findViewById<RecyclerView>(R.id.recyclerView).isShown
            }
            val typeChip = onMain {
                val home = checkNotNull(resumed())
                check(home.findViewById<android.view.View>(R.id.searchTypeChip) == null)
                val item = searchItem(home)
                check(item.expandActionView())
                (item.actionView as androidx.appcompat.widget.SearchView).setQuery("IMG_000100.jpg", false)
                checkNotNull(home.findViewById<android.view.View>(R.id.searchTypeChip))
            }
            await("visible home keyboard") {
                val home = resumed() as? MainActivity ?: return@await false
                keyboardVisible(home) == true
            }
            onMain {
                val search = checkNotNull(searchItem(checkNotNull(resumed())).actionView)
                check(search.findViewById<android.view.View>(androidx.appcompat.R.id.search_mag_icon).performClick())
            }
            await("result without keyboard") {
                val result = resumed() as? GlobalSearchResultsActivity ?: return@await false
                val grid = result.findViewById<RecyclerView>(R.id.recyclerView)
                result.hasWindowFocus() && grid.isShown && grid.adapter?.itemCount == 1 &&
                    keyboardVisible(result) == false
            }
            onMain { checkNotNull(resumed()).finish() }
            await("collapsed home without keyboard") {
                val home = resumed() as? MainActivity ?: return@await false
                home.hasWindowFocus() && !searchItem(home).isActionViewExpanded && keyboardVisible(home) == false
            }
            onMain {
                val home = checkNotNull(resumed())
                check(!typeChip.isShown)
                val item = searchItem(home)
                check(item.expandActionView())
                check(home.findViewById<android.view.View>(R.id.searchTypeChip) === typeChip)
                check(item.collapseActionView())
            }
        }
    }

    @Test
    fun emptyResultsCreateOneReusableClearButton() {
        assumeTrue(count >= 1000)
        val intent = GlobalSearchResultsActivity.createIntent(instrumentation.targetContext, "IMG_000100.jpg",
            MediaTypeFilter.IMAGES, null, null, count).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { scenario ->
            await("initial result") {
                val screen = resumed() as? GlobalSearchResultsActivity ?: return@await false
                val grid = screen.findViewById<RecyclerView>(R.id.recyclerView)
                grid.isShown && grid.adapter?.itemCount == 1 && screen.findViewById<View>(R.id.searchTypeChip)?.isShown == true
            }
            scenario.onActivity { check(it.findViewById<View>(R.id.folderClearFiltersButton) == null) }
            var previous: View? = null
            repeat(2) { index ->
                scenario.onActivity {
                    val item = it.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search)
                    (item.actionView as SearchView).setQuery("unmatched_clear_test_$index", true)
                }
                await("empty results and clear action") {
                    val screen = resumed() as? GlobalSearchResultsActivity ?: return@await false
                    val button = screen.findViewById<View>(R.id.folderClearFiltersButton) ?: return@await false
                    if (!button.isShown) return@await false
                    check(previous == null || previous === button)
                    previous = button
                    button.performClick()
                }
                await("cleared prompt") {
                    val screen = resumed() as? GlobalSearchResultsActivity ?: return@await false
                    previous?.isShown == false && screen.findViewById<TextView>(R.id.folderEmptyTextView)
                        .text.toString() == screen.getString(R.string.search_global_media_prompt_subtitle)
                }
            }
        }
    }

    @Test
    fun homeFolderSearchUsesLoadedList() {
        assumeTrue(count >= 1000)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun showsAlbum(): Boolean {
                val home = resumed() as? MainActivity ?: return false
                val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                return grid.isShown && (0 until grid.childCount).any {
                    grid.getChildAt(it).findViewById<android.widget.TextView>(R.id.folderNameTextView)
                        ?.text?.toString() == "LiteGalleryBench"
                }
            }
            await("home album") { showsAlbum() }
            lateinit var search: androidx.appcompat.widget.SearchView
            scenario.onActivity { home ->
                val toolbar = home.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
                val action = toolbar.menu.findItem(R.id.action_search)
                check(action.expandActionView())
                search = action.actionView as androidx.appcompat.widget.SearchView
                val chips = home.findViewById<android.view.View>(R.id.searchTypeChip).parent as android.view.ViewGroup
                check(chips.getChildAt(0).performClick())
                search.setQuery("missing_test_folder", false)
            }
            await("filtered out") { !showsAlbum() }
            if (MediaSourceRegistry.all().isEmpty()) {
                await("clear empty folder search") {
                    val home = resumed() as? MainActivity ?: return@await false
                    val clear = home.findViewById<View>(R.id.homeClearFiltersButton) ?: return@await false
                    clear.isShown && clear.performClick()
                }
                await("restored folders") { showsAlbum() }
            }
            scenario.onActivity { search.setQuery("litegallery*", false) }
            await("folder name match") { showsAlbum() }
        }
    }

    /** An indexed, fully granted fixture with default sort/grouping. No second full result list. */
    @Test
    fun homeQuickFilterMatchesManualQuery() {
        val mode = args.getString("quickCase")
        assumeTrue(mode == "images" || mode == "videos")
        val videos = mode == "videos"
        val expected = if (videos) args.getString("searchVideos")?.toIntOrNull() ?: 0 else count
        check(expected > 0)
        val type = if (videos) MediaTypeFilter.VIDEOS else MediaTypeFilter.IMAGES
        val actionId = if (videos) R.id.openVideos else R.id.openPhotos
        val countId = if (videos) R.id.statVideos else R.id.statPhotos
        val formatted = java.text.NumberFormat.getNumberInstance().format(expected)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("ready shortcut") {
                val home = resumed() as? MainActivity ?: return@await false
                val action = home.findViewById<View>(actionId) ?: return@await false
                action.isShown && action.isEnabled && home.findViewById<TextView>(countId).text == formatted
            }
            var offset = 0
            scenario.onActivity { home ->
                if (args.getString("quickDraft") == "true") {
                    val item = home.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search)
                    check(item.expandActionView())
                    (item.actionView as SearchView).setQuery("missing_file", false)
                    check(home.findViewById<View>(R.id.searchTypeChip).performClick())
                } else if (args.getString("quickScroll") == "true") {
                    // Stress the transition with a scroll and a click in the same main-thread task.
                    home.findViewById<RecyclerView>(R.id.recyclerView).scrollBy(0, 32)
                }
                offset = checkNotNull(home.headerTop())
                Log.i("QuickFilterTest", "tap=$mode offset=$offset")
                check(home.findViewById<View>(actionId).performClick())
            }
            try {
                lateinit var actual: List<MediaItemSkeleton>
                await("complete shortcut results") {
                    val results = resumed() as? GlobalSearchResultsActivity ?: return@await false
                    val grid = results.findViewById<RecyclerView>(R.id.recyclerView)
                    if (!grid.isShown || !results.findViewById<View>(R.id.folderStatsTextView).isShown) {
                        return@await false
                    }
                    actual = (grid.adapter as MediaAdapter).currentList
                    check(actual.size == expected) { "Expected $expected rows, got ${actual.size}" }
                    true
                }
                val query = checkNotNull(HomeSearchQueryFactory.buildGlobalMediaQuery("", type, null, null))
                val repo = MediaIndexRepository(instrumentation.targetContext)
                var checked = 0
                var done = false
                runBlocking {
                    repo.searchMediaStreamed(query, "date_desc").collect { event ->
                        val page = when (event) {
                            is LoadEvent.FirstScreen -> event.items
                            is LoadEvent.Progress -> {
                                done = event.isFinal
                                event.deltaItems
                            }
                            is LoadEvent.Failed -> throw event.error
                        }
                        for (row in page) {
                            check(row.isVideo == videos && actual[checked] == row) { "Mismatch at $checked" }
                            checked++
                        }
                    }
                }
                check(done && checked == expected)
            } finally {
                onMain { (resumed() as? GlobalSearchResultsActivity)?.onBackPressedDispatcher?.onBackPressed() }
            }
            await("same home position") {
                val home = resumed() as? MainActivity ?: return@await false
                val item = home.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search)
                val card = home.findViewById<View>(R.id.heroOverviewCard) ?: return@await false
                home.hasWindowFocus() && !item.isActionViewExpanded && card.isShown && home.headerTop() == offset
            }
        }
    }

    private fun MainActivity.headerTop() = findViewById<RecyclerView>(R.id.recyclerView)
        .findViewHolderForAdapterPosition(0)?.itemView?.top

    @Test
    fun homeFolderShortcutFocusesAndRestoresOrder() {
        assumeTrue(args.getString("quickCase") == "folders" && count >= 1000)
        fun folders(home: MainActivity): List<String> {
            val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
            val adapter = (grid.adapter as ConcatAdapter).adapters.filterIsInstance<FolderAdapter>().single()
            return adapter.currentList.map { it.path }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("home folders") {
                val home = resumed() as? MainActivity ?: return@await false
                val action = home.findViewById<View>(R.id.searchFolders) ?: return@await false
                action.isShown && action.isEnabled && folders(home).any { it.endsWith("/LiteGalleryBench") }
            }
            lateinit var original: List<String>
            lateinit var search: SearchView
            scenario.onActivity { home ->
                original = folders(home)
                val item = home.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search)
                if (args.getString("quickDraft") == "true") {
                    check(item.expandActionView())
                    (item.actionView as SearchView).setQuery("missing_file", false)
                    check(home.findViewById<View>(R.id.searchTypeChip).performClick())
                }
                check(home.findViewById<View>(R.id.searchFolders).performClick())
                check(item.isActionViewExpanded)
                search = item.actionView as SearchView
                check(search.query.isEmpty() && search.queryHint == home.getString(R.string.search_folders_hint))
                check(!home.findViewById<View>(R.id.searchTypeChip).isShown)
            }
            await("folder input") {
                search.isShown && search.hasFocus() && (args.getString("searchIme") != "true" ||
                    android.os.Build.VERSION.SDK_INT < 30 ||
                    search.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true)
            }
            scenario.onActivity { search.setQuery("litegallery*", false) }
            await("only the matching local album and any navigation entries") {
                val home = resumed() as? MainActivity ?: return@await false
                folders(home) == original.filter { MediaSourceRegistry.isManaged(it) || it.endsWith("/LiteGalleryBench") }
            }
            scenario.onActivity { home ->
                check(home.findViewById<View>(R.id.searchFolders).performClick())
                check(search.query.toString() == "litegallery*")
                check(home.findViewById<View>(R.id.searchClearChip).performClick())
            }
            await("restored folder order") {
                val home = resumed() as? MainActivity ?: return@await false
                search.query.isEmpty() && folders(home) == original
            }
        }
    }

    @Test
    fun queries() {
        assumeTrue(count >= 1000)
        val repo = MediaIndexRepository(instrumentation.targetContext)
        runBlocking {
            repo.synchronizeIndexIfNeeded()
            listOf("IMG_", "IMG*", "*.jpg", "IMG_000100.jpg", "no_such_file").forEachIndexed { case, name ->
                val query = MediaSearchQuery(name, NameMatcher.compile(name))
                var first = -1L
                var seen = 0
                var done = false
                val start = now()
                repo.searchMediaStreamed(query, "date_desc").collect { event ->
                    check(!done)
                    when (event) {
                        is LoadEvent.FirstScreen -> {
                            check(first < 0)
                            first = now() - start
                            seen = event.items.size
                        }
                        is LoadEvent.Progress -> {
                            seen += event.deltaItems.size
                            check(first >= 0 && seen == event.totalLoaded)
                            done = event.isFinal
                        }
                        is LoadEvent.Failed -> throw event.error
                    }
                }
                val expected = when (case) { 3 -> 1; 4 -> 0; else -> count }
                check(done && seen == expected) { "Case $case expected $expected got $seen" }
                Log.i("SearchTest", "case=$case rows=$seen firstMs=$first totalMs=${now()-start}")
            }
        }
    }
}
