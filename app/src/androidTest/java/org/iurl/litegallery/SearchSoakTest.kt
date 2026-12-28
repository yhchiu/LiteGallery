package org.iurl.litegallery

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.lang.ref.WeakReference
import java.util.concurrent.FutureTask

/** Opt in with scripts/search-soak.sh on a disposable, fully granted benchmark device. */
class SearchSoakTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val mode = args.getString("soakMode", "search")
    private val count = args.getString(if (mode == "video") "soakVideos" else "searchImages")?.toIntOrNull() ?: 0
    private val rotating = mode == "pair" || mode == "cross"
    private val photoAlbums = if (mode == "pair") listOf("LiteGalleryBench", "LiteCrossB")
        else listOf("LiteGalleryBench", "LiteCrossB", "LiteCrossC")
    private val defaultAlbum = if (mode == "video") "LiteVideoP0" else photoAlbums.first()
    private val video = if (mode == "video") LocalVideoSoak() else null
    private val closed = mutableListOf<WeakReference<Activity>>()
    private var cycles = 0
    private var partialOpens = 0
    private var recreated = 0
    private var photoOwner: WeakReference<Activity>? = null
    private var start = 0L
    private var retention: RetentionProbe? = null

    /** Only the opt-in short diagnostic tracks references, never the timed soak. */
    private class RetentionProbe {
        private val references = mutableMapOf<String, MutableList<WeakReference<Any>>>()

        fun watch(search: Boolean, name: String, target: Any?) {
            if (target == null) return
            val key = (if (search) "search" else "album") + name
            references.getOrPut(key) { mutableListOf() }.add(WeakReference(target))
        }

        fun report(stage: String) {
            val counters = references.map { (name, refs) ->
                "$name=${refs.count { it.get() != null }}/${refs.size}"
            }
            Log.i("RetentionPerf", "stage=$stage " + counters.joinToString(" "))
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private fun <T> onMain(block: () -> T): T {
        val call = FutureTask<T> { block() }
        instrumentation.runOnMainSync(call)
        return call.get()
    }

    private fun await(stage: String, condition: (Activity) -> Boolean) {
        val until = now() + 90_000L
        while (!onMain {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .singleOrNull()?.let(condition) == true
            }) {
            check(now() < until) { "Timeout at $stage in cycle $cycles" }
            SystemClock.sleep(50)
        }
    }

    private fun home(openSearch: Boolean? = null, name: String = defaultAlbum) {
        await("indexed home $name") { screen ->
            if (screen !is MainActivity) return@await false
            val total = screen.findViewById<TextView>(R.id.overviewTotal)
            if (total == null || total.text == "…") return@await false
            val grid = screen.findViewById<RecyclerView>(R.id.recyclerView)
            val album = (0 until grid.childCount).map { grid.getChildAt(it) }.find {
                it.findViewById<TextView>(R.id.folderNameTextView)?.text?.toString() == name
            }
            if (album == null) {
                // The fourth tile may be below the fold on a small device.
                val parts = (grid.adapter as? ConcatAdapter)?.adapters ?: return@await false
                val folders = parts.lastOrNull() as? FolderAdapter ?: return@await false
                val index = folders.currentList.indexOfFirst { it.name == name }
                if (index >= 0) grid.scrollToPosition(parts.dropLast(1).sumOf { it.itemCount } + index)
                return@await false
            }
            when (openSearch) {
                null -> true
                false -> album.performClick()
                true -> {
                    val item = screen.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search)
                    check(item.isActionViewExpanded || item.expandActionView())
                    (item.actionView as SearchView).setQuery("IMG", true)
                    true
                }
            }
        }
    }

    private fun openThumbnail(search: Boolean, folder: String? = null): String {
        var target = ""
        await("second thumbnail") { screen ->
            if (search && screen !is GlobalSearchResultsActivity ||
                !search && screen !is FolderViewActivity) return@await false
            val grid = screen.findViewById<RecyclerView>(R.id.recyclerView)
            val adapter = grid.adapter ?: return@await false
            // A validated warm album may already display its date headers before the click.
            val position = if (adapter is GroupedMediaAdapter) {
                adapter.currentList.indexOfFirst { it is FolderDisplayItem.Media && it.mediaIndex == 1 }
            } else 1
            if (position < 0) return@await false
            val row = grid.findViewHolderForAdapterPosition(position)?.itemView ?: return@await false
            val item = when (adapter) {
                is MediaAdapter -> adapter.getItem(position)
                is GroupedMediaAdapter -> (adapter.getItem(position) as FolderDisplayItem.Media).skeleton
                else -> return@await false
            }
            val photo = row.findViewById<ImageView>(R.id.thumbnailImageView)
            if (photo.drawable !is BitmapDrawable || !photo.getGlobalVisibleRect(Rect())) return@await false
            if ((search || rotating) && adapter.itemCount < count) partialOpens++
            if (folder != null) {
                check(item.path.substringBeforeLast('/') == folder && item.isVideo == (video != null))
                if (video == null) photoOwner = WeakReference(screen)
            }
            target = item.path
            retention?.watch(search, "Grid", adapter)
            retention?.watch(search, "Row", item)
            row.performClick()
        }
        return target
    }

    /** Open a real bound row, assert the displayed image, then switch to its neighbour. */
    private fun openPhoto(search: Boolean, folder: String? = null) {
        val target = openThumbnail(search, folder)
        var key = ""
        await("correct viewer item") { screen ->
            if (screen !is MediaViewerActivity) return@await false
            val pager = screen.findViewById<ViewPager2>(R.id.viewPager)
            val adapter = pager.adapter as? MediaViewerAdapter ?: return@await false
            if (adapter.itemCount != count || pager.currentItem != 1) return@await false
            check(adapter.currentList[1].path == target)
            if (!visiblePhoto(pager)) return@await false
            key = checkNotNull(screen.intent.getStringExtra(MediaViewerActivity.EXTRA_FOLDER_PATH))
            check(FolderMediaRepository.isSearchKey(key) == search)
            if (folder != null) check(key == folder)
            if (!search && args.getString("forceDestroy") == "true") {
                check(FolderMediaRepository.get(key) == null)
                check(adapter.currentList is ViewerMediaList)
            }
            retention?.watch(search, "List", adapter.currentList)
            retention?.watch(search, "Snapshot", FolderMediaRepository.getCompleteSkeleton(key)?.items)
            retention?.watch(search, "Last", FolderMediaRepository.getCompleteSkeleton(key)?.items?.lastOrNull())
            pager.setCurrentItem(2, true)
            true
        }
        await("next photo") { screen ->
            if (screen !is MediaViewerActivity) return@await false
            val pager = screen.findViewById<ViewPager2>(R.id.viewPager)
            if (pager.scrollState != ViewPager2.SCROLL_STATE_IDLE || pager.currentItem != 2 ||
                !visiblePhoto(pager)) return@await false
            if (folder != null) {
                val adapter = pager.adapter as MediaViewerAdapter
                val next = adapter.currentList[2].path
                check(next != target && next.substringBeforeLast('/') == folder)
            }
            finish(screen)
        }
        await("return to grid") { screen ->
            if (search) return@await screen is GlobalSearchResultsActivity
            if (screen !is FolderViewActivity) return@await false
            if (folder != null) {
                check(screen.intent.getStringExtra(FolderViewActivity.EXTRA_FOLDER_PATH) == folder)
                val rebuilt = checkNotNull(photoOwner).get() !== screen
                if (rebuilt) {
                    // Android can destroy the stopped grid while Viewer is still loading.
                    // Viewer recovery is private to the pager. The new grid must finish its own load.
                    val grid = screen.findViewById<RecyclerView>(R.id.recyclerView)
                    val rows = when (val adapter = grid.adapter) {
                        is MediaAdapter -> adapter.itemCount
                        is GroupedMediaAdapter ->
                            (adapter.currentList.lastOrNull() as? FolderDisplayItem.Media)?.mediaIndex?.plus(1)
                        else -> null
                    }
                    if (!grid.isShown || rows != count) return@await false
                }
                val snapshot = FolderMediaRepository.getCompleteSkeleton(folder) ?: return@await false
                if (rebuilt) recreated++
                check(snapshot.items.size == count && snapshot.items[1].path == target)
                photoOwner = null
            }
            true
        }
        if (search) {
            await("change query") { screen ->
                if (screen !is GlobalSearchResultsActivity) return@await false
                val editor = editor(screen) ?: return@await false
                if (!editor.isLaidOut || !editor.isShown) return@await false
                // Supersede an in-flight broad request with a single literal match.
                editor.setQuery("IMG*", true)
                editor.setQuery("IMG_000100.jpg", true)
                check(editor.query.toString() == "IMG_000100.jpg")
                true
            }
            await("one result") { screen ->
                val grid = screen.findViewById<RecyclerView>(R.id.recyclerView)
                val adapter = grid.adapter as? MediaAdapter ?: return@await false
                if (adapter.itemCount != 1 || adapter.getItem(0).name != "IMG_000100.jpg") return@await false
                checkNotNull(editor(screen)).setQuery("unmatched_soak_fixture", true)
                true
            }
            await("empty result") { screen ->
                val text = screen.findViewById<TextView>(R.id.folderEmptyTextView)
                if (!text.isShown || text.text != screen.getString(R.string.search_no_media)) return@await false
                screen.findViewById<View>(R.id.folderClearFiltersButton).performClick()
            }
            await("cleared results") { screen ->
                val text = screen.findViewById<TextView>(R.id.folderEmptyTextView)
                if (text.text != screen.getString(R.string.search_global_media_prompt_subtitle)) return@await false
                finish(screen)
            }
        } else {
            await("close folder") { screen -> screen is FolderViewActivity && finish(screen) }
        }
        home()
        if (search) {
            check(FolderMediaRepository.getSkeleton(key) == null && FolderMediaRepository.get(key) == null)
        }
    }

    private fun rotateAlbums() {
        // The third album must evict the first. Two albums should fit after the first lap.
        for (album in photoAlbums) {
            val path = "/storage/emulated/0/Pictures/$album"
            val cached = FolderMediaRepository.getCompleteSkeleton(path)
            if (mode == "cross" || cycles == 0) check(cached == null)
            else check(cached?.items?.size == count)
            home(false, album)
            openPhoto(false, path)
            check(FolderMediaRepository.getCompleteSkeleton(path)?.items?.size == count)
        }
    }

    private fun playVideos() {
        home(false)
        val folder = "/storage/emulated/0/Movies/$defaultAlbum"
        val target = openThumbnail(false, folder)
        val playbackThread = checkNotNull(video).play(target, count, ::await)
        await("close playing video") { screen -> screen is MediaViewerActivity && finish(screen) }
        await("player released") { screen ->
            screen is FolderViewActivity && !playbackThread.isAlive && finish(screen)
        }
        home()
    }

    private fun visiblePhoto(pager: ViewPager2): Boolean {
        val row = (pager.getChildAt(0) as RecyclerView)
            .findViewHolderForAdapterPosition(pager.currentItem)?.itemView ?: return false
        val photo = row.findViewById<ImageView>(R.id.photoImageView)
        return photo.drawable is BitmapDrawable && photo.getGlobalVisibleRect(Rect())
    }

    private fun editor(screen: Activity) =
        screen.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.action_search)?.actionView as? SearchView

    private fun finish(screen: Activity): Boolean {
        closed.add(WeakReference(screen))
        screen.finish()
        return true
    }

    private fun sample(stage: String) {
        val runtime = Runtime.getRuntime()
        val gc = Debug.getRuntimeStat("art.gc.gc-count")
        val pss = Debug.getPss()
        val rotation = if (rotating) {
            val allocated = Debug.getRuntimeStat("art.gc.bytes-allocated")
            val gcTime = Debug.getRuntimeStat("art.gc.gc-time")
            " recreated=$recreated allocatedBytes=$allocated gcTimeMs=$gcTime"
        } else ""
        closed.removeAll { it.get() == null }
        Log.i("SoakPerf", "stage=$stage elapsedMs=${now() - start} cycles=$cycles early=$partialOpens " +
            "pid=${android.os.Process.myPid()} pssKiB=$pss heapKiB=${(runtime.totalMemory() - runtime.freeMemory()) / 1024} " +
            "nativeKiB=${Debug.getNativeHeapAllocatedSize() / 1024} maxHeapKiB=${runtime.maxMemory() / 1024} " +
            "gc=$gc liveClosed=${closed.size}" + (video?.sample() ?: "") + rotation)
    }

    /** Dedicated disposable emulator only. ActivityScenario disallows forced activity destruction. */
    @Test
    fun recoverAfterSearchOwnerIsDestroyed() {
        recoverAfterOwnerIsDestroyed(search = true)
    }

    @Test
    fun recoverAfterFolderOwnerIsDestroyed() {
        recoverAfterOwnerIsDestroyed(search = false)
    }

    private fun recoverAfterOwnerIsDestroyed(search: Boolean) {
        assumeTrue(count >= 1000 && args.getString("forceDestroy") == "true")
        val context = instrumentation.targetContext
        check(Settings.Global.getInt(context.contentResolver, Settings.Global.ALWAYS_FINISH_ACTIVITIES, 0) == 1)
        val cancelled = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val pause: suspend () -> Unit = {
            MediaIndexRepository.afterFirstSearchPageForTest = null
            MediaIndexRepository.afterFirstFolderPageForTest = null
            try {
                withTimeout(60_000L) { gate.await() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled.complete(Unit)
                throw e
            }
        }
        try {
            if (search) MediaIndexRepository.afterFirstSearchPageForTest = pause
            else MediaIndexRepository.afterFirstFolderPageForTest = pause
            instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            home(search)
            openPhoto(search, if (search) null else "/storage/emulated/0/Pictures/$defaultAlbum")
            check(cancelled.isCompleted)
            if (search) check(partialOpens == 1) else check(recreated == 1)
        } finally {
            gate.complete(Unit)
            MediaIndexRepository.afterFirstSearchPageForTest = null
            MediaIndexRepository.afterFirstFolderPageForTest = null
            onMain {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .toList().forEach { it.finish() }
            }
        }
    }

    /** Short, separate diagnostic. Never capture media values, object graphs or heap dumps. */
    @Test
    fun countReferencesAfterIdle() {
        val rounds = args.getString("retentionCycles")?.toIntOrNull() ?: 0
        assumeTrue(count >= 1000 && rounds in 1..50)
        val probe = RetentionProbe()
        retention = probe
        ActivityScenario.launch(MainActivity::class.java).use {
            home()
            start = now()
            repeat(rounds) {
                home(true)
                openPhoto(true)
                home(false)
                openPhoto(false)
                cycles++
            }
            sample("end")
            probe.report("end")
            SystemClock.sleep(45_000L)
            sample("idle")
            probe.report("idle")
            repeat(3) { index ->
                Runtime.getRuntime().gc()
                SystemClock.sleep(2000)
                val stage = "gc${index + 1}"
                sample(stage)
                probe.report(stage)
            }
        }
    }

    @Test
    fun repeatInOneProcess() {
        val seconds = args.getString("soakSeconds")?.toLongOrNull() ?: 0L
        assumeTrue(seconds > 0 && count >= (if (mode == "video") 3 else 1000))
        require(mode in listOf("search", "browse", "pair", "cross", "video"))
        val interval = args.getString("sampleSeconds", "300").toLong() * 1000L
        require(seconds in 1..86400 && interval >= 1000)
        ActivityScenario.launch(MainActivity::class.java).use {
            home()
            start = now()
            sample("start")
            var next = start + interval
            do {
                when (mode) {
                    "pair", "cross" -> rotateAlbums()
                    "video" -> playVideos()
                    else -> {
                        // Keep two Viewer visits per cycle in the matched search/browse runs.
                        home(mode == "search")
                        openPhoto(mode == "search")
                        home(false)
                        openPhoto(false)
                    }
                }
                cycles++
                if (cycles == 1 || now() >= next) {
                    sample(if (cycles == 1) "warm" else "cycle")
                    while (next <= now()) next += interval
                }
            } while (now() - start < seconds * 1000L)
            sample("end")
            SystemClock.sleep(45_000L)
            sample("idle")
            // Only after the idle sample. Short-lived destroyed screens can otherwise
            // stay weakly reachable until the next normal collection.
            Runtime.getRuntime().gc()
            SystemClock.sleep(1500)
            sample("afterGc")
            // ART may leave garbage from previous cycles until a later collection.
            // Keep the first sample comparable with older runs.
            if (rotating) {
                for (round in 2..3) {
                    Runtime.getRuntime().gc()
                    SystemClock.sleep(1500)
                    sample("gc$round")
                }
            }
        }
    }
}
