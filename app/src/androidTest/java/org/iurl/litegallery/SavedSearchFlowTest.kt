package org.iurl.litegallery

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isCompletelyDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.containsString
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.FutureTask

/** Opt in only on the disposable 100k fixture. No source media is changed. */
class SavedSearchFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val db by lazy { MediaIndexDatabase.getInstance(context) }
    private val dao by lazy { db.savedSearchDao() }
    private val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"
    private val title = "Rule-" + UUID.randomUUID().toString().take(8)

    private fun fixture(block: () -> Unit) {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT >= 30 &&
            InstrumentationRegistry.getArguments().getString("savedSearch") == "100000")
        check(LocalMediaAccess.scope(context).fullLibrary)
        runBlocking {
            MediaIndexRepository(context).synchronizeIndexIfNeeded()
            val album = db.mediaIndexDao().getFolders().single()
            check(album.path == folder && album.itemCount == 100_000)
            check(dao.labels().isEmpty())
        }
        try {
            block()
            check(runBlocking { db.mediaIndexDao().getMediaCount() } == 100_000)
        } finally {
            runBlocking {
                dao.labels().filter { it.name.startsWith(title) }.forEach {
                    val row = checkNotNull(dao.get(it.id))
                    check(dao.delete(row.id, row.updatedAt) == 1)
                }
            }
        }
    }

    private fun <T> main(block: () -> T): T {
        val job = FutureTask<T> { block() }
        instrumentation.runOnMainSync(job)
        return job.get()
    }

    private fun resumed(): Activity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).singleOrNull()

    private fun waitFor(label: String, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < until) { "Timeout waiting for $label" }
            SystemClock.sleep(40)
        }
    }

    private fun waitUi(label: String, condition: () -> Boolean) = waitFor(label) { main(condition) }
    private fun row(name: String = title) = runBlocking { dao.named(name) }
    private fun toolbar() = resumed()?.findViewById<Toolbar>(R.id.toolbar)
    private fun grid() = resumed()?.findViewById<RecyclerView>(R.id.recyclerView)
    private fun dialogClick(action: Int) = onView(withText(action)).inRoot(isDialog()).perform(click())

    private fun menu(action: Int) {
        waitUi("toolbar") { toolbar()?.isLaidOut == true && toolbar()?.menu?.size() != 0 }
        main { check(toolbar()!!.showOverflowMenu()) }
        onView(withText(action)).perform(click())
    }

    private fun select(name: String = title) {
        waitUi("home") { resumed() is MainActivity && (grid()?.childCount ?: 0) > 0 }
        menu(R.string.saved_searches)
        onView(withText(name)).inRoot(isDialog()).perform(click())
    }

    private fun nameAndSave(name: String) {
        onView(withId(android.R.id.edit)).inRoot(isDialog()).perform(replaceText(name))
        dialogClick(R.string.saved_search_save)
    }

    private fun grouped(): List<FolderDisplayItem.Media>? {
        val grid = grid() ?: return null
        if (!grid.isShown || grid.hasPendingAdapterUpdates()) return null
        return (grid.adapter as? GroupedMediaAdapter)?.currentList?.filterIsInstance<FolderDisplayItem.Media>()
    }

    private fun singleMatch(): Boolean {
        val grid = grid() ?: return false
        if (!grid.isShown || grid.hasPendingAdapterUpdates()) return false
        val item = when (val adapter = grid.adapter) {
            is MediaAdapter -> adapter.currentList.singleOrNull()
            is GroupedMediaAdapter -> if (adapter.itemCount == 2) grouped()?.singleOrNull()?.skeleton else null
            else -> null
        }
        return item?.path == "$folder/IMG_000100.jpg"
    }

    private fun expectTen(): Pair<List<String>, String> {
        waitUi("sorted grouped search") {
            val items = grouped() ?: return@waitUi false
            items.size == 10 && items.first().skeleton.name == "IMG_000100.jpg" &&
                items.last().skeleton.name == "IMG_000109.jpg" &&
                resumed()!!.findViewById<TextView>(R.id.sortStatusChip).text ==
                    context.getString(R.string.folder_sort_chip_name_asc)
        }
        return main {
            grouped()!!.map { it.skeleton.path } to
                resumed()!!.findViewById<TextView>(R.id.folderStatsTextView).text.toString()
        }
    }

    @Test fun saveReopenViewEditAndDelete() = fixture {
        val filters = SearchFilterState(MediaTypeFilter.IMAGES, sizeRangeBytes = 1L..Long.MAX_VALUE,
            details = SearchDetails(extension = "jpg"))
        val query = "IMG_00010*.jpg"
        val intent = GlobalSearchResultsActivity.createIntent(context, query, filters, 100_000)
        val direct = ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use {
            waitUi("first results") { grid()?.adapter?.itemCount == 10 }
            onView(withId(R.id.sortStatusChip)).perform(click())
            dialogClick(R.string.sort_by_name_asc)
            onView(withId(R.id.groupStatusChip)).perform(click())
            dialogClick(R.string.group_type)
            val expected = expectTen()
            menu(R.string.save_search)
            nameAndSave(title)
            waitFor("saved rule") { row() != null }
            check(row()!!.decode() == SavedSearchDefinition(query, filters, "name_asc", FolderGroupBy.TYPE))
            expected
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            select()
            dialogClick(R.string.saved_search_open)
            check(expectTen() == direct)
            waitUi("open second match") {
                val grid = grid() ?: return@waitUi false
                grid.findViewHolderForAdapterPosition(2)?.itemView?.performClick() == true
            }
            waitUi("viewer identity and order") {
                val screen = resumed() as? MediaViewerActivity ?: return@waitUi false
                val pager = screen.findViewById<ViewPager2>(R.id.viewPager)
                val adapter = pager.adapter as? MediaViewerAdapter ?: return@waitUi false
                if (adapter.itemCount != 10) return@waitUi false
                check(pager.currentItem == 1 && adapter.currentList.map { it.path } == direct.first)
                screen.finish()
                true
            }
            check(expectTen() == direct)
            val original = row()!!
            main {
                val search = toolbar()!!.menu.findItem(R.id.action_search).actionView as SearchView
                search.setQuery("IMG_000100.jpg", true)
            }
            waitUi("edited search") { grouped()?.size == 1 }
            check(row() == original)
            menu(R.string.save_search)
            onView(withId(android.R.id.edit)).inRoot(isDialog()).check(matches(withText(title)))
            nameAndSave(title + "Copy")
            waitFor("copy") { row(title + "Copy") != null }
            check(row() == original)
            menu(R.string.save_search)
            dialogClick(R.string.saved_search_save)
            check(row() == original)
            dialogClick(R.string.overwrite)
            waitFor("overwrite") { row()?.decode()?.nameQuery == "IMG_000100.jpg" }
            check(row()!!.id == original.id)
            main { resumed()!!.finish() }
            select()
            dialogClick(R.string.rename)
            nameAndSave(title + "New")
            waitFor("rename") { row(title + "New")?.id == original.id }
            select(title + "New")
            dialogClick(R.string.delete)
            check(row(title + "New") != null)
            dialogClick(R.string.delete)
            waitFor("remove rule only") { row(title + "New") == null }
            check(row(title + "Copy") != null)
        }
    }

    @Test fun folderScopeAndUnavailableRules() = fixture {
        val intent = Intent(context, FolderViewActivity::class.java)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteGalleryBench")
        ActivityScenario.launch<FolderViewActivity>(intent).use {
            waitUi("album") { (grid()?.adapter?.itemCount ?: 0) >= 100_000 }
            main { check(toolbar()!!.menu.findItem(R.id.action_search).expandActionView()) }
            waitUi("folder editor") {
                val editor = toolbar()?.menu?.findItem(R.id.action_search)?.actionView as? SearchView
                editor?.isLaidOut == true && editor.hasFocus()
            }
            main {
                val item = toolbar()!!.menu.findItem(R.id.action_search)
                (item.actionView as SearchView).setQuery("IMG_000100.jpg", true)
            }
            waitUi("filtered album") { singleMatch() }
            menu(R.string.save_search)
            nameAndSave(title)
            waitFor("saved folder") { row() != null }
        }
        val original = row()!!
        val rule = checkNotNull(original.decode())
        check(rule.filters.details.folderPath == folder && rule.nameQuery == "IMG_000100.jpg")
        val missing = rule.inFolder(folder + "-detached")
        // Simulate a folder disappearing after the result activity received its intent.
        val detached = GlobalSearchResultsActivity.savedIntent(context, title + "Missing", missing, 100_000)
        ActivityScenario.launch<GlobalSearchResultsActivity>(detached).use {
            waitUi("missing folder") {
                resumed()?.findViewById<TextView>(R.id.folderEmptyTextView)?.isShown == true
            }
            onView(withText(SearchFilterUi.moreLabel(context, missing.filters.details))).perform(click())
            onView(withText(R.string.saved_search_folder_missing)).inRoot(isDialog()).check(matches(isDisplayed()))
            dialogClick(R.string.ok)
            menu(R.string.save_search)
            dialogClick(R.string.saved_search_save)
            waitFor("scope preserved") { row(title + "Missing")?.decode() == missing }
        }
        runBlocking {
            dao.insert(original.copy(id = 0, name = title + "Future", definitionVersion = 999))
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            select(title + "Future")
            onView(withText(R.string.saved_search_invalid)).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText(R.string.saved_search_open)).inRoot(isDialog()).check(doesNotExist())
            dialogClick(R.string.cancel)
            check(row(title + "Future")!!.definitionVersion == 999)
            select(title + "Missing")
            onView(withText(R.string.saved_search_open)).inRoot(isDialog()).check(doesNotExist())
            dialogClick(R.string.saved_search_reassign)
            onView(withText(folder)).inRoot(isDialog()).perform(click())
            dialogClick(R.string.ok)
            waitFor("reassigned") { row(title + "Missing")?.decode() == rule }
            select()
            dialogClick(R.string.saved_search_open)
            waitUi("reopened scoped result") {
                resumed() is GlobalSearchResultsActivity && singleMatch()
            }
            main { resumed()!!.finish() }
        }
    }

    @Test fun homeCategoryFiltersRemainSaveableAndGrouped() = fixture {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitUi("size shortcut") { resumed()?.findViewById<View>(R.id.openLargeFiles)?.isEnabled == true }
            onView(withId(R.id.openLargeFiles)).perform(click())
            dialogClick(R.string.search_chip_size_gib)
            waitUi("large files") { resumed() is GlobalSearchResultsActivity && toolbar()?.isLaidOut == true }
            menu(R.string.save_search)
            nameAndSave(title)
            waitFor("size rule") { row() != null }
            val saved = row()!!
            check(saved.decode() == SavedSearchDefinition("",
                SearchFilterState(sizeRangeBytes = 1073741824L..Long.MAX_VALUE), "date_desc", FolderGroupBy.NONE))
            main { resumed()!!.finish() }
            waitUi("home") { resumed() is MainActivity }
            val previous = java.time.YearMonth.now().minusMonths(1)
            menu(R.string.modified_timeline)
            for (direction in listOf(R.string.modified_previous, R.string.modified_next)) {
                onView(withText(direction)).inRoot(isDialog()).check(matches(isCompletelyDisplayed())).perform(click())
            }
            dialogClick(R.string.modified_previous)
            dialogClick(R.string.ok)
            waitUi("timeline") { resumed() is GlobalSearchResultsActivity && toolbar()?.isLaidOut == true }
            menu(R.string.save_search)
            nameAndSave(title + "Month")
            waitFor("month rule") { row(title + "Month") != null }
            val month = checkNotNull(row(title + "Month")?.decode())
            check(month.group == FolderGroupBy.DATE && month.sort == "date_desc")
            check(month.filters.dateRange == MediaCategories.range(previous, java.time.ZoneId.systemDefault()))
            main { resumed()!!.finish() }
            waitUi("home again") { resumed() is MainActivity }
            select()
            dialogClick(R.string.smart_album_show)
            waitFor("large file shortcut") { row()?.showAsAlbum == true }
            menu(R.string.album_library_title)
            albumPage(1)
            onView(withId(R.id.albumName)).perform(click())
            waitUi("reopened size shortcut") {
                resumed() is GlobalSearchResultsActivity && resumed()?.findViewById<TextView>(R.id.searchSizeChip)
                    ?.text == context.getString(R.string.search_chip_size_gib)
            }
            main { resumed()!!.finish() }
            albumPage(1)
            main { resumed()!!.finish() }
        }
    }

    private fun albumPage(count: Int, position: Int = 0) {
        waitUi("album page $count") {
            val screen = resumed() as? AlbumLibraryActivity ?: return@waitUi false
            val list = screen.findViewById<RecyclerView>(R.id.albumItems)
            list.isShown && !list.hasPendingAdapterUpdates() && list.adapter?.itemCount == count &&
                list.findViewHolderForAdapterPosition(position) != null
        }
    }

    private fun albumEmpty() {
        waitUi("no shortcuts") {
            val screen = resumed() as? AlbumLibraryActivity ?: return@waitUi false
            val status = screen.findViewById<TextView>(R.id.status)
            status.isShown && status.text == context.getString(R.string.album_library_empty)
        }
    }

    @Test fun albumShortcutLifecycle() = fixture {
        val rule = SavedSearchDefinition("IMG_00010*.jpg", SearchFilterState(MediaTypeFilter.IMAGES),
            "name_asc", FolderGroupBy.TYPE).inFolder(folder)
        val saved = runBlocking { (SavedSearchStore(db).save(title, rule) as SavedSearchStore.Result.Saved).row }
        ActivityScenario.launch(MainActivity::class.java).use {
            select()
            dialogClick(R.string.smart_album_show)
            waitFor("shown as album") { row()?.showAsAlbum == true }
            menu(R.string.album_library_title)
            albumPage(1)
            onView(withId(R.id.albumSummary)).check(matches(withText(containsString(rule.nameQuery))))
            onView(withText(containsString(folder))).check(doesNotExist())
            onView(withId(R.id.albumName)).perform(click())
            expectTen()
            main {
                val search = toolbar()!!.menu.findItem(R.id.action_search).actionView as SearchView
                search.setQuery("IMG_000100.jpg", true)
            }
            waitUi("temporary album search") { singleMatch() }
            check(row()!!.decode() == rule)
            menu(R.string.save_search)
            dialogClick(R.string.saved_search_save)
            dialogClick(R.string.overwrite)
            waitFor("edited smart album") { row()?.decode()?.nameQuery == "IMG_000100.jpg" }
            check(row()?.id == saved.id && row()?.showAsAlbum == true)
            main { resumed()!!.finish() }
            albumPage(1)
            waitUi("updated album description") {
                resumed()?.findViewById<TextView>(R.id.albumSummary)?.text?.contains("IMG_000100.jpg") == true
            }
            onView(withId(R.id.albumOptions)).perform(click())
            dialogClick(R.string.rename)
            val renamed = title + "New"
            nameAndSave(renamed)
            waitUi("renamed shortcut") {
                resumed()?.findViewById<TextView>(R.id.albumName)?.text == renamed
            }
            onView(withId(R.id.albumOptions)).perform(click())
            dialogClick(R.string.smart_album_hide)
            albumEmpty()
            check(row(renamed)?.id == saved.id && row(renamed)?.showAsAlbum == false)
            onView(withId(R.id.statusAction)).perform(click())
            onView(withText(renamed)).inRoot(isDialog()).perform(click())
            dialogClick(R.string.smart_album_show)
            albumPage(1)
            onView(withId(R.id.albumOptions)).perform(click())
            dialogClick(R.string.delete)
            check(row(renamed)?.id == saved.id)
            dialogClick(R.string.delete)
            albumEmpty()
            check(row(renamed) == null)
            main { resumed()!!.finish() }
            waitUi("back to Home") { resumed() is MainActivity }
        }
    }

    @Test fun albumRechecksScopeAndForwardsResultAcrossRecreation() = fixture {
        val rule = SavedSearchDefinition("IMG_000100.jpg", SearchFilterState(), "date_desc", FolderGroupBy.NONE)
        val id = runBlocking {
            dao.insert(SavedSearch(name = title, definitionVersion = 1,
                definitionJson = SavedSearchCodec.encode(rule.inFolder(folder + "-detached")),
                showAsAlbum = true, updatedAt = 7))
        }
        val intent = AlbumLibraryActivity.createIntent(context, 100_000)
        ActivityScenario.launch(MainActivity::class.java).use { home ->
            var returned: ActivityResult? = null
            home.onActivity {
                it.activityResultRegistry.register(title, ActivityResultContracts.StartActivityForResult()) { result ->
                    returned = result
                }.launch(intent)
            }
            albumPage(1)
            var updated = false
            main {
                val list = resumed()!!.findViewById<RecyclerView>(R.id.albumItems)
                list.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                    override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                        updated = true
                    }
                })
            }
            onView(withId(R.id.albumName)).perform(click())
            onView(withText(R.string.saved_search_open)).inRoot(isDialog()).check(doesNotExist())
            dialogClick(R.string.saved_search_reassign)
            onView(withText(folder)).inRoot(isDialog()).perform(click())
            dialogClick(R.string.ok)
            waitFor("fixed album scope") { row()?.decode() == rule.inFolder(folder) }
            check(row()?.id == id && row()?.showAsAlbum == true)
            waitUi("updated scope revision") { updated }
            albumPage(1)
            onView(withId(R.id.albumName)).perform(click())
            waitUi("reassigned album result") { resumed() is GlobalSearchResultsActivity && singleMatch() }
            // Return the real contract without mutating a fixture photo.
            main {
                val results = checkNotNull(resumed())
                results.setResult(Activity.RESULT_OK, Intent().putExtra(MediaViewerActivity.RESULT_MEDIA_CHANGED, true))
                results.finish()
            }
            albumPage(1)
            val previous = main { (resumed() as AlbumLibraryActivity).also { it.recreate() } }
            waitUi("new album library instance") { resumed() is AlbumLibraryActivity && resumed() !== previous }
            albumPage(1)
            main { resumed()!!.finish() }
            waitUi("forwarded result") { resumed() is MainActivity && returned != null }
            val result = main { checkNotNull(returned) }
            check(result.resultCode == Activity.RESULT_OK)
            check(result.data?.getBooleanExtra(MediaViewerActivity.RESULT_MEDIA_CHANGED, false) == true)
        }
    }

    @Test fun pagedAlbumsSurviveRecreationAndUnreadableRulesCanBeUnpinned() = fixture {
        val json = SavedSearchCodec.encode(SavedSearchDefinition(
            "IMG", SearchFilterState(), "date_desc", FolderGroupBy.NONE))
        val futureName = title + "Future"
        runBlocking {
            for (i in 0 until 32) {
                dao.insert(SavedSearch(name = title + i, definitionVersion = 1, definitionJson = json,
                    showAsAlbum = true, rank = i.toLong(), updatedAt = 1))
            }
            dao.insert(SavedSearch(name = futureName, definitionVersion = 999, definitionJson = "future",
                showAsAlbum = true, rank = 32, updatedAt = 1))
            dao.insert(SavedSearch(name = title + "Hidden", definitionVersion = 1, definitionJson = json,
                showAsAlbum = false, rank = -1, updatedAt = 1))
        }
        val intent = AlbumLibraryActivity.createIntent(context, 100_000)
        ActivityScenario.launch<AlbumLibraryActivity>(intent).use { screen ->
            albumPage(32)
            onView(withId(R.id.nextPage)).perform(click())
            albumPage(1)
            screen.recreate()
            albumPage(1)
            onView(withText(futureName)).perform(click())
            onView(withText(R.string.saved_search_invalid)).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText(R.string.saved_search_open)).inRoot(isDialog()).check(doesNotExist())
            dialogClick(R.string.smart_album_hide)
            albumPage(32)
            val future = checkNotNull(row(futureName))
            check(!future.showAsAlbum && future.definitionVersion == 999 && future.definitionJson == "future")
            check(!main { resumed()!!.findViewById<View>(R.id.pages).isShown })
        }
    }

    @Test fun limitedAccessHidesFolderAndKeepsRule() {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT >= 34 &&
            InstrumentationRegistry.getArguments().getString("savedLimited") == "100000")
        check(LocalMediaAccess.scope(context) == LocalMediaAccess.LIMITED)
        val rule = SavedSearchDefinition("IMG", SearchFilterState(), "date_desc", FolderGroupBy.NONE)
            .inFolder(folder)
        val saved = runBlocking {
            check(dao.labels().isEmpty())
            val store = SavedSearchStore(db)
            val row = (store.save(title, rule) as SavedSearchStore.Result.Saved).row
            check(store.setAlbum(row, true))
            checkNotNull(dao.get(row.id))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                menu(R.string.saved_searches)
                onView(withText(title)).inRoot(isDialog()).perform(click())
                val warning = context.getString(R.string.saved_search_folder_help)
                onView(withText(containsString(warning))).inRoot(isDialog()).check(matches(isDisplayed()))
                onView(withText(containsString(folder))).inRoot(isDialog()).check(doesNotExist())
                onView(withText(R.string.saved_search_open)).inRoot(isDialog()).check(doesNotExist())
                onView(withText(R.string.saved_search_reassign)).inRoot(isDialog()).check(doesNotExist())
                dialogClick(R.string.cancel)
                check(row() == saved)
                menu(R.string.album_library_title)
                albumPage(1)
                onView(withText(containsString(folder))).check(doesNotExist())
                onView(withId(R.id.albumName)).perform(click())
                onView(withText(containsString(warning))).inRoot(isDialog()).check(matches(isDisplayed()))
                onView(withText(containsString(folder))).inRoot(isDialog()).check(doesNotExist())
                onView(withText(R.string.saved_search_open)).inRoot(isDialog()).check(doesNotExist())
                dialogClick(R.string.cancel)
                check(row() == saved)
                main { resumed()!!.finish() }
            }
        } finally {
            runBlocking { check(dao.delete(saved.id, saved.updatedAt) == 1) }
        }
    }
}
