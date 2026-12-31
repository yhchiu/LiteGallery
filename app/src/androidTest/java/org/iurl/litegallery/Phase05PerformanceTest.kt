package org.iurl.litegallery

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.lang.ref.WeakReference
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger

/** Explicit, isolated 100k emulator fixture only. Each case starts a fresh test process. */
class Phase05PerformanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext
    private val db by lazy { MediaIndexDatabase.getInstance(context) }
    private val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"
    private val prefix = "Phase05-Bench-"
    private val definition = SavedSearchDefinition("IMG", SearchFilterState(), "date_desc", FolderGroupBy.NONE)
    private val rules = AtomicInteger()
    private val members = AtomicInteger()
    private val search = AtomicInteger()
    private val reads = AtomicInteger()

    @Volatile private var expectedAlbum: Long? = null

    private fun count(sql: String, args: List<Any?>) {
        if (!sql.trimStart().startsWith("SELECT", ignoreCase = true)) return
        reads.incrementAndGet()
        if ("saved_searches" in sql || "virtual_albums" in sql) rules.incrementAndGet()
        if ("virtual_album_members" in sql) {
            members.incrementAndGet()
            expectedAlbum?.let { check((args.firstOrNull() as? Number)?.toLong() == it) }
        }
        // Count the six-column search projection even when no name pattern was supplied.
        if (sql.startsWith("SELECT mediaStoreId AS id, path, name, dateModifiedMs AS dateModified, ") &&
            "AS isVideo FROM media_items" in sql) search.incrementAndGet()
    }

    private fun reset() {
        rules.set(0)
        members.set(0)
        search.set(0)
        reads.set(0)
    }

    private fun now() = SystemClock.elapsedRealtime()
    private fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
    private fun log(label: String, start: Long, bytes: Long) {
        val elapsed = now() - start
        Log.i("Phase05", "case=$label elapsedMs=$elapsed bytes=${allocated() - bytes} " +
            "reads=$reads rules=$rules members=$members search=$search pssKiB=${Debug.getPss()} " +
            "nativeKiB=${Debug.getNativeHeapAllocatedSize() / 1024} gc=${Debug.getRuntimeStat("art.gc.gc-count")}")
    }

    private fun main(block: () -> Boolean): Boolean {
        val task = FutureTask<Boolean> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun screen() = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).singleOrNull()

    private fun await(label: String, predicate: (Activity) -> Boolean) {
        val end = now() + 30_000
        while (!main { screen()?.let(predicate) == true }) {
            check(now() < end) { "Timeout: $label" }
            SystemClock.sleep(16)
        }
    }

    @Test fun measure() {
        assumeTrue(BuildConfig.DEBUG && Build.PRODUCT.startsWith("sdk_") &&
            args.getString("phase05") == "100000" && Build.VERSION.SDK_INT >= 30)
        check(LocalMediaAccess.scope(context).fullLibrary)
        val mode = checkNotNull(args.getString("phaseMode"))
        MediaIndexDatabase.queryProbe = RoomDatabase.QueryCallback(::count)
        try {
            val count = runBlocking {
                val folderRow = db.mediaIndexDao().getFolders().single()
                check(folderRow.path == folder && folderRow.itemCount == 100_000 && folderRow.imageCount == 100_000)
                val labels = db.savedSearchDao().labels()
                check(labels.all { it.name.startsWith(prefix) })
                check(reads.get() > 0 && rules.get() >= 1)
                labels.size
            }
            when (mode) {
                "seed" -> seed(count, checkNotNull(args.getString("ruleCount")).toInt())
                "idle" -> {
                    check(count == checkNotNull(args.getString("ruleCount")).toInt())
                    if (count == 0) check(runBlocking { !db.albumDao().hasAlbums() })
                    idle(count)
                }
                "manual" -> populate()
                "categories" -> categories()
                "release" -> checkReleased()
                "clear" -> clear()
                else -> open(mode)
            }
        } finally {
            MediaIndexDatabase.queryProbe = null
        }
    }

    private fun seed(current: Int, total: Int) = runBlocking {
        check(current in 0..total && total in listOf(10, 100))
        val json = SavedSearchCodec.encode(definition)
        db.withTransaction {
            for (i in current until total) {
                db.savedSearchDao().insert(SavedSearch(name = prefix + i, definitionVersion = SavedSearchCodec.VERSION,
                    definitionJson = json, showAsAlbum = true, updatedAt = i.toLong()))
            }
        }
    }

    private fun idle(total: Int) {
        reset()
        var bytes = allocated()
        var start = now()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("home") { it.findViewById<TextView>(R.id.overviewTotal)?.text?.let { t -> t != "…" } == true }
            log("home$total", start, bytes)
            SystemClock.sleep(500)
        }
        val folderIntent = Intent(context, FolderViewActivity::class.java)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteGalleryBench")
        start = now()
        bytes = allocated()
        ActivityScenario.launch<FolderViewActivity>(folderIntent).use {
            await("folder") { it.findViewById<View>(R.id.folderStatsTextView)?.isShown == true &&
                (it.findViewById<RecyclerView>(R.id.recyclerView)?.childCount ?: 0) > 0 }
            log("folder$total", start, bytes)
            SystemClock.sleep(500)
        }
        check(rules.get() == 0 && members.get() == 0 && search.get() == 0)
        reset()
        bytes = allocated()
        start = now()
        val library = AlbumLibraryActivity.createIntent(context, 100_000)
        ActivityScenario.launch<AlbumLibraryActivity>(library).use { scenario ->
            await("library") {
                if (total == 0) it.findViewById<View>(R.id.statusAction)?.isShown == true
                else it.findViewById<RecyclerView>(R.id.albumItems)?.childCount?.let { n -> n > 0 } == true
            }
            log("library$total", start, bytes)
            if (total > 32) {
                bytes = allocated()
                start = now()
                scenario.onActivity { check(it.findViewById<View>(R.id.nextPage).performClick()) }
                await("second page") {
                    it.findViewById<View>(R.id.previousPage)?.isEnabled == true &&
                        it.findViewById<RecyclerView>(R.id.albumItems)?.isShown == true
                }
                log("page$total", start, bytes)
            }
        }
        check(members.get() == 0 && search.get() == 0 && rules.get() == if (total > 32) 2 else 1)
    }

    private fun populate() = runBlocking {
        check(!db.albumDao().hasAlbums())
        val stamp = MediaIndexRepository(context, db).readMediaStoreCheckpoint()
        check(stamp.reusable && db.mediaIndexDao().getSyncState(stamp.volumeName)?.version == stamp.version)
        val version = checkNotNull(android.provider.MediaStore.getVersion(context, "external_primary"))
        val store = VirtualAlbumRepository(db)
        val small = checkNotNull(store.save(prefix + "small"))
        val large = checkNotNull(store.save(prefix + "large"))
        var date = Long.MAX_VALUE
        var id = 0L
        repeat(200) { page ->
            val items = db.mediaIndexDao().skeletonPage(folder, date, id, 500)
            check(items.size == 500)
            val batch = db.mediaIndexDao().findByPaths(items.map { it.path }).map {
                check(it.generationAdded > 0 && it.sizeBytes > 0 && it.dateModifiedMs > 0)
                val identity = FavoriteIdentity("external_primary", version, it.mediaType, it.mediaStoreId,
                    it.generationAdded, it.sizeBytes, it.dateModifiedMs)
                AlbumMember(large.id, FavoriteEntity(identity, 1000))
            }
            check(batch.size == 500)
            db.albumDao().add(batch)
            if (page == 0) db.albumDao().add(batch.take(10).map { it.copy(albumId = small.id) })
            date = items.last().dateModified
            id = items.last().id
        }
    }

    private fun clear() = runBlocking {
        for (album in db.albumDao().choices(10, 0)) {
            if (album.name == prefix + "small" || album.name == prefix + "large") {
                VirtualAlbumRepository(db).delete(album)
            }
        }
        db.withTransaction {
            for (label in db.savedSearchDao().labels()) {
                val row = checkNotNull(db.savedSearchDao().get(label.id))
                check(row.name.startsWith(prefix) && row.decode() == definition)
                check(db.savedSearchDao().delete(row.id, row.updatedAt) == 1)
            }
        }
    }

    // Run separately from timing. Each pass opens and destroys a new screen in the same process.
    private fun checkReleased() {
        val album = runBlocking { checkNotNull(db.albumDao().named(prefix + "large")) }
        expectedAlbum = album.id
        repeat(3) { iteration ->
            val intent = GlobalSearchResultsActivity.albumIntent(context, album)
            val refs = ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { scenario ->
                await("all members") {
                    it.findViewById<View>(R.id.folderStatsTextView).isShown &&
                        it.findViewById<RecyclerView>(R.id.recyclerView).adapter?.itemCount == 100_000
                }
                lateinit var activity: WeakReference<Activity>
                lateinit var rows: WeakReference<List<MediaItemSkeleton>>
                scenario.onActivity {
                    activity = WeakReference(it)
                    val adapter = it.findViewById<RecyclerView>(R.id.recyclerView).adapter as MediaAdapter
                    rows = WeakReference(adapter.currentList)
                }
                activity to rows
            }
            instrumentation.waitForIdleSync()
            repeat(8) {
                if (refs.first.get() != null || refs.second.get() != null) {
                    SystemClock.sleep(250)
                    Runtime.getRuntime().gc()
                    System.runFinalization()
                }
            }
            val retained = refs.second.get()?.size ?: 0
            val activities = if (refs.first.get() == null) 0 else 1
            val runtime = Runtime.getRuntime()
            val heap = (runtime.totalMemory() - runtime.freeMemory()) / 1024
            val fds = checkNotNull(java.io.File("/proc/self/fd").list()).size
            Log.i("Phase05", "case=release cycle=$iteration retained=$retained activities=$activities " +
                "fds=$fds javaKiB=$heap nativeKiB=${Debug.getNativeHeapAllocatedSize() / 1024} pssKiB=${Debug.getPss()}")
            check(activities == 0 && retained == 0)
        }
    }

    private fun open(mode: String) {
        reset()
        val cancel = mode.startsWith("cancel")
        val kind = mode.removePrefix("cancel")
        val expected = if (kind == "small") 10 else 100_000
        val manual = kind == "small" || kind == "large"
        val intent = when (kind) {
            "direct" -> GlobalSearchResultsActivity.createIntent(context, "IMG", SearchFilterState(), expected)
            "saved" -> {
                val preview = now()
                val bytes = allocated()
                val row = runBlocking { checkNotNull(db.savedSearchDao().named(prefix + 0)) }
                val decoded = checkNotNull(row.decode())
                log("preview", preview, bytes)
                GlobalSearchResultsActivity.savedIntent(context, row.name, decoded, expected)
            }
            "small", "large" -> {
                val album = runBlocking { checkNotNull(db.albumDao().named(prefix + kind)) }
                expectedAlbum = album.id
                GlobalSearchResultsActivity.albumIntent(context, album)
            }
            else -> error("Unknown phaseMode")
        }
        reset()
        val probe = FirstThumbnailProbe(GlobalSearchResultsActivity::class.java, false)
        val before = Debug.getPss()
        val bytes = allocated()
        val start = now()
        if (!cancel) instrumentation.runOnMainSync { probe.start() }
        try {
            ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { scenario ->
                await("first rows") { (it.findViewById<RecyclerView>(R.id.recyclerView)?.adapter?.itemCount ?: 0) > 0 }
                val first = now() - start
                if (cancel) {
                    scenario.onActivity { it.finish() }
                } else {
                    await("complete $mode") {
                        it.findViewById<View>(R.id.folderStatsTextView)?.isShown == true &&
                            it.findViewById<RecyclerView>(R.id.recyclerView)?.adapter?.itemCount == expected &&
                            probe.committed
                    }
                }
                Log.i("Phase05", "case=$mode firstAdapterMs=$first beforeKiB=$before")
                log(mode, start, bytes)
            }
        } finally {
            if (!cancel) instrumentation.runOnMainSync { probe.stop() }
        }
        SystemClock.sleep(500)
        val done = search.get() + members.get()
        SystemClock.sleep(500)
        check(done == search.get() + members.get())
        if (manual) check(search.get() == 0 && members.get() > 0)
        else check(search.get() > 0 && members.get() == 0 && rules.get() == 0)
        if (cancel) check(done < 21)
        log("exit-$mode", start, bytes)
    }

    private fun categories() = runBlocking {
        val index = MediaIndexRepository(context, db)
        val anchor = db.mediaIndexDao().skeletonPage(folder, Long.MAX_VALUE, 0, 1).single()
        val zone = java.time.ZoneId.systemDefault()
        val month = java.time.YearMonth.from(java.time.Instant.ofEpochMilli(anchor.dateModified).atZone(zone))
        val monthly = MediaSearchQuery(dateRange = MediaCategories.range(month, zone))
        val positive = MediaSearchQuery(sizeRangeBytes = 1L..Long.MAX_VALUE)
        val large = MediaSearchQuery(sizeRangeBytes = MediaCategories.minimum(100))
        for ((name, query, sort) in listOf(
            Triple("threshold", large, "date_desc"),
            Triple("date", positive, "date_desc"),
            Triple("size", positive, "size_desc"),
            Triple("month", monthly, "date_desc")
        )) {
            reset()
            var first = -1L
            var total = -1
            var last = Long.MAX_VALUE
            val bytes = allocated()
            val start = now()
            index.searchMediaStreamed(query, sort).collect { event ->
                val rows = when (event) {
                    is LoadEvent.Failed -> throw event.error
                    is LoadEvent.FirstScreen -> {
                        first = now() - start
                        event.items
                    }
                    is LoadEvent.Progress -> {
                        if (event.isFinal) total = event.totalLoaded
                        event.deltaItems
                    }
                }
                for (item in rows) {
                    val key = if (sort == "date_desc") item.dateModified else item.size
                    check(key <= last && query.matches(item))
                    last = key
                }
            }
            check(total >= 0 && first >= 0)
            if (query == positive) check(total == 100_000)
            if (query == monthly) check(total > 0)
            check(members.get() == 0 && rules.get() == 0 && search.get() > 0)
            Log.i("Phase05", "case=$name categoryFirstMs=$first rows=$total")
            log(name, start, bytes)
        }
    }
}
