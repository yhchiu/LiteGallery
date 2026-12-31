package org.iurl.litegallery

import android.app.Activity
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.widget.Toolbar
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Opt-in only. Use a disposable emulator. All file actions are restricted to this random album. */
class BatchTrashDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val db by lazy { MediaIndexDatabase.getInstance(context) }
    private val index by lazy { MediaIndexRepository(context) }
    private val token = (InstrumentationRegistry.getArguments().getString("batchRecovery")
        ?.let(UUID::fromString) ?: UUID.randomUUID()).toString()
    private val folder = "/storage/emulated/0/Pictures/lg-batch-$token"
    private val images = MediaStore.Images.Media.getContentUri("external_primary")

    private fun waitFor(label: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for $label" }
            SystemClock.sleep(60)
        }
    }

    /** API 34 can rescan the fixture seconds after a scanner or trash callback. Only wait
     * between independent test steps, never between consent, denial and result assertions. */
    private fun syncFixture() {
        val start = SystemClock.elapsedRealtime()
        var lastChange = start
        var stamp = index.readMediaStoreCheckpoint()
        check(stamp.reusable)
        while (true) {
            SystemClock.sleep(250)
            val next = index.readMediaStoreCheckpoint()
            check(next.reusable && next.version == stamp.version)
            val now = SystemClock.elapsedRealtime()
            if (next != stamp) lastChange = now
            stamp = next
            if (now - start >= 6500 && now - lastChange >= 1500) break
            check(now - start < 30_000) { "MediaStore did not settle after fixture change" }
        }
        runBlocking { index.synchronizeIndexIfNeeded() }
    }

    private fun guard() {
        assumeTrue(Build.VERSION.SDK_INT == 34 && Build.PRODUCT.startsWith("sdk_") &&
            InstrumentationRegistry.getArguments().getString("batchTrash") == "true")
        check(LocalMediaAccess.scope(context) == LocalMediaAccess.MEDIA)
        check(!runBlocking { db.favoriteDao().hasEntries() })
        check(pending().isEmpty())
        check(!File(folder).exists())
    }

    private fun pending() = runBlocking {
        val rows = mutableListOf<PendingMediaChange>()
        while (true) {
            val page = db.mediaChangeDao().unresolved(rows.lastOrNull()?.operationId.orEmpty())
            if (page.isEmpty()) break
            rows.addAll(page)
        }
        rows
    }

    /** A different owner ensures the system consent UI is exercised. No library data is copied. */
    private fun generate(count: Int): List<MediaItemSkeleton> {
        val automation = instrumentation.uiAutomation
        fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand(command)).bufferedReader().use { it.readText() }
        val bytes = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, bytes))
        bitmap.recycle()
        check(shell("mkdir $folder").isBlank())
        val files = Array(count) { "$folder/$token-$it.jpg" }
        val pipes = automation.executeShellCommandRw("tee ${files.joinToString(" ")}")
        ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use { output ->
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use { bytes.writeTo(it) }
            check(output.readBytes().contentEquals(bytes.toByteArray()))
        }
        val scanned = CountDownLatch(count)
        MediaScannerConnection.scanFile(context, files, null) { _, uri -> if (uri != null) scanned.countDown() }
        check(scanned.await(30, TimeUnit.SECONDS))
        syncFixture()
        val rows = runBlocking {
            db.mediaIndexDao().skeletonPage(folder, Long.MAX_VALUE, 0, count + 1)
        }
        check(rows.size == count && rows.map { it.path }.toSet() == files.toSet())
        check(rows.all { it.id > 0 && File(it.path).isFile && !it.isVideo })
        return rows
    }

    private fun seed(rows: List<MediaItemSkeleton>) {
        val stats = FolderDisplayStats(rows.size, rows.sumOf { it.size }, 0)
        val state = MediaSelection(SelectionScope(rows, stats, 0, LocalMediaAccess.MEDIA, index.publishedRevision))
        state.selectAll(true)
        val runner = BatchActionRunner.create(context)
        runBlocking { runner.favorites(state, true) {} }
        check(runner.progress.changed == rows.size)
    }

    private fun saved(rows: List<MediaItemSkeleton>) = runBlocking {
        db.mediaChangeDao().candidates(checkNotNull(MediaStore.getVersion(context, "external_primary")),
            "image", rows.map { it.id }).associateBy { it.identity.mediaStoreId }
    }

    private fun checkFiles(rows: List<MediaItemSkeleton>, trashed: Set<Long>) {
        val byId = rows.associateBy { it.id }
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, MediaColumns._ID +
                " IN (" + rows.joinToString(",") { "?" } + ")")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, rows.map { it.id.toString() }.toTypedArray())
        }
        val columns = arrayOf(MediaColumns._ID, MediaColumns.IS_TRASHED, MediaColumns.SIZE, MediaColumns.DATA)
        context.contentResolver.query(images, columns, args, null)!!.use { cursor ->
            check(cursor.count == rows.size)
            while (cursor.moveToNext()) {
                val row = byId.getValue(cursor.getLong(0))
                val moved = row.id in trashed
                check((cursor.getInt(1) == 1) == moved && cursor.getLong(2) == row.size)
                check(File(row.path).isFile == !moved)
                if (!moved) check(cursor.getString(3) == row.path)
            }
        }
    }

    private fun consent(ids: Set<Long>, action: MediaChangeAction, accept: Boolean) {
        val automation = instrumentation.uiAutomation
        val provider = checkNotNull(context.packageManager.resolveContentProvider("media", 0)).packageName
        val buttonId = if (accept) "android:id/button1" else "android:id/button2"
        waitFor("system $action for ${ids.size} items") {
            val rows = pending()
            if (rows.size != ids.size || rows.any { it.requestId == null }) return@waitFor false
            if (rows.map { it.source.mediaStoreId }.toSet() != ids) return@waitFor false
            check(rows.map { it.requestId }.distinct().size == 1 &&
                rows.all { it.action == action && it.source.mediaType == "image" })
            val window = automation.rootInActiveWindow ?: return@waitFor false
            if (window.packageName?.toString() != provider) return@waitFor false
            val button = window.findAccessibilityNodeInfosByViewId(buttonId).singleOrNull()
                ?: return@waitFor false
            button.isEnabled && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private fun <A : Activity> expect(screen: ActivityScenario<A>, ids: Set<Long>) {
        waitFor("grid of ${ids.size}") {
            var ready = false
            screen.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.recyclerView)
                val rows = (list.adapter as? MediaAdapter)?.currentList ?: return@onActivity
                ready = list.isShown && !list.hasPendingAdapterUpdates() && list.hasWindowFocus() &&
                    rows.size == ids.size && rows.all { it.id in ids && it.path.startsWith("$folder/") } &&
                    activity.findViewById<View>(R.id.folderStatsTextView).isShown &&
                    activity.findViewById<View>(R.id.selectionToolbar)?.isShown != true
            }
            ready
        }
    }

    private fun <A : Activity> select(screen: ActivityScenario<A>, ids: Set<Long>, excludeFirst: Boolean): List<Long> {
        expect(screen, ids)
        var ordered = emptyList<Long>()
        screen.onActivity { activity ->
            val list = activity.findViewById<RecyclerView>(R.id.recyclerView)
            ordered = (list.adapter as MediaAdapter).currentList.map { it.id }
            check(ordered.toSet() == ids)
            val first = list.findViewHolderForAdapterPosition(0)!!.itemView
            check(first.performLongClick())
            val menu = activity.findViewById<Toolbar>(R.id.selectionToolbar).menu
            if (ordered.size > 1) check(menu.performIdentifierAction(R.id.action_select_all, 0))
            if (excludeFirst) check(first.performClick())
            check(menu.findItem(R.id.action_trash_selection).isVisible)
            check(menu.performIdentifierAction(R.id.action_trash_selection, 0))
        }
        waitFor("preflight") {
            val window = instrumentation.uiAutomation.rootInActiveWindow
            window?.packageName?.toString() == context.packageName &&
                window.findAccessibilityNodeInfosByViewId("android:id/button1").isNotEmpty()
        }
        return if (excludeFirst) ordered.drop(1) else ordered
    }

    private fun confirm(accept: Boolean) {
        onView(withId(if (accept) android.R.id.button1 else android.R.id.button2))
            .inRoot(isDialog()).perform(click())
    }

    private fun restore(ids: Set<Long>, tracked: Set<Long> = ids) {
        ActivityScenario.launch(TrashBinActivity::class.java).use { screen ->
            waitFor("only test items in trash") {
                var ready = false
                screen.onActivity { activity ->
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    val rows = (grid.adapter as TrashAdapter).currentList
                    if (rows.size != ids.size || grid.hasPendingAdapterUpdates()) return@onActivity
                    check(rows.map { it.id }.toSet() == ids && rows.all {
                        it.path == android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            it.id).toString()
                    })
                    val first = grid.findViewHolderForAdapterPosition(0)?.itemView ?: return@onActivity
                    check(first.performLongClick())
                    ready = true
                }
                ready
            }
            waitFor("select trash") {
                var ready = false
                screen.onActivity { activity ->
                    val bar = activity.findViewById<Toolbar>(R.id.toolbar)
                    if (ids.size > 1 && !bar.menu.performIdentifierAction(R.id.action_select_all, 0)) return@onActivity
                    check(activity.findViewById<View>(R.id.restoreSelectedButton).performClick())
                    ready = true
                }
                ready
            }
            consent(tracked, MediaChangeAction.RESTORE, true)
            waitFor("restore settled") { pending().isEmpty() }
        }
        syncFixture()
    }

    private fun fixture(count: Int, test: (List<MediaItemSkeleton>) -> Unit) {
        guard()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val previous = prefs.getString("default_group_by", null)
        val rows = generate(count)
        try {
            prefs.edit().putString("default_group_by", "none").commit()
            seed(rows)
            test(rows)
        } finally {
            prefs.edit().putString("default_group_by", previous).commit()
            val entries = saved(rows)
            if (pending().isEmpty() && entries.values.all { it.state == "active" }) runBlocking {
                if (entries.isNotEmpty()) db.favoriteDao().deleteBatch(entries.values.toList())
                db.favoriteChange(false).invoke()
            }
        }
    }

    private fun insertPhoto(name: String): Long {
        val uri = checkNotNull(context.contentResolver.insert(images, ContentValues().apply {
            put(MediaColumns.RELATIVE_PATH, "Pictures/lg-batch-$token/")
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaColumns.IS_PENDING, 1)
        }))
        context.contentResolver.openOutputStream(uri)!!.use {
            val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it))
            bitmap.recycle()
        }
        check(context.contentResolver.update(uri, ContentValues().apply {
            put(MediaColumns.IS_PENDING, 0)
        }, null, null) == 1)
        return ContentUris.parseId(uri)
    }

    @Test fun renameAfterPreflightStopsBeforeSystemRequest() {
        guard()
        val id = insertPhoto("before.jpg")
        syncFixture()
        val row = runBlocking { db.mediaIndexDao().skeletonPage(folder, Long.MAX_VALUE, 0, 2).single() }
        check(row.id == id && row.path == "$folder/before.jpg")
        val state = MediaSelection(SelectionScope(listOf(row), FolderDisplayStats(1, row.size, 0),
            0, LocalMediaAccess.MEDIA, index.publishedRevision))
        state.selectAll(true)
        val executor = MediaTrashExecutor(context)
        val source = runBlocking { executor.inspect(state) {} }
        val uri = ContentUris.withAppendedId(images, id)
        check(context.contentResolver.update(uri, ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "after.jpg")
        }, null, null) == 1)
        val failure = runCatching {
            runBlocking { executor.prepare(source, state, listOf(row), 0) }
        }.exceptionOrNull()
        check(failure is IllegalStateException && pending().isEmpty())
        check(File(folder, "after.jpg").isFile && !File(row.path).exists())
    }

    /** Run in three separate processes. Revoke image access only for the middle step. */
    @Test fun interruptedBatch() {
        val args = InstrumentationRegistry.getArguments()
        val step = args.getString("step")
        assumeTrue(Build.VERSION.SDK_INT == 34 && Build.PRODUCT.startsWith("sdk_") &&
            args.getString("batchTrash") == "true" && args.containsKey("batchRecovery") &&
            step in listOf("seed", "denied", "recover"))
        val marker = File(context.cacheDir, "batch-$token")
        if (step == "seed") {
            guard()
            check(!marker.exists())
            val ids = listOf(insertPhoto("first.jpg"), insertPhoto("second.jpg"), insertPhoto("third.jpg"))
            syncFixture()
            val rows = runBlocking { db.mediaIndexDao().skeletonPage(folder, Long.MAX_VALUE, 0, 4) }
            check(rows.size == 3 && rows.map { it.id }.toSet() == ids.toSet())
            seed(rows)
            val original = saved(rows)
            val executor = MediaTrashExecutor(context)
            val stats = FolderDisplayStats(rows.size, rows.sumOf { it.size }, 0)
            val state = MediaSelection(SelectionScope(rows, stats, 0, LocalMediaAccess.MEDIA, index.publishedRevision))
            state.selectAll(true)
            val request = runBlocking {
                val session = executor.inspect(state) {}
                executor.prepare(session, state, rows, 0)
            }
            check(pending().size == 3 && pending().all { it.requestId == request.batch.request })
            marker.writeText(ids.joinToString("\n") + "\n" + original.getValue(ids.first()).addedAtMs)
            // Simulate losing the result after only one of the three app-owned test files moved.
            val uri = ContentUris.withAppendedId(images, ids.first())
            check(context.contentResolver.update(uri, ContentValues().apply {
                put(MediaColumns.IS_TRASHED, 1)
            }, null, null) == 1)
            checkFiles(rows, setOf(ids.first()))
            return
        }
        val lines = marker.readLines().map { it.toLong() }
        check(lines.size == 4)
        val ids = lines.take(3)
        val before = pending()
        check(before.size == 3 && before.none(MediaChangeCoordinator::currentProcess) &&
            before.map { it.source.mediaStoreId }.toSet() == ids.toSet())
        if (step == "denied") {
            check(LocalMediaAccess.scope(context) !in listOf(LocalMediaAccess.ALL_FILES,
                LocalMediaAccess.MEDIA, LocalMediaAccess.IMAGES))
            runBlocking { FavoriteMediaChanges.recover(context, db) }
            check(pending() == before)
            return
        }
        check(LocalMediaAccess.scope(context) == LocalMediaAccess.MEDIA)
        syncFixture()
        check(pending() == before)
        val repo = FavoriteRepository.create(context)
        val active = runBlocking { checkNotNull(repo.page()).items }
        check(active.map { it.id }.toSet() == ids.drop(1).toSet() && pending().isEmpty())
        val entries = runBlocking { db.mediaChangeDao().candidates(before.first().source.sourceVersion, "image", ids) }
        check(entries.size == 3 && entries.all { it.addedAtMs == lines.last() })
        check(entries.single { it.state == "trash" }.identity.mediaStoreId == ids.first())
        // Verify the test identity before restoring only that owned file.
        val uri = ContentUris.withAppendedId(images, ids.first())
        check(context.contentResolver.update(uri, ContentValues().apply {
            put(MediaColumns.IS_TRASHED, 0)
        }, null, null) == 1)
        syncFixture()
        val restored = runBlocking { db.mediaIndexDao().skeletonPage(folder, Long.MAX_VALUE, 0, 4) }
        check(restored.size == 3 && restored.map { it.id }.toSet() == ids.toSet())
        checkFiles(restored, emptySet())
        runBlocking {
            check(db.favoriteDao().deleteBatch(entries) == 3)
            db.favoriteChange(false).invoke()
        }
        marker.delete()
    }

    @Test fun firstBatchApprovedSecondDeniedAndRestore() = twoBatches(insert = false)

    @Test fun unrelatedInsertStopsBeforeSecondBatch() = twoBatches(insert = true)

    private fun twoBatches(insert: Boolean) = fixture(102) { rows ->
        val ids = rows.map { it.id }.toSet()
        val before = saved(rows)
        val intent = Intent(context, FolderViewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "Test")
        var moved = emptySet<Long>()
        ActivityScenario.launch<FolderViewActivity>(intent).use { screen ->
            val targets = select(screen, ids, excludeFirst = true)
            moved = targets.take(100).toSet()
            val left = ids - moved
            confirm(true)
            val extra = if (insert) {
                waitFor("first confirmed selection") { pending().size == 100 }
                setOf(insertPhoto("late-$token.jpg"))
            } else emptySet()
            consent(moved, MediaChangeAction.TRASH, true)
            if (!insert) consent(setOf(targets.last()), MediaChangeAction.TRASH, false)
            waitFor("both batches") { pending().isEmpty() }
            expect(screen, left + extra)
            if (insert) check(File(folder, "late-$token.jpg").isFile)
            checkFiles(rows, moved)
            val after = saved(rows)
            for (id in ids) {
                check(after.getValue(id).state == if (id in moved) "trash" else "active")
                check(after.getValue(id).addedAtMs == before.getValue(id).addedAtMs)
            }
        }
        restore(moved)
        checkFiles(rows, emptySet())
        check(saved(rows) == before)
    }

    @Test fun recreateDuringConsentSettlesFavoritesAndUntrackedFiles() = fixture(3) { rows ->
        val ids = rows.map { it.id }.toSet()
        val before = saved(rows)
        val search = GlobalSearchResultsActivity.createIntent(context, token, MediaTypeFilter.IMAGES,
            null, null, 100_000).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        var moved = emptySet<Long>()
        var tracked = emptySet<Long>()
        ActivityScenario.launch<GlobalSearchResultsActivity>(search).use { screen ->
            expect(screen, ids)
            val second = mutableListOf<Long>()
            screen.onActivity { activity ->
                val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                second.add((grid.adapter as MediaAdapter).currentList[1].id)
            }
            runBlocking {
                check(db.favoriteDao().delete(before.getValue(second.single())) == 1)
                db.favoriteChange(true).invoke()
            }
            moved = select(screen, ids, true).toSet()
            check(second.single() in moved)
            tracked = moved - second.single()
            confirm(true)
            waitFor("one journal entry") {
                pending().singleOrNull()?.let { it.requestId != null && it.source.mediaStoreId in tracked } == true &&
                    instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() ==
                    context.packageManager.resolveContentProvider("media", 0)?.packageName
            }
            // ActivityScenario.recreate first requires RESUMED, which is impossible while
            // MediaProvider owns the foreground. Recreate the paused activity directly.
            lateinit var old: GlobalSearchResultsActivity
            screen.onActivity { old = it; it.recreate() }
            waitFor("replacement behind consent") {
                var replaced = false
                instrumentation.runOnMainSync {
                    replaced = old.isDestroyed && ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.PAUSED).any { it is GlobalSearchResultsActivity && it !== old }
                }
                replaced
            }
            consent(tracked, MediaChangeAction.TRASH, true)
            waitFor("pending request after rotation") { pending().isEmpty() }
            expect(screen, ids - moved)
            checkFiles(rows, moved)
            check(saved(rows)[tracked.single()]?.state == "trash")
        }
        restore(moved, tracked)
        checkFiles(rows, emptySet())
        check(saved(rows) == before - (moved - tracked))
    }

    @Test fun cancelInSearchAndApproveFromFavorites() = fixture(2) { rows ->
        val ids = rows.map { it.id }.toSet()
        val search = GlobalSearchResultsActivity.createIntent(context, token, MediaTypeFilter.IMAGES,
            null, null, 100_000).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<GlobalSearchResultsActivity>(search).use { screen ->
            select(screen, ids, false)
            confirm(false)
            checkFiles(rows, emptySet())
            check(pending().isEmpty())
            screen.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            expect(screen, ids)
            select(screen, ids, false)
            confirm(true)
            consent(ids, MediaChangeAction.TRASH, false)
            waitFor("rejected at first prompt") { pending().isEmpty() }
            expect(screen, ids)
            checkFiles(rows, emptySet())
        }
        ActivityScenario.launch<GlobalSearchResultsActivity>(GlobalSearchResultsActivity.favoritesIntent(context)).use { screen ->
            val moved = select(screen, ids, true).toSet()
            confirm(true)
            consent(moved, MediaChangeAction.TRASH, true)
            waitFor("favorite moved") { pending().isEmpty() }
            expect(screen, ids - moved)
            checkFiles(rows, moved)
            restore(moved)
        }
        checkFiles(rows, emptySet())
        check(saved(rows).values.all { it.state == "active" })
    }

    @Test fun trashFromManualAlbumRestoresAllLinksWithoutFavorites() = fixture(2) { rows ->
        val store = VirtualAlbumRepository(db)
        val albums = runBlocking {
            check(!db.albumDao().hasAlbums())
            val stats = FolderDisplayStats(rows.size, rows.sumOf { it.size }, 0)
            val state = MediaSelection(SelectionScope(rows, stats, 0, LocalMediaAccess.MEDIA, index.publishedRevision))
            state.selectAll(true)
            BatchActionRunner.create(context).favorites(state, false) {}
            check(!db.favoriteDao().hasEntries())
            listOf("A", "B").map {
                val album = checkNotNull(store.save("$token-$it"))
                val runner = BatchActionRunner.create(context)
                runner.change(state, true, album) {}
                check(runner.progress.changed == rows.size)
                album
            }
        }
        val ids = rows.map { it.id }.toSet()
        fun verify(expected: Set<Long>) = runBlocking {
            val repository = FavoriteRepository.create(context)
            for (album in albums) {
                val page = checkNotNull(repository.page(albumId = album.id))
                check(page.items.map { it.id }.toSet() == expected)
            }
            check(!db.favoriteDao().hasEntries())
        }
        val intent = GlobalSearchResultsActivity.albumIntent(context, albums.first())
        ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { screen ->
            select(screen, ids, false)
            confirm(true)
            consent(ids, MediaChangeAction.TRASH, false)
            waitFor("rejected") { pending().isEmpty() }
            expect(screen, ids)
            verify(ids)
            val moved = select(screen, ids, true).toSet()
            confirm(true)
            consent(moved, MediaChangeAction.TRASH, true)
            waitFor("manual member trashed") { pending().isEmpty() }
            expect(screen, ids - moved)
            checkFiles(rows, moved)
            verify(ids - moved)
            restore(moved)
        }
        checkFiles(rows, emptySet())
        verify(ids)
        runBlocking { albums.forEach { store.delete(it) } }
    }
}
