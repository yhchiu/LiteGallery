package org.iurl.litegallery

import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.text.NumberFormat

/** Opt in on the two-album fixture only. "set" leaves photos hidden and pinned across processes. */
class FolderVisibilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val photo = "/storage/emulated/0/Pictures/LiteGalleryBench"
    private val video = "/storage/emulated/0/Movies/LiteVideoBench"
    private val all = setOf(photo, video)

    @Test
    fun hideAndRecover() {
        val mode = InstrumentationRegistry.getArguments().getString("hideCase")
        assumeTrue(mode in setOf("roundTrip", "set", "clear"))
        val database = MediaIndexDatabase.getInstance(context)
        val dao = database.folderPreferenceDao()
        val settings = PreferenceManager.getDefaultSharedPreferences(context)
        val initial = runBlocking { HomeFolderRules.from(dao.homeChoices()) }
        check(initial == if (mode == "clear") HomeFolderRules(setOf(photo), setOf(photo)) else HomeFolderRules.EMPTY)
        check(runBlocking { database.mediaIndexDao().getFolders().map { it.path }.toSet() } == all)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun rows(home: MainActivity): List<MediaFolder> {
                val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                return (grid.adapter as ConcatAdapter).adapters.filterIsInstance<FolderAdapter>().single().currentList
            }
            fun await(visible: Set<String>, pin: Boolean = true, filtering: Boolean = false) {
                val until = SystemClock.elapsedRealtime() + 30_000
                do {
                    var done = false
                    scenario.onActivity { home ->
                        val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                        val items = rows(home)
                        val local = items.takeWhile { !MediaSourceRegistry.isManaged(it.path) }
                        if (local.map { it.path }.toSet() != visible || local.any { it.indexing }) return@onActivity
                        check(items.drop(local.size).all { MediaSourceRegistry.isManaged(it.path) && !it.pinned })
                        if (items.size != local.size + MediaSourceRegistry.all().size) return@onActivity
                        if (filtering && items.isEmpty()) {
                            done = home.findViewById<View>(R.id.emptyView).isShown && !grid.isShown
                            return@onActivity
                        }
                        if (!grid.isShown || grid.isAnimating || !home.hasWindowFocus()) return@onActivity
                        val title = home.findViewById<TextView>(R.id.folderSectionTitle) ?: return@onActivity
                        val label = if (visible.isEmpty() && !filtering) R.string.folder_all_hidden else R.string.home_section_folders
                        if (title.text != home.getString(label)) return@onActivity
                        val count = home.findViewById<TextView>(R.id.overviewTotal).text
                        if (count != NumberFormat.getNumberInstance().format(100_160)) return@onActivity
                        val expected = if (pin && photo in visible) listOf(photo) else emptyList()
                        done = local.filter { it.pinned }.map { it.path } == expected &&
                            (expected.isEmpty() || local.first().path == photo)
                    }
                    if (done) return
                    SystemClock.sleep(40)
                } while (SystemClock.elapsedRealtime() < until)
                error("Unexpected home state for ${visible.size} local folders, pinned=$pin, filtered=$filtering")
            }
            fun choose(path: String, action: Int) {
                scenario.onActivity { home ->
                    val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                    val position = rows(home).indexOfFirst { it.path == path }
                    check(position >= 0)
                    check(grid.findViewHolderForAdapterPosition(position + 1)!!.itemView.performLongClick())
                }
                onView(withText(action)).inRoot(isDialog()).perform(click())
                if (action == R.string.folder_hide) {
                    onView(withText(R.string.folder_hide)).inRoot(isDialog()).perform(click())
                }
            }
            fun show(path: String, fromHeader: Boolean) {
                scenario.onActivity { home ->
                    if (fromHeader) check(home.findViewById<View>(R.id.sortLabel).performClick())
                    else check(home.findViewById<Toolbar>(R.id.toolbar).menu.performIdentifierAction(R.id.action_manage_hidden, 0))
                }
                onView(withText(path)).inRoot(isDialog()).perform(click())
            }

            if (mode != "clear") {
                await(all, pin = false)
                choose(photo, R.string.folder_pin)
                await(all)
                choose(photo, R.string.folder_hide)
                await(setOf(video))
                check(settings.getBoolean(HOME_HAS_HIDDEN, false))
                if (mode == "set") return
                onView(withText(R.string.folder_undo)).perform(click())
                await(all)
                check(!settings.getBoolean(HOME_HAS_HIDDEN, false))
                choose(photo, R.string.folder_hide)
                await(setOf(video))
                scenario.onActivity { home ->
                    check(home.findViewById<View>(R.id.searchFolders).performClick())
                    val item = home.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search)
                    (item.actionView as SearchView).setQuery("litegallery*", false)
                }
                await(emptySet(), filtering = true)
                scenario.onActivity { home ->
                    check(home.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search).collapseActionView())
                }
                await(setOf(video))
                choose(video, R.string.folder_hide)
                await(emptySet())
                scenario.recreate()
                await(emptySet())
                show(video, fromHeader = true)
            }
            await(setOf(video))
            show(photo, fromHeader = false)
            await(all)
            check(!settings.getBoolean(HOME_HAS_HIDDEN, false) && settings.getBoolean(HOME_HAS_PINS, false))
            choose(photo, R.string.folder_unpin)
            await(all, pin = false)
            check(runBlocking { dao.homeChoices() }.isEmpty())
            check(!HomeFolderPreferences.needsRead(context))
        }
    }
}
