package org.iurl.litegallery

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.FutureTask

/** Explicitly opt in on a disposable emulator with exactly the 100k photo fixture. */
class FavoriteFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val db by lazy { MediaIndexDatabase.getInstance(context) }
    private val repo by lazy { FavoriteRepository.create(context) }
    private val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"

    private fun <T> main(block: () -> T): T {
        val job = FutureTask<T> { block() }
        instrumentation.runOnMainSync(job)
        return job.get()
    }

    private fun resumed(): Activity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).singleOrNull()

    private fun waitFor(label: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15_000
        while (!main(condition)) {
            check(SystemClock.elapsedRealtime() < until) { "Timeout waiting for $label" }
            SystemClock.sleep(25)
        }
    }

    private fun guard() {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT >= 30 &&
            InstrumentationRegistry.getArguments().getString("favoriteFlow") == "100000")
    }

    private fun prepare(): List<MediaItemSkeleton> {
        guard()
        check(LocalMediaAccess.scope(context).fullLibrary)
        return runBlocking {
            MediaIndexRepository(context).synchronizeIndexIfNeeded()
            check(!db.favoriteDao().hasEntries())
            val album = db.mediaIndexDao().getFolders().single()
            check(album.path == folder && album.itemCount == 100_000)
            db.mediaIndexDao().skeletonPage(folder, Long.MAX_VALUE, 0, 3)
        }
    }

    private fun pager() = (resumed() as? MediaViewerActivity)?.findViewById<ViewPager2>(R.id.viewPager)
    private fun grid() = (resumed() as? GlobalSearchResultsActivity)?.findViewById<RecyclerView>(R.id.recyclerView)
    private fun star() = (resumed() as? MediaViewerActivity)?.findViewById<View>(R.id.favoriteButton)
    private fun selected(item: MediaItemSkeleton) = runBlocking {
        FavoriteEdits.awaitIdle()
        checkNotNull(repo.selection(item)).selected
    }

    private fun viewer(items: List<MediaItemSkeleton>, body: () -> Unit) {
        FolderMediaRepository.handOffToViewer(folder, items)
        val intent = Intent(context, MediaViewerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, folder)
            putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, items.first().path)
            putExtra(MediaViewerActivity.EXTRA_CURRENT_POSITION, 0)
        }
        ActivityScenario.launch<MediaViewerActivity>(intent).use {
            showControls()
            body()
        }
    }

    private fun showControls() {
        waitFor("photo") { (pager()?.adapter?.itemCount ?: 0) > 0 && pager()?.isShown == true }
        onView(withId(R.id.viewPager)).perform(click())
        waitFor("viewer controls") { resumed()?.findViewById<View>(R.id.menuButton)?.isShown == true }
    }

    private fun expectStar(saved: Boolean) {
        waitFor("star=$saved") {
            val button = star() ?: return@waitFor false
            button.isShown && button.isEnabled && button.isSelected == saved &&
                button.contentDescription == context.getString(if (saved) R.string.favorite_remove else R.string.favorite_add)
        }
    }

    private fun expectGrid(count: Int) {
        waitFor("favorites $count") {
            val screen = resumed() as? GlobalSearchResultsActivity ?: return@waitFor false
            val list = grid() ?: return@waitFor false
            check(screen.findViewById<TextView>(R.id.folderTitleTextView).text == context.getString(R.string.favorites_title))
            if (screen.findViewById<View>(R.id.progressBar).isShown || list.hasPendingAdapterUpdates() && count > 0) {
                return@waitFor false
            }
            if (count == 0) {
                val empty = screen.findViewById<TextView>(R.id.folderEmptyTextView)
                empty.isShown && empty.text == context.getString(R.string.favorites_empty)
            } else list.isShown && list.adapter?.itemCount == count && list.childCount > 0
        }
    }

    private fun openFirst(): MediaItemSkeleton {
        return main {
            val list = checkNotNull(grid())
            val first = (list.adapter as MediaAdapter).currentList.first()
            check(checkNotNull(list.findViewHolderForAdapterPosition(0)).itemView.performClick())
            first
        }
    }

    @Test fun fromViewerToHomeUndoAndReturn() {
        val photos = prepare()
        try {
            viewer(photos) {
                expectStar(false)
                main { repeat(3) { check(star()!!.performClick()) } }
                check(selected(photos.first()))
                main { pager()!!.setCurrentItem(1, false) }
                expectStar(false)
                onView(withId(R.id.favoriteButton)).perform(click())
                check(selected(photos[1]))
                main { pager()!!.setCurrentItem(0, false) }
                expectStar(true)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                waitFor("home star") {
                    val home = resumed() as? MainActivity ?: return@waitFor false
                    val button = home.findViewById<View>(R.id.action_favorites) ?: return@waitFor false
                    button.isShown && button.performClick()
                }
                expectGrid(2)
                val first = openFirst()
                showControls()
                expectStar(true)
                main {
                    val rows = pager()!!.adapter as MediaViewerAdapter
                    check(rows.currentList[pager()!!.currentItem].path == first.path)
                    check(star()!!.performClick())
                }
                check(!selected(first))
                onView(withText(R.string.folder_undo)).perform(click())
                check(selected(first))
                expectStar(true)
                main { check(star()!!.performClick()) }
                check(!selected(first))
                main { pager()!!.setCurrentItem(1, false) }
                waitFor("pruned viewer") {
                    val page = pager() ?: return@waitFor false
                    val rows = page.adapter as MediaViewerAdapter
                    rows.itemCount == 1 && page.currentItem == 0 && rows.currentList[0].path != first.path
                }
                expectStar(true)
                main { resumed()!!.finish() }
                expectGrid(1)
                val last = openFirst()
                check(last != first)
                showControls()
                expectStar(true)
                main {
                    check(star()!!.performClick())
                    resumed()!!.finish()
                }
                expectGrid(0)
                check(!selected(last))
                main { resumed()!!.finish() }
            }
        } finally {
            runBlocking {
                FavoriteEdits.awaitIdle()
                for (photo in photos) repo.selection(photo)?.takeIf { it.selected }?.let { repo.set(it, false, 0L) }
            }
        }
    }

    @Test fun customToolbarStillAllowsMenu() {
        val photos = prepare()
        val prefs = context.getSharedPreferences(ActionBarPreferences.PREFS_NAME, 0)
        val previous = prefs.getString(ActionBarPreferences.KEY_VISIBLE, null)
        try {
            prefs.edit().putString(ActionBarPreferences.KEY_VISIBLE, "delete,rename").commit()
            viewer(photos) {
                check(main { star() == null })
                onView(withId(R.id.menuButton)).perform(click())
                onView(withText(R.string.favorite_add)).perform(click())
                check(selected(photos[0]))
            }
        } finally {
            prefs.edit().putString(ActionBarPreferences.KEY_VISIBLE, previous).commit()
            runBlocking {
                FavoriteEdits.awaitIdle()
                repo.selection(photos[0])?.let { repo.set(it, false, 0) }
            }
        }
    }

    // Added only to a verified, empty test collection and removed by marker.
    private fun seed(count: Int, body: () -> Unit) {
        val sample = prepare().first()
        val version = runBlocking { checkNotNull(repo.selection(sample)).identity.sourceVersion }
        val raw = db.openHelper.writableDatabase
        val marker = System.currentTimeMillis()
        try {
            raw.execSQL("""
                INSERT INTO favorites (volumeName, sourceVersion, mediaType, mediaStoreId, generationAdded,
                                       sizeBytes, dateModifiedMs, addedAtMs, state)
                SELECT 'external_primary', ?, mediaType, mediaStoreId, generationAdded,
                       sizeBytes, dateModifiedMs, ?, 'active' FROM media_items
                WHERE folderPath = ? AND generationAdded > 0 LIMIT ?
            """.trimIndent(), arrayOf(version, marker, folder, count))
            db.favoriteChange(count > 0).invoke()
            body()
        } finally {
            raw.execSQL("DELETE FROM favorites WHERE sourceVersion = ? AND addedAtMs = ?", arrayOf(version, marker))
            db.favoriteChange(false).invoke()
        }
    }

    private fun browser() = resumed()?.findViewById<RecyclerView>(R.id.recyclerView)

    private fun options(position: Int): View? =
        browser()?.findViewHolderForAdapterPosition(position)?.itemView?.findViewById(R.id.favoriteOptions)

    private fun expectOptions(position: Int, saved: Boolean) {
        waitFor("favorite options at $position, saved=$saved") {
            val button = options(position) ?: return@waitFor false
            button.isShown && button.isActivated == saved && button.contentDescription == context.getString(
                if (saved) R.string.favorite_saved_options else R.string.favorite_options
            )
        }
    }

    private fun toggle(position: Int, saved: Boolean) {
        expectOptions(position, saved)
        waitFor("interactive grid") {
            val list = browser() ?: return@waitFor false
            list.hasWindowFocus() && !list.isLayoutRequested && !list.hasPendingAdapterUpdates()
        }
        main { check(options(position)!!.performClick()) }
        waitFor("popup") { resumed()?.hasWindowFocus() == false }
        onView(withText(if (saved) R.string.favorite_remove else R.string.favorite_add)).perform(click())
    }

    @Test fun badgesFollowRowsAcrossAlbumSearchAndUndo() {
        prepare()
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val viewMode = prefs.getString("default_view_mode", null)
        val group = prefs.getString("default_group_by", null)
        var added: MediaItemSkeleton? = null
        try {
            prefs.edit().putString("default_view_mode", "grid").putString("default_group_by", "date").commit()
            val intent = Intent(context, FolderViewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
                .putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteGalleryBench")
            ActivityScenario.launch<FolderViewActivity>(intent).use {
                waitFor("grouped album") {
                    val list = browser() ?: return@waitFor false
                    list.adapter is GroupedMediaAdapter && list.adapter!!.itemCount > 100_000 &&
                        !list.hasPendingAdapterUpdates() && options(1)?.isShown == true
                }
                val item = main {
                    check(options(0) == null)
                    val rows = (browser()!!.adapter as GroupedMediaAdapter).currentList
                    (rows[1] as FolderDisplayItem.Media).skeleton
                }
                added = item
                check(db.favoriteWindows.value == null)
                toggle(1, false)
                check(selected(item))
                expectOptions(1, true)
                expectOptions(2, false)
                main { browser()!!.scrollToPosition(90_000) }
                expectOptions(90_000, false)
                main {
                    val list = browser()!!
                    for (i in 0 until list.childCount) {
                        check(list.getChildAt(i).findViewById<View>(R.id.favoriteOptions)?.isActivated != true)
                    }
                    repeat(30) { list.scrollToPosition(it * 2100) }
                    list.scrollToPosition(0)
                }
                expectOptions(1, true)
                expectOptions(2, false)
                main { check(browser()!!.findViewHolderForAdapterPosition(1)!!.itemView.performClick()) }
                showControls()
                expectStar(true)
                main {
                    check(star()!!.performClick())
                    resumed()!!.finish()
                }
                expectOptions(1, false)
                check(!selected(item))
                toggle(1, false)
                expectOptions(1, true)
            }

            prefs.edit().putString("default_view_mode", "list").putString("default_group_by", "none").commit()
            val search = GlobalSearchResultsActivity.createIntent(context, checkNotNull(added).name,
                MediaTypeFilter.IMAGES, null, null, 100_000).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<GlobalSearchResultsActivity>(search).use {
                expectOptions(0, true)
                main {
                    check((grid()!!.adapter as MediaAdapter).currentList.single() == added)
                    val view = grid()!!.findViewHolderForAdapterPosition(0)!!.itemView
                    check(view.findViewById<View>(R.id.fileNameTextView).isShown)
                }
                toggle(0, true)
                expectOptions(0, false)
                check(db.favoriteWindows.value == null)
                onView(withText(R.string.folder_undo)).perform(click())
                expectOptions(0, true)
            }

            prefs.edit().putString("default_view_mode", "detailed").commit()
            ActivityScenario.launch<GlobalSearchResultsActivity>(GlobalSearchResultsActivity.favoritesIntent(context)).use {
                expectGrid(1)
                expectOptions(0, true)
                main { check(grid()!!.findViewById<View>(R.id.resolutionTextView) != null) }
                toggle(0, true)
                expectGrid(0)
                onView(withText(R.string.folder_undo)).perform(click())
                expectGrid(1)
                expectOptions(0, true)
                check(selected(checkNotNull(added)))
            }
        } finally {
            prefs.edit().putString("default_view_mode", viewMode).putString("default_group_by", group).commit()
            runBlocking {
                FavoriteEdits.awaitIdle()
                if (added != null && db.favoriteDao().hasEntries()) {
                    // A delayed provider change may have invalidated the index during a failed run.
                    MediaIndexRepository(context).synchronizeIndexIfNeeded()
                    repo.selection(checkNotNull(added))?.takeIf { it.selected }?.let { repo.set(it, false, 0) }
                }
            }
        }
    }

    @Test fun fastDragOnlyMarksTheSettledSearchWindow() = seed(100_000) {
        val search = GlobalSearchResultsActivity.createIntent(context, "IMG", MediaTypeFilter.IMAGES,
            null, null, 100_000).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<GlobalSearchResultsActivity>(search).use { scenario ->
            expectOptions(1, true)
            val start = SystemClock.uptimeMillis()
            fun motion(action: Int) = scenario.onActivity { screen ->
                val fast = screen.findViewById<FolderFastScrollerView>(R.id.fastScrollerView)
                val down = action == MotionEvent.ACTION_DOWN
                if (down) fast.show()
                val y = if (down) 28f * screen.resources.displayMetrics.density else fast.height * 0.61f
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, fast.width - 10f, y, 0)
                try { check(fast.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            motion(MotionEvent.ACTION_DOWN)
            motion(MotionEvent.ACTION_MOVE)
            var position = -1
            waitFor("fast drag to another window") {
                val list = grid() ?: return@waitFor false
                position = (list.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                if (position !in 50_000..70_000) return@waitFor false
                if (options(position) == null) position++
                options(position)?.isShown == true
            }
            // Hold longer than the debounce. The RecyclerView itself stays IDLE during a thumb drag.
            SystemClock.sleep(400)
            main { check(options(position)!!.isActivated == false) }
            motion(MotionEvent.ACTION_UP)
            expectOptions(position, true)
        }
    }

    @Test fun selectionInFavoritesDoesNotChangeMembership() = seed(100) {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val mode = prefs.getString("default_view_mode", null)
        try {
            prefs.edit().putString("default_view_mode", "detailed").commit()
            ActivityScenario.launch<GlobalSearchResultsActivity>(GlobalSearchResultsActivity.favoritesIntent(context)).use {
                expectGrid(100)
                expectOptions(0, true)
                main {
                    val first = grid()!!.findViewHolderForAdapterPosition(0)!!.itemView
                    check(first.findViewById<View>(R.id.resolutionTextView) != null)
                    check(first.performLongClick())
                    val screen = resumed() as GlobalSearchResultsActivity
                    val bar = screen.findViewById<androidx.appcompat.widget.Toolbar>(R.id.selectionToolbar)
                    check(bar.menu.performIdentifierAction(R.id.action_select_all, 0))
                    check(options(1)!!.performClick())
                    check(bar.title == context.getString(R.string.media_selection_fraction, 99, 100))
                    screen.onBackPressedDispatcher.onBackPressed()
                }
                expectOptions(0, true)
                expectOptions(1, true)
                check(runBlocking { checkNotNull(repo.page()).items.size } == 100)
            }
        } finally {
            prefs.edit().putString("default_view_mode", mode).commit()
        }
    }

    private fun selectionBar() =
        resumed()!!.findViewById<androidx.appcompat.widget.Toolbar>(R.id.selectionToolbar)

    @Test fun batchRemoveKeepsExceptionAndRefreshesCollection() = seed(205) {
        ActivityScenario.launch<GlobalSearchResultsActivity>(GlobalSearchResultsActivity.favoritesIntent(context)).use {
            expectGrid(205)
            expectOptions(0, true)
            val kept = main {
                val list = grid()!!
                val row = (list.adapter as MediaAdapter).currentList.first()
                check(list.findViewHolderForAdapterPosition(0)!!.itemView.performLongClick())
                val menu = selectionBar().menu
                check(!menu.findItem(R.id.action_add_favorites).isVisible)
                check(menu.performIdentifierAction(R.id.action_select_all, 0))
                check(options(0)!!.performClick())
                check(menu.performIdentifierAction(R.id.action_remove_favorites, 0))
                row
            }
            onView(withId(android.R.id.button2)).inRoot(isDialog()).perform(click())
            check(runBlocking { checkNotNull(repo.page()).items.size } == 205)
            main { check(selectionBar().menu.performIdentifierAction(R.id.action_remove_favorites, 0)) }
            onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
            expectGrid(1)
            expectOptions(0, true)
            check(runBlocking { checkNotNull(repo.page()).items.single() } == kept)
        }
    }

    @Test fun batchAddFromSearchRefreshesVisibleStar() {
        val row = prepare().first()
        val search = GlobalSearchResultsActivity.createIntent(context, row.name, MediaTypeFilter.IMAGES,
            null, null, 100_000).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ActivityScenario.launch<GlobalSearchResultsActivity>(search).use {
                expectOptions(0, false)
                main {
                    val list = grid()!!
                    check((list.adapter as MediaAdapter).currentList.single() == row)
                    check(list.findViewHolderForAdapterPosition(0)!!.itemView.performLongClick())
                    check(selectionBar().menu.performIdentifierAction(R.id.action_add_favorites, 0))
                }
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                expectOptions(0, true)
                check(selected(row))
            }
        } finally {
            runBlocking {
                FavoriteEdits.awaitIdle()
                repo.selection(row)?.takeIf { it.selected }?.let { repo.set(it, false, 0) }
            }
        }
    }

    @Test fun collectionSizes() {
        for (count in listOf(0, 100, 10_000, 100_000)) seed(count) {
            val before = SystemClock.elapsedRealtime()
            ActivityScenario.launch<GlobalSearchResultsActivity>(GlobalSearchResultsActivity.favoritesIntent(context)).use {
                expectGrid(count)
                if (count > 0) {
                    waitFor("final statistics") {
                        resumed()?.findViewById<View>(R.id.folderStatsTextView)?.isShown == true
                    }
                    main {
                        val rows = (grid()!!.adapter as MediaAdapter).currentList
                        check(rows.size == count && rows.first().dateModified >= rows.last().dateModified)
                    }
                }
                Log.i("FavoriteFlow", "rows=$count visibleMs=${SystemClock.elapsedRealtime() - before}")
            }
        }
    }

    @Test fun earlyViewerAndGroupedReturn() = seed(100_000) {
        ActivityScenario.launch<GlobalSearchResultsActivity>(GlobalSearchResultsActivity.favoritesIntent(context)).use { screen ->
            var early: MediaItemSkeleton? = null
            waitFor("first favorite page") {
                val list = grid() ?: return@waitFor false
                val adapter = list.adapter as? MediaAdapter ?: return@waitFor false
                if (adapter.itemCount < 2 || list.hasPendingAdapterUpdates()) return@waitFor false
                val row = list.findViewHolderForAdapterPosition(1)?.itemView ?: return@waitFor false
                check(adapter.itemCount < 100_000)
                early = adapter.currentList[1]
                row.performClick()
            }
            waitFor("complete preview handoff") {
                val view = pager() ?: return@waitFor false
                val adapter = view.adapter as MediaViewerAdapter
                if (adapter.itemCount != 100_000) return@waitFor false
                check(adapter.currentList[view.currentItem].path == early!!.path)
                resumed()!!.finish()
                true
            }
            expectGrid(100_000)
            onView(withId(R.id.sortStatusChip)).perform(click())
            onView(withText(R.string.sort_by_name_asc)).perform(click())
            waitFor("sorted collection") {
                val rows = (grid()?.adapter as? MediaAdapter)?.currentList ?: return@waitFor false
                rows.size == 100_000 && rows.first().name < rows.last().name
            }
            onView(withId(R.id.groupStatusChip)).perform(click())
            onView(withText(R.string.group_date)).perform(click())
            waitFor("grouped collection") { grid()?.adapter is GroupedMediaAdapter }
            screen.recreate()
            var expected: FolderDisplayItem.Media? = null
            waitFor("grouped row after rotation") {
                val list = grid() ?: return@waitFor false
                val rows = (list.adapter as? GroupedMediaAdapter)?.currentList ?: return@waitFor false
                if (list.hasPendingAdapterUpdates()) return@waitFor false
                val position = rows.indexOfFirst { it is FolderDisplayItem.Media }
                if (position < 1) return@waitFor false
                expected = rows[position] as FolderDisplayItem.Media
                list.findViewHolderForAdapterPosition(position)?.itemView?.performClick() == true
            }
            waitFor("grouped favorite in Viewer") {
                val view = pager() ?: return@waitFor false
                val rows = view.adapter as MediaViewerAdapter
                if (rows.itemCount != 100_000) return@waitFor false
                check(view.currentItem == expected!!.mediaIndex)
                check(rows.currentList[view.currentItem].path == expected!!.skeleton.path)
                resumed()!!.finish()
                true
            }
            waitFor("grouped return") { grid()?.adapter is GroupedMediaAdapter }
        }
    }

    @Test fun seedForPermissionChange() {
        val sample = prepare().first()
        runBlocking {
            check(repo.set(checkNotNull(repo.selection(sample)), true, 1234))
        }
    }

    @Test fun restoredAccessDisplaysFavorite() {
        guard()
        check(LocalMediaAccess.scope(context).fullLibrary)
        ActivityScenario.launch<GlobalSearchResultsActivity>(GlobalSearchResultsActivity.favoritesIntent(context)).use {
            expectGrid(1)
            expectOptions(0, true)
        }
        runBlocking {
            val saved = checkNotNull(repo.page()).items.single()
            check(saved.path.startsWith("$folder/"))
            val target = checkNotNull(repo.selection(saved))
            val key = target.identity
            check(db.favoriteDao().find(key.volumeName, key.sourceVersion, key.mediaType,
                key.mediaStoreId, key.generationAdded)?.addedAtMs == 1234L)
            check(repo.set(target, false, 0))
        }
    }

    @Test fun limitedAccessDoesNotDisplayCollection() {
        guard()
        check(LocalMediaAccess.scope(context) == LocalMediaAccess.LIMITED)
        check(runBlocking { db.favoriteDao().hasEntries() })
        ActivityScenario.launch<GlobalSearchResultsActivity>(GlobalSearchResultsActivity.favoritesIntent(context)).use {
            waitFor("restricted collection") {
                val screen = resumed() as? GlobalSearchResultsActivity ?: return@waitFor false
                val empty = screen.findViewById<TextView>(R.id.folderEmptyTextView)
                grid()?.isShown == false && empty.isShown && empty.text == context.getString(R.string.favorites_permission)
            }
        }
    }
}
