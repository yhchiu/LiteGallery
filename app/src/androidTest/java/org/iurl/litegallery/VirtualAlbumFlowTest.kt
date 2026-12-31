package org.iurl.litegallery

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.test.espresso.Espresso.onView
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.viewpager2.widget.ViewPager2
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.FutureTask

/** Only on the disposable 100k JPEG fixture. Do not modify any media. */
class VirtualAlbumFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"

    private fun <T> main(block: () -> T): T {
        val result = FutureTask<T> { block() }
        instrumentation.runOnMainSync(result)
        return result.get()
    }

    private fun screen() = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).singleOrNull()
    private fun grid() = screen()?.findViewById<RecyclerView>(R.id.recyclerView)
    private fun bar() = screen()?.findViewById<Toolbar>(R.id.selectionToolbar)
    private fun row(index: Int) = grid()?.findViewHolderForAdapterPosition(index)?.itemView
    private fun button(index: Int) = row(index)?.findViewById<FavoriteOptionsView>(R.id.favoriteOptions)

    private fun await(label: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 25_000
        while (!main(condition)) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for $label" }
            SystemClock.sleep(30)
        }
    }

    private fun ready() = grid()?.let { it.isShown && !it.hasPendingAdapterUpdates() &&
        !it.isLayoutRequested && it.childCount > 0 &&
        screen()?.findViewById<View>(R.id.folderStatsTextView)?.isShown == true } == true

    private fun action(id: Int) = check(bar()!!.menu.performIdentifierAction(id, 0))

    private fun fixture(view: String, group: String, body: () -> Unit) {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") &&
            InstrumentationRegistry.getArguments().getString("manualFlow") == "100000")
        check(LocalMediaAccess.scope(context).fullLibrary)
        runBlocking {
            MediaIndexRepository(context).synchronizeIndexIfNeeded()
            val album = MediaIndexDatabase.getInstance(context).mediaIndexDao().getFolders().single()
            check(album.path == folder && album.imageCount == 100_000 && album.itemCount == 100_000)
        }
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val previousView = prefs.getString("default_view_mode", null)
        val previousGroup = prefs.getString("default_group_by", null)
        check(runBlocking { !db.albumDao().hasAlbums() && !db.favoriteDao().hasEntries() })
        try {
            prefs.edit().putString("default_view_mode", view).putString("default_group_by", group).commit()
            body()
        } finally {
            runBlocking {
                db.albumDao().choices(32, 0).filter { it.name.startsWith(title) }
                    .forEach { VirtualAlbumRepository(db).delete(it) }
            }
            prefs.edit().putString("default_view_mode", previousView)
                .putString("default_group_by", previousGroup).commit()
        }
    }

    private val db by lazy { MediaIndexDatabase.getInstance(context) }
    private val title = "Manual-" + UUID.randomUUID().toString().take(8)
    private fun dialog(res: Int) = onView(withText(res)).inRoot(isDialog()).perform(click())
    private fun confirm() = onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
    private fun name(value: String) {
        onView(withId(android.R.id.edit)).inRoot(isDialog()).perform(replaceText(value))
        confirm()
    }
    private fun loaded(count: Int) = await("$count rows") {
        ready() && grid()?.adapter?.itemCount == count && button(0)?.isShown == true && bar()?.isShown != true
    }
    private fun album(name: String) = await("album $name") {
        val list = screen()?.findViewById<RecyclerView>(R.id.albumItems)
        val first = list?.findViewHolderForAdapterPosition(0)?.itemView
        first?.findViewById<android.widget.TextView>(R.id.albumName)?.text == name
    }

    /** Install successive v11 builds over the same disposable fixture, keeping their app data. */
    @Test fun releaseSwitchesPreserveCollections() {
        val step = InstrumentationRegistry.getArguments().getString("albumRollback")
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT >= 30 &&
            step in listOf("seed", "smart", "large", "manual", "all", "restore"))
        check(LocalMediaAccess.scope(context).fullLibrary)
        val smart = step != "smart" && step != "all"
        val edits = step != "manual" && step != "all"
        val large = step != "large" && step != "all"
        val name = "Rollback fixture"
        val definition = SavedSearchDefinition("IMG_00010*.jpg", SearchFilterState(), "date_desc", FolderGroupBy.NONE)
        val albums = VirtualAlbumRepository(db)
        val rules = SavedSearchStore(db)
        val (album, rule) = runBlocking {
            MediaIndexRepository(context).synchronizeIndexIfNeeded()
            val index = db.mediaIndexDao()
            val source = index.getFolders().single()
            check(source.path == folder && source.imageCount == 100_000 && source.itemCount == 100_000)
            val row = index.skeletonPage(folder, Long.MAX_VALUE, 0, 1).single()
            if (step == "seed") {
                check(!db.albumDao().hasAlbums() && db.savedSearchDao().labels().isEmpty())
                val saved = (rules.save(name, definition) as SavedSearchStore.Result.Saved).row
                check(rules.setAlbum(saved, true))
                val target = checkNotNull(albums.save(name))
                val selection = MediaSelection(SelectionScope(listOf(row), FolderDisplayStats(1, row.size, 0),
                    0, LocalMediaAccess.scope(context), db.publishedRevision.get()))
                selection.selectAll(true)
                BatchActionRunner.create(context).change(selection, true, target) {}
            }
            val target = checkNotNull(db.albumDao().named(name))
            val saved = checkNotNull(db.savedSearchDao().named(name))
            check(saved.showAsAlbum && saved.decode() == definition)
            check(FavoriteRepository.create(context).page(albumId = target.id)?.items?.single()?.path == row.path)
            target to saved
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            await("home") {
                val total = screen()?.findViewById<android.widget.TextView>(R.id.overviewTotal)
                total != null && total.text != "…" && screen()?.findViewById<View>(R.id.openLargeFiles)?.isEnabled == large
            }
        }
        val library = AlbumLibraryActivity.createIntent(context, 100_000)
        ActivityScenario.launch<AlbumLibraryActivity>(library).use {
            await("album switches") {
                val activity = screen() ?: return@await false
                val list = activity.findViewById<RecyclerView>(R.id.albumItems)
                val item = list.findViewHolderForAdapterPosition(0)?.itemView ?: return@await false
                val menu = activity.findViewById<Toolbar>(R.id.toolbar).menu
                list.adapter?.itemCount == (if (smart) 2 else 1) &&
                    activity.findViewById<View>(R.id.addAlbum).isShown == (edits || smart) &&
                    (0 until menu.size()).any { menu.getItem(it).title == context.getString(R.string.large_files) } == large &&
                    item.findViewById<View>(R.id.albumOptions).isShown == edits
            }
        }
        val manual = GlobalSearchResultsActivity.albumIntent(context, album)
        ActivityScenario.launch<GlobalSearchResultsActivity>(manual).use {
            loaded(1)
            main {
                check(row(0)!!.performLongClick())
                for (id in listOf(R.id.action_add_album, R.id.action_remove_album)) {
                    check(bar()!!.menu.findItem(id).isVisible == edits)
                }
            }
        }
        val saved = GlobalSearchResultsActivity.savedIntent(context, rule.name, checkNotNull(rule.decode()), 100_000)
        ActivityScenario.launch<GlobalSearchResultsActivity>(saved).use { loaded(10) }
        if (step == "restore") runBlocking {
            albums.delete(album)
            check(db.savedSearchDao().delete(rule.id, rule.updatedAt) == 1)
        }
    }

    @Test fun selectExceptOneOpenRemoveRenameAndDelete() = fixture("grid", "none") {
        val query = GlobalSearchResultsActivity.createIntent(
            context, "IMG_00010*.jpg", MediaTypeFilter.IMAGES, null, null, 100_000
        )
        val omitted = ActivityScenario.launch<GlobalSearchResultsActivity>(query).use {
            loaded(10)
            val except = main {
                val child = row(1)!!
                check(row(0)!!.performLongClick())
                action(R.id.action_select_all)
                check(child.performClick())
                check(!bar()!!.menu.findItem(R.id.action_remove_album).isVisible)
                action(R.id.action_add_album)
                (child.tag as MediaItemSkeleton).path
            }
            dialog(R.string.manual_album_create)
            name(title)
            confirm()
            loaded(10)
            except
        }
        val saved = runBlocking { checkNotNull(db.albumDao().named(title)) }
        val repo = FavoriteRepository.create(context)
        val paths = runBlocking { checkNotNull(repo.page(albumId = saved.id)).items.map { it.path } }
        check(paths.size == 9 && omitted !in paths)
        ActivityScenario.launch<AlbumLibraryActivity>(AlbumLibraryActivity.createIntent(context, 100_000)).use {
            album(title)
            onView(withId(R.id.albumName)).perform(click())
            loaded(9)
            val first = main {
                val child = row(0)!!
                check(child.performClick())
                (child.tag as MediaItemSkeleton).path
            }
            await("viewer snapshot") {
                val pager = screen()?.findViewById<ViewPager2>(R.id.viewPager)
                val adapter = pager?.adapter as? MediaViewerAdapter ?: return@await false
                adapter.itemCount == 9 && adapter.currentList.first().path == first &&
                    adapter.currentList.all { it.path in paths }
            }
            onView(withId(R.id.viewPager)).perform(click())
            for (selected in listOf(true, false)) {
                await("star ready") {
                    val button = screen()?.findViewById<View>(R.id.favoriteButton)
                    button?.isShown == true && button.isEnabled && button.isSelected != selected
                }
                onView(withId(R.id.favoriteButton)).perform(click())
                runBlocking { FavoriteEdits.awaitIdle() }
                check(runBlocking { db.favoriteDao().hasEntries() } == selected)
            }
            main { screen()!!.findViewById<ViewPager2>(R.id.viewPager).setCurrentItem(1, false) }
            await("manual membership after removing star") {
                val pager = screen()?.findViewById<ViewPager2>(R.id.viewPager)
                pager?.currentItem == 1 && pager.adapter?.itemCount == 9
            }
            main { screen()!!.finish() }
            loaded(9)
            main { check(button(0)!!.performClick()) }
            onView(withText(R.string.manual_album_remove)).inRoot(isPlatformPopup()).perform(click())
            confirm()
            loaded(8)
            check(runBlocking { repo.page(albumId = saved.id)!!.items.none { it.path == first } })
            main {
                check(row(0)!!.performLongClick())
                action(R.id.action_select_all)
                action(R.id.action_remove_album)
            }
            confirm()
            await("empty") { screen()?.findViewById<View>(R.id.emptyView)?.isShown == true }
            main { screen()!!.finish() }
            album(title)
            onView(withId(R.id.albumOptions)).perform(click())
            dialog(R.string.rename)
            name(title + "2")
            album(title + "2")
            onView(withId(R.id.albumOptions)).perform(click())
            dialog(R.string.delete)
            confirm()
            await("empty library") { screen()?.findViewById<View>(R.id.statusAction)?.isShown == true }
            onView(withId(R.id.addAlbum)).perform(click())
            dialog(R.string.manual_album_create)
            name(title + "3")
            album(title + "3")
        }
        runBlocking {
            check(db.albumDao().get(saved.id) == null && !db.albumDao().hasMembers(saved.id))
            check(!db.favoriteDao().hasEntries())
            check(db.mediaIndexDao().findByPaths(paths).size == 9)
        }
        check(paths.all { java.io.File(it).length() > 0 })
    }
}
