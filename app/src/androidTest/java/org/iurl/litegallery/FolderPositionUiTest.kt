package org.iurl.litegallery

import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Disposable, fully granted 100k fixture only. Run seed, fast, race, rotate, resume as separate processes. */
class FolderPositionUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var expected = 100_000
    private var folder = "/storage/emulated/0/Pictures/LiteGalleryBench"
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val dao by lazy { MediaIndexDatabase.getInstance(context).folderPositionDao() }
    private fun saved() = runBlocking { dao.position(folder) }
    private fun waitFor(label: String, check: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 18_000
        do {
            if (check()) return
            SystemClock.sleep(60)
        } while (SystemClock.elapsedRealtime() < end)
        error("Timeout waiting for $label")
    }

    private fun album() = ActivityScenario.launch<FolderViewActivity>(
        Intent(context, FolderViewActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
            putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, folder.substringAfterLast('/'))
        })

    private fun FolderViewActivity.grid() = findViewById<RecyclerView>(R.id.recyclerView)
    private fun FolderViewActivity.bar() = findViewById<Toolbar>(R.id.toolbar)
    private fun RecyclerView.target(): FolderScrollTarget? {
        val manager = layoutManager as? LinearLayoutManager ?: return null
        var pos = manager.findFirstVisibleItemPosition()
        if (pos < 0) return null
        if ((adapter as? GroupedMediaAdapter)?.currentList?.getOrNull(pos) is FolderDisplayItem.Header) pos++
        val view = manager.findViewByPosition(pos) ?: return null
        val top = manager.getDecoratedTop(view) - (view.layoutParams as RecyclerView.LayoutParams).topMargin
        return FolderScrollTarget(pos, top - paddingTop)
    }

    private fun ActivityScenario<FolderViewActivity>.awaitGrid(
        label: String, accepts: (FolderScrollTarget) -> Boolean = { true }
    ): FolderScrollTarget {
        var last: FolderScrollTarget? = null
        waitFor(label) {
            var ok = false
            onActivity { activity ->
                val grid = activity.grid()
                if (!grid.isShown || grid.hasPendingAdapterUpdates() || grid.isLayoutRequested ||
                    grid.scrollState != RecyclerView.SCROLL_STATE_IDLE || grid.adapter !is GroupedMediaAdapter ||
                    (grid.adapter?.itemCount ?: 0) <= expected) return@onActivity
                val here = grid.target()
                if (last != here) android.util.Log.i("PositionUi", "$label at $here")
                last = here
                ok = last?.let(accepts) == true
            }
            ok
        }
        return checkNotNull(last)
    }

    private fun RecyclerView.swipe() {
        val start = SystemClock.uptimeMillis()
        val x = width * 0.5f
        motion(start, 0, MotionEvent.ACTION_DOWN, x, height * 0.85f)
        for (step in 1..8) {
            motion(start, step * 45L, MotionEvent.ACTION_MOVE, x, height * (0.85f - step * 0.09f))
        }
        motion(start, 520, MotionEvent.ACTION_UP, x, height * 0.13f)
    }

    private fun settings(action: Int, confirm: Boolean = false) {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            onView(withText(R.string.display_settings)).perform(click())
            scenario.onActivity {
                val screen = it.supportFragmentManager.findFragmentById(R.id.settings_container)
                    as SettingsActivity.SettingsFragment
                val list = screen.listView
                val adapter = list.adapter as PreferenceGroup.PreferencePositionCallback
                val key = if (confirm) "clear_folder_positions" else REMEMBER_POSITIONS
                val position = adapter.getPreferenceAdapterPosition(key)
                check(position >= 0)
                val row = checkNotNull(list.findViewHolderForAdapterPosition(position)).itemView
                row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
            }
            onView(withText(action)).perform(click())
            if (confirm) onView(withText(R.string.folder_positions_confirm)).inRoot(isDialog()).perform(click())
        }
    }

    @Test
    fun positions() {
        val mode = InstrumentationRegistry.getArguments().getString("positionUi")
        assumeTrue(mode in listOf("seed", "fast", "race", "rotate", "resume", "reset", "enable", "disable", "changes",
            "frame", "frameMiss"))
        check(LocalMediaAccess.scope(context).fullLibrary)
        val entry = runBlocking { MediaIndexRepository(context).getFolders().single { it.path == folder } }
        check(entry.itemCount == 100_000)
        when (mode) {
            "reset" -> {
                if (prefs.getBoolean(REMEMBER_POSITIONS, false)) settings(R.string.folder_positions_title)
                settings(R.string.folder_positions_clear_all, confirm = true)
                waitFor("cleared test positions") { saved() == null }
            }
            "changes" -> mediaChanges()
            "frame", "frameMiss" -> {
                check(Build.VERSION.SDK_INT >= 30)
                restoreFrame(mode == "frameMiss")
            }
            "seed" -> seed()
            "enable", "disable" -> {
                val on = mode == "enable"
                if (prefs.getBoolean(REMEMBER_POSITIONS, false) != on) settings(R.string.folder_positions_title)
                check(prefs.getBoolean(REMEMBER_POSITIONS, false) == on)
            }
            "fast" -> fastOnly()
            "race" -> delayedRestore()
            "rotate" -> rotationAndFlatList()
            "resume" -> restoreAndClear()
        }
    }

    /** One new process per trace after seed. Only the disposable hint changes in the miss case. */
    @androidx.annotation.RequiresApi(30)
    private fun restoreFrame(miss: Boolean) {
        val original = checkNotNull(saved())
        check(prefs.getBoolean(REMEMBER_POSITIONS, false) && original.adapterHint > 50_000)
        val target = FolderScrollTarget(original.adapterHint, original.offsetPx)
        val stored = if (miss) original.copy(adapterHint = original.adapterHint - 1) else original
        val probe = FolderPositionFrameProbe(original) { grid ->
            val adapter = grid.adapter as? GroupedMediaAdapter
            val item = adapter?.currentList?.getOrNull(original.adapterHint) as? FolderDisplayItem.Media
            item?.skeleton?.id == original.mediaStoreId && grid.target() == target
        }
        try {
            if (miss) runBlocking { dao.save(stored) }
            probe.start()
            album().use { screen ->
                probe.awaitCommit()
                SystemClock.sleep(400)
                screen.awaitGrid("stable after restore") { it == target }
            }
            check(saved() == stored)
        } finally {
            probe.close()
            if (miss) runBlocking { dao.save(original) }
        }
    }

    /** The only deletions here are URIs inserted by this test into its own new album. */
    private fun mediaChanges() {
        check(Build.VERSION.SDK_INT >= 30)
        check(!prefs.getBoolean(REMEMBER_POSITIONS, false))
        val key = "lg-position-${UUID.randomUUID()}"
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val created = mutableListOf<Uri>()
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        fun insert(name: String) {
            val uri = checkNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaColumns.RELATIVE_PATH, "Pictures/$key/")
                put(MediaColumns.DISPLAY_NAME, name)
                put(MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaColumns.IS_PENDING, 1)
            }))
            created.add(uri)
            checkNotNull(resolver.openOutputStream(uri)).use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
            }
            val publish = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, publish, null, null) == 1)
        }
        val repo = MediaIndexRepository(context)
        fun sync() {
            // MediaProvider can still advance its generation just after publishing JPEGs.
            // Exercise the indexed path only after a stable checkpoint, as on a later visit.
            waitFor("published album of ${created.size} images") {
                val found = runBlocking { repo.getFolders() }.singleOrNull { it.name == key }
                    ?: return@waitFor false
                folder = found.path
                expected = created.size
                SystemClock.sleep(500)
                found.itemCount == expected && runBlocking { repo.canFilterMetadata(folder) }
            }
        }

        // A later MediaStore change can invalidate even a verified index during launch.
        // Reopen only on proven source churn, never retry a failed position assertion.
        fun <T> indexedAlbum(label: String, action: (ActivityScenario<FolderViewActivity>) -> T): T {
            repeat(3) {
                sync()
                val checkpoint = repo.readMediaStoreCheckpoint()
                album().use { screen ->
                    screen.awaitGrid(label)
                    if (FolderMediaRepository.getCompleteSkeleton(folder)?.stamp != null) return action(screen)
                    check(repo.readMediaStoreCheckpoint() != checkpoint ||
                        !runBlocking { repo.canFilterMetadata(folder) }) { "Stable album bypassed Room" }
                    android.util.Log.i("PositionUi", "Source changed during $label, reopening after sync")
                }
            }
            error("MediaStore did not settle during $label")
        }

        try {
            settings(R.string.folder_positions_title)
            repeat(64) { insert("base-$it.jpg") }
            val original = indexedAlbum("new album") { screen ->
                check(saved() == null)
                screen.onActivity { it.grid().swipe() }
                screen.awaitGrid("new album swipe") { it.adapterPosition > 1 }
            }
            waitFor("new album saved") { saved() != null }
            val row = checkNotNull(saved())
            check(row.adapterHint == original.adapterPosition)
            val photo = created.single { ContentUris.parseId(it) == row.mediaStoreId }
            val filename = "${folder}/base-${created.indexOf(photo)}.jpg"

            // Cross a whole second so the new row sorts ahead of every original item.
            SystemClock.sleep(1100)
            repeat(row.spanCount) { insert("new-$it.jpg") }
            indexedAlbum("added photos") { screen ->
                val shifted = original.copy(adapterPosition = original.adapterPosition + row.spanCount)
                screen.awaitGrid("new photos shift the saved row") { it == shifted }
                screen.onActivity {
                    val adapter = it.grid().adapter as GroupedMediaAdapter
                    val item = adapter.getItem(shifted.adapterPosition) as FolderDisplayItem.Media
                    check(item.skeleton.id == row.mediaStoreId && item.skeleton.path == filename)
                }
            }
            check(saved() == row)

            check(resolver.delete(photo, null, null) == 1)
            created.remove(photo)
            insert(filename.substringAfterLast('/'))
            val wrongTarget = CountDownLatch(1)
            FolderPositionController.beforeApplyForTest = { wrongTarget.countDown() }
            indexedAlbum("replacement loaded") { screen ->
                val replacement = runBlocking {
                    MediaIndexDatabase.getInstance(context).mediaIndexDao().getMediaInFolder(folder)
                        .single { it.path == filename }
                }
                check(replacement.mediaStoreId != row.mediaStoreId)
                check(!wrongTarget.await(2, TimeUnit.SECONDS))
                check(screen.awaitGrid("same path replacement stays at top").adapterPosition == 1)
            }
            check(saved() == row)
        } finally {
            FolderPositionController.beforeApplyForTest = null
            bitmap.recycle()
            prefs.edit().putBoolean(REMEMBER_POSITIONS, false).commit()
            for (uri in created) resolver.delete(uri, null, null)
            runBlocking {
                if (folder.endsWith("/$key")) dao.clear(folder)
                check(MediaIndexRepository(context).getFolders().none { it.name == key })
            }
        }
    }

    private fun seed() {
        check(!prefs.getBoolean(REMEMBER_POSITIONS, false) && saved() == null)
        album().use { screen ->
            screen.awaitGrid("default folder")
            screen.onActivity { it.grid().swipe() }
            screen.awaitGrid("ordinary swipe") { it.adapterPosition > 1 }
        }
        check(saved() == null)
        settings(R.string.folder_positions_title)
        check(prefs.getBoolean(REMEMBER_POSITIONS, false))
        album().use { screen ->
            screen.awaitGrid("enabled folder")
            screen.onActivity { it.dragGridThumbFromTop() }
            val target = screen.awaitGrid("fast drag") { it.adapterPosition in 50_000..70_000 }
            check(saved() == null)
            screen.onActivity { it.grid().swipe() }
            val moved = screen.awaitGrid("normal scroll") { it != target && it.adapterPosition > 50_000 }
            check(saved() == null)
            android.util.Log.i("PositionUi", "seed=$moved")
        }
        waitFor("saved position on exit") { (saved()?.adapterHint ?: 0) > 50_000 }
    }

    private fun fastOnly() {
        val previous = checkNotNull(saved())
        val target = FolderScrollTarget(previous.adapterHint, previous.offsetPx)
        check(target.adapterPosition > 50_000)
        val moved = album().use { screen ->
            screen.awaitGrid("deep position across processes") { it == target }
            screen.onActivity {
                (it.grid().layoutManager as LinearLayoutManager).scrollToPositionWithOffset(0, 0)
            }
            screen.awaitGrid("top before fast drag") { it.adapterPosition == 1 }
            screen.onActivity { it.dragGridThumbFromTop() }
            screen.awaitGrid("fast drag without swipe") { it.adapterPosition in 50_000..70_000 && it != target }
        }
        waitFor("only fast drag saved") {
            saved()?.let { it.adapterHint == moved.adapterPosition && it.offsetPx == moved.offsetPx } == true
        }
    }

    private fun delayedRestore() {
        val original = checkNotNull(saved())
        val entered = CountDownLatch(1)
        val gate = CompletableDeferred<Unit>()
        FolderPositionController.beforeApplyForTest = { entered.countDown(); gate.await() }
        try {
            album().use { screen ->
                check(entered.await(35, TimeUnit.SECONDS)) { "Restore never reached the grid" }
                screen.onActivity { it.grid().swipe() }
                val manual = screen.awaitGrid("manual scroll") { it.adapterPosition in 2..99 }
                gate.complete(Unit)
                instrumentation.waitForIdleSync()
                check(screen.awaitGrid("input wins") == manual)
                check(saved() == original)
                screen.onActivity {
                    val search = it.bar().menu.findItem(R.id.action_search)
                    check(search.expandActionView())
                    (search.actionView as SearchView).setQuery("IMG_0001*", true)
                }
                waitFor("filtered list") {
                    var ready = false
                    screen.onActivity { ready = it.grid().adapter?.itemCount in 101..200 }
                    ready
                }
                screen.onActivity { check(it.bar().menu.findItem(R.id.action_search).collapseActionView()) }
                screen.awaitGrid("search cleared") { it == manual }
                android.util.Log.i("PositionUi", "manual=$manual")
            }
            waitFor("latest manual scroll persisted") { saved()?.adapterHint in 2..99 }
        } finally {
            gate.complete(Unit)
            FolderPositionController.beforeApplyForTest = null
        }
    }

    private fun rotationAndFlatList() {
        val previous = checkNotNull(saved())
        val target = FolderScrollTarget(previous.adapterHint, previous.offsetPx)
        album().use { screen ->
            screen.awaitGrid("saved before rotation") { it == target }
            screen.onActivity {
                (it.grid().layoutManager as LinearLayoutManager).scrollToPositionWithOffset(40_000, -33)
            }
            val local = screen.awaitGrid("position before rotation") { it.adapterPosition in 39_996..40_000 }
            for ((request, orientation) in listOf(
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE to Configuration.ORIENTATION_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to Configuration.ORIENTATION_PORTRAIT
            )) {
                screen.onActivity { it.requestedOrientation = request }
                waitFor("orientation $orientation") {
                    var matches = false
                    screen.onActivity { matches = it.resources.configuration.orientation == orientation }
                    matches
                }
                screen.awaitGrid("rotation $orientation") { it == local.copy(offsetPx = 0) }
                check(saved() == previous)
            }
            screen.onActivity { check(it.findViewById<View>(R.id.groupStatusChip).performClick()) }
            onView(withText(R.string.group_none)).inRoot(isDialog()).perform(click())
            waitFor("flat grid") {
                var ready = false
                screen.onActivity {
                    val grid = it.grid()
                    ready = grid.adapter is MediaAdapter && grid.adapter?.itemCount == 100_000 &&
                        !grid.hasPendingAdapterUpdates() && grid.target()?.adapterPosition == 0
                }
                ready
            }
            screen.onActivity { it.grid().swipe() }
            waitFor("flat swipe") {
                var ready = false
                screen.onActivity { ready = (it.grid().target()?.adapterPosition ?: 0) > 0 }
                ready
            }
            screen.onActivity { check(it.findViewById<View>(R.id.sortStatusChip).performClick()) }
            onView(withText(R.string.sort_by_name_asc)).inRoot(isDialog()).perform(click())
            waitFor("sort resets to top") {
                var top = false
                screen.onActivity { top = it.grid().target()?.adapterPosition == 0 }
                top
            }
        }
        waitFor("flat position saved") { saved()?.groupBy == "none" }
        album().use { screen ->
            screen.awaitGrid("different grouping skips disk position") { it.adapterPosition == 1 }
        }
        // Keep the remaining cross-process checks on the original grouped position.
        runBlocking { dao.save(previous) }
    }

    private fun restoreAndClear() {
        val previous = checkNotNull(saved())
        val target = FolderScrollTarget(previous.adapterHint, previous.offsetPx)
        album().use { screen ->
            screen.awaitGrid("restored across processes $target") { it == target }
            screen.onActivity {
                val row = it.grid().findViewHolderForAdapterPosition(target.adapterPosition)
                check(row?.itemView?.performClick() == true)
            }
            waitFor("viewer") {
                var shown = false
                instrumentation.runOnMainSync {
                    val viewer = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .singleOrNull() as? MediaViewerActivity ?: return@runOnMainSync
                    shown = true
                    viewer.finish()
                }
                shown
            }
            screen.awaitGrid("unchanged after viewer") { it == target }
            screen.onActivity {
                (it.grid().layoutManager as LinearLayoutManager).scrollToPositionWithOffset(40_000, -28)
            }
            val local = screen.awaitGrid("temporary viewport") { it.adapterPosition in 39_996..40_000 }
            screen.recreate()
            screen.awaitGrid("recreation wins over disk $local") { it == local }
            check(saved() == previous)
            screen.onActivity { check(it.bar().showOverflowMenu()) }
            onView(withText(R.string.folder_position_clear)).perform(click())
            onView(withText(R.string.folder_positions_confirm)).inRoot(isDialog()).perform(click())
            waitFor("cleared folder") { saved() == null }
            check(screen.awaitGrid("clear keeps screen") == local)
            screen.onActivity { it.grid().swipe() }
            screen.awaitGrid("new position") { it.adapterPosition > 40_000 }
        }
        waitFor("saved again") { saved() != null }
        settings(R.string.folder_positions_title)
        check(!prefs.getBoolean(REMEMBER_POSITIONS, false))
        val retained = checkNotNull(saved())
        album().use { screen ->
            screen.awaitGrid("disabled at top") { it.adapterPosition == 1 }
            screen.onActivity { it.grid().swipe() }
            screen.awaitGrid("disabled swipe") { it.adapterPosition > 1 }
        }
        check(saved() == retained)
        settings(R.string.folder_positions_clear_all, confirm = true)
        waitFor("cleared all while disabled") { saved() == null }
    }
}

private fun View.motion(start: Long, ms: Long, action: Int, x: Float, y: Float) {
    val event = MotionEvent.obtain(start, start + ms, action, x, y, 0)
    try { check(dispatchTouchEvent(event)) } finally { event.recycle() }
}

internal fun Activity.dragGridThumbFromTop() {
    val fast = findViewById<FolderFastScrollerView>(R.id.fastScrollerView)
    fast.show()
    val x = fast.width - 10f
    val start = SystemClock.uptimeMillis()
    fast.motion(start, 0, MotionEvent.ACTION_DOWN, x, 28f * resources.displayMetrics.density)
    fast.motion(start, 150, MotionEvent.ACTION_MOVE, x, fast.height * 0.61f)
    fast.motion(start, 200, MotionEvent.ACTION_UP, x, fast.height * 0.61f)
}
