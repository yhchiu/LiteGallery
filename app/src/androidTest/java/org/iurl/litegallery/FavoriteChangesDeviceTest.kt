package org.iurl.litegallery

import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Opt-in, disposable emulator. Only files created in this test's unique album may be edited. */
class FavoriteChangesDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val db by lazy { MediaIndexDatabase.getInstance(context) }
    private val favorites by lazy { FavoriteRepository.create(context) }
    private val arguments = InstrumentationRegistry.getArguments()
    private val token = arguments.getString("recoveryToken")?.let(UUID::fromString) ?: UUID.randomUUID()
    private val folder = "Pictures/lg-favorite-$token/"
    private val created = mutableSetOf<Uri>()

    private fun insert(name: String): Uri {
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"),
            ContentValues().apply {
                put(MediaColumns.DISPLAY_NAME, name)
                put(MediaColumns.RELATIVE_PATH, folder)
                put(MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaColumns.IS_PENDING, 1)
            }))
        created.add(uri)
        checkNotNull(resolver.openOutputStream(uri)).use {
            val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it))
            bitmap.recycle()
        }
        check(resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null) == 1)
        return uri
    }

    private fun waitFor(label: String, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < end) { "Timeout: $label" }
            SystemClock.sleep(80)
        }
    }

    private fun sync() = runBlocking { MediaIndexRepository(context).synchronizeIndexIfNeeded() }

    private fun current(id: Long) = runBlocking {
        db.mediaChangeDao().candidates(checkNotNull(MediaStore.getVersion(context, "external_primary")),
            "image", listOf(id)).singleOrNull()
    }

    private fun viewer(item: MediaItemSkeleton, button: Int, action: () -> Unit) {
        check(item.path.substringAfter("/storage/emulated/0/").startsWith(folder))
        val album = checkNotNull(File(item.path).parent)
        FolderMediaRepository.handOffToViewer(album, listOf(item))
        val intent = Intent(context, MediaViewerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, album)
            putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, item.path)
            putExtra(MediaViewerActivity.EXTRA_CURRENT_POSITION, 0)
        }
        ActivityScenario.launch<MediaViewerActivity>(intent).use { screen ->
            waitFor("target photo") {
                var ready = false
                screen.onActivity { activity ->
                    val pager = activity.findViewById<ViewPager2>(R.id.viewPager)
                    val rows = pager.adapter as? MediaViewerAdapter ?: return@onActivity
                    val row = rows.currentList.getOrNull(pager.currentItem) ?: return@onActivity
                    check(row.id == item.id && row.path == item.path)
                    ready = activity.findViewById<View>(button).performClick()
                }
                ready
            }
            action()
        }
    }

    private fun trash(item: MediaItemSkeleton) {
        viewer(item, R.id.deleteButton) {
            onView(withId(R.id.moveToTrashCheckBox)).inRoot(isDialog()).check(matches(isChecked()))
            onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
            waitFor("trashed favorite") { current(item.id)?.state == "trash" }
        }
        check(!File(item.path).exists())
        sync()
        check(runBlocking { favorites.page()?.items?.isEmpty() == true })
    }

    private fun fromTrash(id: Long, restore: Boolean, confirm: Boolean = false) {
        ActivityScenario.launch(TrashBinActivity::class.java).use { screen ->
            waitFor("trash row") {
                var clicked = false
                screen.onActivity { activity ->
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    val rows = grid.adapter as TrashAdapter
                    val position = rows.currentList.indexOfFirst { it.id == id }
                    if (position < 0 || grid.hasPendingAdapterUpdates()) return@onActivity
                    val item = rows.currentList[position]
                    check(item.path == ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id).toString())
                    val row = grid.findViewHolderForAdapterPosition(position)?.itemView ?: return@onActivity
                    val button = if (restore) R.id.restoreButton else R.id.permanentDeleteButton
                    clicked = row.findViewById<View>(button).performClick()
                }
                clicked
            }
            if (!restore) onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
            if (confirm) consent(id, if (restore) MediaChangeAction.RESTORE else MediaChangeAction.PURGE, true)
            waitFor("settled trash action") {
                if (restore) current(id)?.state == "active" else current(id) == null
            }
        }
        sync()
    }

    @Test fun unrelatedChangeBlocksStaleEditsUntilIndexRefresh() {
        assumeTrue(Build.VERSION.SDK_INT >= 30 && Build.PRODUCT.startsWith("sdk_") &&
            arguments.getString("favoriteChanges") == "true")
        check(LocalMediaAccess.scope(context).fullLibrary)
        check(!runBlocking { db.favoriteDao().hasEntries() })
        try {
            val uri = insert("saved.jpg")
            val id = ContentUris.parseId(uri)
            val path = resolver.query(uri, arrayOf(MediaColumns.DATA), null, null, null)!!.use {
                check(it.moveToFirst())
                it.getString(0)
            }
            sync()
            runBlocking {
                val row = db.mediaIndexDao().findByPaths(listOf(path)).single().toMediaItemSkeleton()
                check(row.id == id)
                val target = checkNotNull(favorites.selection(row))
                check(favorites.set(target, true, 1234))
                val before = checkNotNull(favorites.selection(row))
                check(before.selected)
                check(favorites.visible(listOf(row)) == setOf(row))

                // The provider generation can move again after a system trash operation.
                // Force that condition deterministically without relying on a timer.
                val unrelated = insert("unrelated.jpg")
                check(favorites.selection(row) == null)
                check(favorites.visible(listOf(row)) == null)
                check(!favorites.set(before, false, 0))
                check(current(id)?.addedAtMs == 1234L)
                check(current(ContentUris.parseId(unrelated)) == null)

                MediaIndexRepository(context).synchronizeIndexIfNeeded()
                check(favorites.selection(row) == before)
                check(favorites.visible(listOf(row)) == setOf(row))
                check(checkNotNull(favorites.page()).items.single() == row)
                check(favorites.set(before, false, 0))
                check(!db.favoriteDao().hasEntries())
            }
        } finally {
            cleanUp()
        }
    }

    @Test fun renameTrashRestoreAndPurge() {
        assumeTrue(Build.VERSION.SDK_INT >= 30 && Build.PRODUCT.startsWith("sdk_") &&
            InstrumentationRegistry.getArguments().getString("favoriteChanges") == "true")
        check(LocalMediaAccess.scope(context).fullLibrary)
        check(!runBlocking { db.favoriteDao().hasEntries() })
        check(TrashBinStore.getTrashedRecords(context).isEmpty())
        try {
            val uri = insert("one.jpg")
            val path = resolver.query(uri, arrayOf(MediaColumns.DATA), null, null, null)!!.use {
                check(it.moveToFirst())
                it.getString(0)
            }
            sync()
            val photo = runBlocking { db.mediaIndexDao().findByPaths(listOf(path)).single().toMediaItemSkeleton() }
            check(photo.id == ContentUris.parseId(uri))
            runBlocking {
                check(favorites.set(checkNotNull(favorites.selection(photo)), true, 1234))
            }
            val newPath = File(File(path).parent, "two.jpg")
            viewer(photo, R.id.renameButton) {
                onView(withId(R.id.renameEditText)).inRoot(isDialog()).perform(replaceText("two"))
                onView(withText(R.string.ok)).inRoot(isDialog()).perform(click())
                waitFor("rename and resolve") {
                    newPath.isFile && runBlocking { db.mediaChangeDao().unresolved("").isEmpty() }
                }
            }
            sync()
            val renamed = runBlocking { checkNotNull(favorites.page()).items.single() }
            check(renamed.path == newPath.path && !File(path).exists())
            check(current(renamed.id)?.addedAtMs == 1234L)
            val renamedUri = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri("external_primary"), renamed.id)
            created.add(renamedUri)

            // Simulate cancellation of a deferred delete and a duplicate, late result.
            runBlocking {
                val tracker = checkNotNull(FavoriteMediaChanges.open(context))
                val item = renamed.toMediaItem()
                val ref = checkNotNull(MediaRefResolver.resolveFile(resolver, item))
                val change = checkNotNull(tracker.prepare(item, ref, MediaChangeAction.DELETE))
                val request = checkNotNull(tracker.attach(listOf(change)))
                FavoriteMediaChanges.finishRequest(context, request, false)
                FavoriteMediaChanges.finishRequest(context, request, true)
            }
            check(current(renamed.id)?.state == "active" && newPath.isFile)
            trash(renamed)
            val other = insert("two.jpg")
            fromTrash(renamed.id, restore = true)
            val restored = runBlocking { checkNotNull(favorites.page()).items.single() }
            check(restored.id == renamed.id && restored.id != ContentUris.parseId(other))
            check(restored.path != newPath.path && File(restored.path).isFile && newPath.isFile)
            trash(restored)
            fromTrash(restored.id, restore = false)
            check(runBlocking { db.mediaChangeDao().unresolved("").isEmpty() && !db.favoriteDao().hasEntries() })
            check(newPath.isFile)
        } finally {
            cleanUp()
        }
    }

    private fun cleanUp() {
        for (uri in created) {
            // A purged item URI can throw SecurityException even for the former owner.
            resolver.delete(MediaStore.Images.Media.getContentUri("external_primary"),
                "${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns._ID} = ?",
                arrayOf(folder, ContentUris.parseId(uri).toString()))
            val saved = current(ContentUris.parseId(uri)) ?: continue
            if (saved.addedAtMs == 1234L) runBlocking {
                db.mediaChangeDao().unresolved("").filter { it.source == saved.identity }
                    .forEach { db.mediaChangeDao().complete(it.operationId) }
                db.favoriteDao().delete(saved)
            }
        }
        sync()
    }

    private fun consent(id: Long, action: MediaChangeAction, accept: Boolean) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val provider = checkNotNull(context.packageManager.resolveContentProvider("media", 0)).packageName
        val buttonId = if (accept) "android:id/button1" else "android:id/button2"
        waitFor("system $action confirmation") {
            val change = runBlocking { db.mediaChangeDao().unresolved("").singleOrNull() }
                ?: return@waitFor false
            check(change.source.mediaStoreId == id && change.action == action)
            if (change.requestId == null) return@waitFor false
            val window = automation.rootInActiveWindow ?: return@waitFor false
            if (window.packageName?.toString() != provider) return@waitFor false
            val button = window.findAccessibilityNodeInfosByViewId(buttonId).singleOrNull()
                ?: return@waitFor false
            button.isEnabled && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private fun cancelMixedRestore(foreignId: Long) {
        val uri = insert("owned.jpg")
        sync()
        val path = "/storage/emulated/0/${folder}owned.jpg"
        val photo = runBlocking { db.mediaIndexDao().findByPaths(listOf(path)).single().toMediaItemSkeleton() }
        check(photo.id == ContentUris.parseId(uri) && photo.id != foreignId)
        runBlocking { check(favorites.set(checkNotNull(favorites.selection(photo)), true, 1234)) }
        trash(photo)
        ActivityScenario.launch(TrashBinActivity::class.java).use { screen ->
            waitFor("owned and non-owned rows") {
                var clicked = false
                screen.onActivity { activity ->
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    val rows = (grid.adapter as TrashAdapter).currentList
                    if (rows.isEmpty() || grid.hasPendingAdapterUpdates()) return@onActivity
                    val views = listOf(photo.id, foreignId).map { id ->
                        val expected = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                        val index = rows.indexOfFirst { it.id == id && it.path == expected.toString() }
                        if (index < 0) return@onActivity
                        grid.findViewHolderForAdapterPosition(index)?.itemView ?: return@onActivity
                    }
                    check(views.first().performLongClick())
                    check(views.last().performClick())
                    check(activity.findViewById<View>(R.id.restoreSelectedButton).performClick())
                    clicked = true
                }
                clicked
            }
            consent(foreignId, MediaChangeAction.RESTORE, false)
            waitFor("mixed restore after denial") {
                var refreshed = false
                screen.onActivity { activity ->
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    val rows = (grid.adapter as TrashAdapter).currentList
                    refreshed = rows.none { it.id == photo.id } && rows.any { it.id == foreignId }
                }
                refreshed && current(photo.id)?.state == "active" && current(foreignId)?.state == "trash"
            }
        }
        sync()
        check(runBlocking { checkNotNull(favorites.page()).items.single() } == photo)
        val prefs = context.getSharedPreferences("delete_prefs", 0)
        val moveToTrash = prefs.getBoolean("delete_move_to_trash", true)
        try {
            viewer(photo, R.id.deleteButton) {
                onView(withId(R.id.moveToTrashCheckBox)).inRoot(isDialog()).check(matches(isChecked())).perform(click())
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                waitFor("direct delete") { !File(path).exists() && current(photo.id) == null }
            }
        } finally {
            prefs.edit().putBoolean("delete_move_to_trash", moveToTrash).apply()
        }
        sync()
    }

    @Test fun systemConfirmation() {
        assumeTrue(Build.VERSION.SDK_INT == 34 && Build.PRODUCT.startsWith("sdk_") &&
            arguments.getString("favoriteConsent") == "true")
        check(LocalMediaAccess.scope(context) == LocalMediaAccess.MEDIA)
        check(!runBlocking { db.favoriteDao().hasEntries() })
        check(TrashBinStore.getTrashedRecords(context).isEmpty())
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

        // Create exactly one synthetic non-owned image. No data is copied from the library.
        val path = "/storage/emulated/0/${folder}consent.jpg"
        check(!File(path).exists())
        val bytes = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, bytes))
        bitmap.recycle()
        shell("mkdir /storage/emulated/0/${folder.dropLast(1)}")
        val pipes = automation.executeShellCommandRw("tee $path")
        ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use { output ->
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use { bytes.writeTo(it) }
            check(output.readBytes().contentEquals(bytes.toByteArray()))
        }
        shell("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$path")
        waitFor("non-owned photo") {
            resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaColumns._ID),
                "${MediaColumns.DATA} = ?", arrayOf(path), null)?.use { it.count == 1 } == true
        }
        sync()
        val photo = runBlocking { db.mediaIndexDao().findByPaths(listOf(path)).single().toMediaItemSkeleton() }
        check(photo.path == path)
        runBlocking { check(favorites.set(checkNotNull(favorites.selection(photo)), true, 1234)) }

        fun requestTrash(accept: Boolean) {
            viewer(photo, R.id.deleteButton) {
                onView(withId(R.id.moveToTrashCheckBox)).inRoot(isDialog()).check(matches(isChecked()))
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                consent(photo.id, MediaChangeAction.TRASH, accept)
                val state = if (accept) "trash" else "active"
                waitFor("favorite $state") { current(photo.id)?.state == state }
            }
            check(File(path).exists() != accept)
            sync()
        }
        requestTrash(false)
        check(runBlocking { checkNotNull(favorites.page()).items.single() } == photo)
        requestTrash(true)
        cancelMixedRestore(photo.id)
        fromTrash(photo.id, restore = true, confirm = true)
        check(runBlocking { checkNotNull(favorites.page()).items.single() } == photo)
        requestTrash(true)
        fromTrash(photo.id, restore = false, confirm = true)
        check(runBlocking { db.mediaChangeDao().unresolved("").isEmpty() && !db.favoriteDao().hasEntries() })
    }

    /** Run seed and verify with one random token and force-stop the app between them. */
    @Test fun interruptedChanges() {
        assumeTrue(Build.VERSION.SDK_INT >= 30 && Build.PRODUCT.startsWith("sdk_") &&
            arguments.containsKey("recoveryToken") && arguments.getString("recoveryStep") in listOf("seed", "verify"))
        check(LocalMediaAccess.scope(context).fullLibrary)
        val fixture = File(context.cacheDir, "favorite-recovery-$token")
        val dao = db.mediaChangeDao()
        if (arguments.getString("recoveryStep") == "seed") {
            check(!fixture.exists() && !runBlocking { db.favoriteDao().hasEntries() })
            val uris = listOf("kept.jpg", "trash.jpg", "deleted.jpg").map(::insert)
            val paths = uris.map { uri ->
                resolver.query(uri, arrayOf(MediaColumns.DATA), null, null, null)!!.use {
                    check(it.moveToFirst())
                    it.getString(0).also { path -> check(File(path).parent == "/storage/emulated/0/${folder.dropLast(1)}") }
                }
            }
            sync()
            val request = runBlocking {
                val items = db.mediaIndexDao().findByPaths(paths).associateBy { it.path }
                val operations = MediaChangeCoordinator(db)
                val changes = paths.mapIndexed { i, path ->
                    val photo = items.getValue(path).toMediaItemSkeleton()
                    check(photo.id == ContentUris.parseId(uris[i]))
                    val target = checkNotNull(favorites.selection(photo))
                    check(favorites.set(target, true, 1234))
                    val action = if (i == 1) MediaChangeAction.TRASH else MediaChangeAction.DELETE
                    checkNotNull(operations.prepare(target.identity, action))
                }
                checkNotNull(operations.attach(listOf(changes.last())))
            }
            check(resolver.update(uris[1], ContentValues().apply { put(MediaColumns.IS_TRASHED, 1) }, null, null) == 1)
            check(resolver.delete(uris[2], null, null) == 1)
            check(runBlocking { dao.unresolved("").size } == 3)
            fixture.writeText((uris.map(Uri::toString) + request).joinToString("\n"))
            return
        }

        val lines = fixture.readLines()
        check(lines.size == 4)
        created.addAll(lines.take(3).map(Uri::parse))
        val ids = created.map(ContentUris::parseId)
        val pending = runBlocking { dao.unresolved("") }
        check(pending.size == 3 && pending.none(MediaChangeCoordinator::currentProcess))
        check(pending.map { it.source.mediaStoreId }.toSet() == ids.toSet())
        try {
            sync()
            check(runBlocking { dao.unresolved("").size } == 3) // Indexing must not trigger recovery.
            check(runBlocking { checkNotNull(favorites.page()).items.single().id } == ids.first())
            check(current(ids[0])?.state == "active")
            check(current(ids[1])?.state == "trash")
            check(current(ids[2])?.state == "pending")
            val request = lines.last()
            check(runBlocking { dao.unresolved("").single().requestId } == request)
            runBlocking {
                FavoriteMediaChanges.finishRequest(context, request, true)
                check(dao.unresolved("").isEmpty())
                FavoriteMediaChanges.finishRequest(context, request, false)
            }
            check(current(ids[2]) == null)
            check(current(ids[0])?.state == "active" && current(ids[1])?.state == "trash")
        } finally {
            cleanUp()
            fixture.delete()
        }
    }
}
