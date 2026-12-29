package org.iurl.litegallery

import android.os.SystemClock
import android.widget.TextView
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

/** Opt in on the dedicated two-album fixture only. Keep one pin across processes for timing. */
class FolderPinTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = setOf("/storage/emulated/0/Pictures/LiteGalleryBench", "/storage/emulated/0/Movies/LiteVideoBench")

    @Test
    fun pinAndRestore() {
        val mode = InstrumentationRegistry.getArguments().getString("pinCase")
        assumeTrue(mode in setOf("roundTrip", "set", "clear"))
        val dao = MediaIndexDatabase.getInstance(context).folderPreferenceDao()
        fun pins() = runBlocking { HomeFolderRules.from(dao.homeChoices()).pinned }
        val existing = pins()
        if (mode == "clear") check(existing.size == 1 && existing.single() in fixture)
        else check(existing.isEmpty())
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun await(pinned: String?): List<MediaFolder> {
                val until = SystemClock.elapsedRealtime() + 45_000
                do {
                    var result: List<MediaFolder>? = null
                    scenario.onActivity { home ->
                        val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                        val rows = (grid.adapter as ConcatAdapter).adapters
                            .filterIsInstance<FolderAdapter>().single().currentList
                        val folders = rows.takeWhile { !MediaSourceRegistry.isManaged(it.path) }
                        check(rows.drop(folders.size).all { MediaSourceRegistry.isManaged(it.path) && !it.pinned })
                        if (folders.map { it.path }.toSet() != fixture || folders.any { it.indexing }) return@onActivity
                        if (folders.filter { it.pinned }.map { it.path } != listOfNotNull(pinned)) return@onActivity
                        if (pinned != null && folders.first().path != pinned) return@onActivity
                        if (folders.withIndex().all { (index, folder) ->
                                val item = grid.findViewHolderForAdapterPosition(index + 1)?.itemView
                                val title = item?.findViewById<TextView>(R.id.folderNameTextView)
                                title != null && title.text.toString() == folder.name &&
                                    (title.compoundDrawablesRelative[0] != null) == folder.pinned
                            }) result = folders
                    }
                    result?.let { return it }
                    SystemClock.sleep(40)
                } while (SystemClock.elapsedRealtime() < until)
                error("Expected two visible folders with the requested pin state")
            }
            fun choose(position: Int, action: Int) {
                scenario.onActivity { home ->
                    val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                    check(grid.findViewHolderForAdapterPosition(position + 1)!!.itemView.performLongClick())
                }
                onView(withText(action)).inRoot(isDialog()).perform(click())
            }
            val original = await(existing.singleOrNull())
            if (mode != "clear") {
                val path = original.last().path
                choose(1, R.string.folder_pin)
                await(path)
                check(prefs.getBoolean(HOME_HAS_PINS, false))
                scenario.recreate()
                await(path)
                check(pins() == setOf(path))
            }
            if (mode != "set") {
                choose(0, R.string.folder_unpin)
                val restored = await(null)
                if (mode == "roundTrip") check(restored == original)
                check(!prefs.getBoolean(HOME_HAS_PINS, false))
                check(pins().isEmpty())
            }
        }
    }
}
