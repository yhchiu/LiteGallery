package org.iurl.litegallery

import android.os.SystemClock
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.GeneralLocation
import androidx.test.espresso.action.GeneralSwipeAction
import androidx.test.espresso.action.Press
import androidx.test.espresso.action.Swipe
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withParent
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.not
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in two-folder benchmark only. "set" and "resume" are separate process launches. */
class HomeOrderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val photo = "/storage/emulated/0/Pictures/LiteGalleryBench"
    private val video = "/storage/emulated/0/Movies/LiteVideoBench"

    @Test
    fun editAndRestore() {
        val mode = InstrumentationRegistry.getArguments().getString("orderCase")
        assumeTrue(mode == "set" || mode == "resume" || mode == "roundTrip")
        val db = MediaIndexDatabase.getInstance(context)
        val dao = db.folderPreferenceDao()
        val settings = PreferenceManager.getDefaultSharedPreferences(context)
        val key = "home_folder_sort_order"
        val custom = HomeFolderSorter.SORT_CUSTOM
        val alpha = HomeFolderSorter.SORT_NAME_ASC
        val original = listOf(photo, video)
        check(runBlocking { db.mediaIndexDao().getFolders().map { it.path }.toSet() } == original.toSet())
        check(runBlocking { dao.homeChoices() }.isEmpty())
        fun saved() = runBlocking { dao.orderedChoices().sortedBy { it.customRank }.map { it.folderKey } }
        val prior = saved()
        check(prior.isEmpty() || prior.toSet() == original.toSet())
        val initial = prior.ifEmpty { original }
        val edited = initial.reversed()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun await(order: String? = null, expected: List<String>? = null) {
                val until = SystemClock.elapsedRealtime() + 30_000
                do {
                    var ready = false
                    scenario.onActivity { home ->
                        if (order != null && settings.getString(key, null) != order) return@onActivity
                        val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                        if (!home.hasWindowFocus() || !grid.isShown || grid.isAnimating) return@onActivity
                        val rows = (grid.adapter as ConcatAdapter).adapters.filterIsInstance<FolderAdapter>().single().currentList
                        if (rows.size != 2 + MediaSourceRegistry.all().size || rows.any { it.indexing }) return@onActivity
                        check(rows.drop(2).all { MediaSourceRegistry.isManaged(it.path) })
                        val local = rows.take(2).map { it.path }
                        ready = local.toSet() == original.toSet() && (expected == null || expected == local)
                    }
                    if (ready) return
                    SystemClock.sleep(40)
                } while (SystemClock.elapsedRealtime() < until)
                error("Expected order $order")
            }
            fun select(id: Int) {
                scenario.onActivity { check(it.findViewById<View>(R.id.sortLabel).performClick()) }
                onView(withText(id)).inRoot(isDialog()).perform(click())
            }
            fun button(id: Int) = onView(withText(id)).inRoot(isDialog()).perform(click())
            fun control(path: String, id: Int) = onView(allOf(withId(id),
                withParent(hasDescendant(withText(path))))).inRoot(isDialog())

            if (mode == "resume") {
                check(prior.size == 2)
                await(custom, prior)
            } else {
                await()
                select(R.string.sort_by_name_asc)
                await(alpha, original)
                select(R.string.folder_order_custom)
                control(initial.first(), R.id.orderUp).check(matches(not(isEnabled())))
                control(initial.first(), R.id.orderDown).perform(click())
                control(initial.first(), R.id.orderDown).check(matches(not(isEnabled())))
                button(R.string.cancel)
                await(alpha, original)
                check(saved() == prior)

                select(R.string.folder_order_custom)
                control(initial.last(), R.id.orderUp).perform(click())
                scenario.recreate()
                await(alpha, original)
                check(saved() == prior)

                select(R.string.folder_order_custom)
                control(initial.first(), R.id.orderHandle).perform(GeneralSwipeAction(
                    Swipe.SLOW, GeneralLocation.CENTER, { view ->
                        GeneralLocation.CENTER.calculateCoordinates(view).apply { this[1] += view.height.toFloat() }
                    }, Press.FINGER
                ))
                control(initial.first(), R.id.orderDown).check(matches(not(isEnabled())))
                button(R.string.done)
                await(custom, edited)
                check(saved() == edited)
                if (mode == "set") return
                scenario.recreate()
                await(custom, edited)
            }

            val before = saved()
            select(R.string.folder_order_custom)
            control(before.last(), R.id.orderUp).perform(click())
            button(R.string.done)
            await(custom, before.reversed())
            check(saved() == before.reversed())

            scenario.onActivity { home -> check(home.findViewById<View>(R.id.searchFolders).performClick()) }
            select(R.string.folder_order_custom)
            scenario.onActivity { home ->
                check(home.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search).collapseActionView())
            }
            await(custom, before.reversed())
            select(R.string.sort_by_name_asc)
            await(alpha, original)
            select(R.string.folder_order_custom)
            button(R.string.done)
            await(custom, before.reversed())
            select(R.string.sort_by_date_desc)
            await(HomeFolderSorter.DEFAULT_SORT_ORDER)
            check(saved() == before.reversed())
            check(!HomeFolderPreferences.needsRead(context))
        }
    }
}
