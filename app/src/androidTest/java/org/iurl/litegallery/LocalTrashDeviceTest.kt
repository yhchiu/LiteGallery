package org.iurl.litegallery

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.system.Os
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.viewpager2.widget.ViewPager2
import androidx.test.platform.app.InstrumentationRegistry
import org.iurl.litegallery.TrashBinDatabase.TrashRecord
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Opt-in, disposable emulator only. Never select media from the gallery. */
class LocalTrashDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val db by lazy { TrashBinDatabase.getInstance(context) }

    private fun sandbox(external: Boolean = false, existing: Boolean = false): File {
        assumeTrue(Build.VERSION.SDK_INT == 34 && Build.PRODUCT.startsWith("sdk_") &&
            args.getString("privateTrash") == "true")
        val token = args.getString("runId")?.let(UUID::fromString) ?: UUID.randomUUID()
        val parent = if (external) checkNotNull(context.externalCacheDir) else context.cacheDir
        val dir = File(parent, "lg-local-$token")
        if (existing) check(dir.isDirectory) else {
            check(db.getAllRecords().isEmpty() && db.pendingMoves().isEmpty())
            check(dir.mkdir())
        }
        return dir
    }

    private fun File.item() = MediaItem(0, name, absolutePath, lastModified(), length(), "image/jpeg")

    private fun file(row: TrashRecord) = File(checkNotNull(Uri.parse(row.trashedUri).path))

    private fun waitFor(label: String, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for $label" }
            SystemClock.sleep(50)
        }
    }

    @Test fun viewerToTrashAndBack() {
        val dir = sandbox()
        val source = File(dir, "viewer.jpg")
        val bitmap = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it)) }
        bitmap.recycle()
        val before = source.readBytes()
        val row = MediaItemSkeleton(0, source.path, source.name, source.lastModified(), source.length(), false)
        FolderMediaRepository.handOffToViewer(dir.path, listOf(row))
        val intent = Intent(context, MediaViewerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, dir.path)
            .putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, source.path)
            .putExtra(MediaViewerActivity.EXTRA_CURRENT_POSITION, 0)
        ActivityScenario.launch<MediaViewerActivity>(intent).use { screen ->
            waitFor("private photo") {
                var ready = false
                screen.onActivity { activity ->
                    val pager = activity.findViewById<ViewPager2>(R.id.viewPager)
                    val adapter = pager?.adapter as? MediaViewerAdapter ?: return@onActivity
                    ready = pager.isShown && adapter.itemCount == 1 && adapter.getItem(0).path == source.path
                }
                ready
            }
            onView(withId(R.id.viewPager)).perform(click())
            waitFor("visible delete action") {
                var ready = false
                screen.onActivity { activity ->
                    val button = activity.findViewById<View>(R.id.deleteButton)
                    ready = button.isShown && button.width > 0 && button.height > 0
                }
                ready
            }
            onView(withId(R.id.deleteButton)).perform(click())
            onView(withId(R.id.moveToTrashCheckBox)).inRoot(isDialog()).check(matches(isChecked()))
            onView(withId(android.R.id.button1)).inRoot(isDialog())
                .check(matches(withText(R.string.move_to_trash))).perform(click())
            waitFor("move") { !source.exists() && db.getAllRecords().singleOrNull()?.originalName == source.name }
        }
        val rowInTrash = db.getAllRecords().single()
        val hidden = file(rowInTrash)
        check(hidden.readBytes().contentEquals(before))
        val aside = File(dir, "unavailable.jpg")
        check(hidden.renameTo(aside))
        ActivityScenario.launch(TrashBinActivity::class.java).use { screen ->
            waitFor("inaccessible entry notice") {
                var ready = false
                screen.onActivity {
                    ready = it.findViewById<TextView>(R.id.trashScopeNoteTextView).text
                        .contains(context.getString(R.string.trash_unverified))
                }
                ready
            }
            check(db.getAllRecords().single() == rowInTrash)
        }
        check(aside.renameTo(hidden))
        ActivityScenario.launch(TrashBinActivity::class.java).use { screen ->
            waitFor("restore only the generated sample") {
                var clicked = false
                screen.onActivity {
                    val grid = it.findViewById<RecyclerView>(R.id.recyclerView)
                    val rows = (grid.adapter as TrashAdapter).currentList
                    if (rows.size != 1 || grid.hasPendingAdapterUpdates()) return@onActivity
                    check(rows.single().path == hidden.path)
                    val first = grid.findViewHolderForAdapterPosition(0)?.itemView ?: return@onActivity
                    clicked = first.findViewById<View>(R.id.restoreButton).performClick()
                }
                clicked
            }
            waitFor("restore") { source.exists() && db.getAllRecords().isEmpty() }
            check(source.readBytes().contentEquals(before) && !hidden.exists())
        }
    }

    @Test fun conflictsAndExpiry() = roundTrip(false)

    @Test fun emulatedStorage() = roundTrip(true)

    private fun roundTrip(external: Boolean) {
        val dir = sandbox(external)
        val source = File(dir, "照片 1.jpg").apply { writeText("original") }
        val previous = File(dir, ".trashed-" + source.name).apply { writeText("keep") }
        val key = checkNotNull(LocalTrash.stamp(source))
        check(LocalTrash.move(db, source.item()) == LocalTrash.Result.MOVED)
        val row = db.getAllRecords().single()
        val hidden = file(row)
        check(!source.exists() && hidden.readText() == "original" && previous.readText() == "keep")
        check(row.fileStamp == key && row.originalPathHint == source.path && row.originalName == source.name)

        // An interloper occupies the requested name, then the proposed overwrite target changes.
        source.writeText("new")
        check(!LocalTrash.restore(row, source))
        val expected = checkNotNull(LocalTrash.stamp(source))
        source.writeText("newer")
        check(!LocalTrash.restore(row, source, expected))
        val alternate = File(dir, "copy.jpg")
        check(LocalTrash.restore(row, alternate))
        check(source.readText() == "newer" && alternate.readText() == "original" && !hidden.exists())
        db.removeByTrashedUris(listOf(row.trashedUri))

        check(LocalTrash.move(db, alternate.item()) == LocalTrash.Result.MOVED)
        val next = db.getAllRecords().single()
        check(LocalTrash.restore(next, alternate))
        check(alternate.readText() == "original")
        db.removeByTrashedUris(listOf(next.trashedUri))

        check(LocalTrash.move(db, alternate.item()) == LocalTrash.Result.MOVED)
        val expiring = db.getAllRecords().single()
        val target = file(expiring)
        val stored = File(dir, "aside.jpg")
        check(target.renameTo(stored))
        target.writeText("unrelated item")
        val now = System.currentTimeMillis() + 366L * 86_400_000L
        check(TrashBinStore.cleanupExpiredTrash(context, now).removedUris.isEmpty())
        check(LocalTrash.forDisplay(expiring) == null && !LocalTrash.restore(expiring, alternate))
        check(target.readText() == "unrelated item" && db.getAllRecords().single() == expiring)
        check(target.delete() && stored.renameTo(target))
        check(TrashBinStore.cleanupExpiredTrash(context, now).removedUris == listOf(expiring.trashedUri))
        check(!target.exists() && db.getAllRecords().isEmpty() && previous.readText() == "keep")
    }

    @Test fun legacyActionsRequireTheSameDisplayedFile() {
        val dir = sandbox()
        val hidden = File(dir, ".trashed-old.jpg").apply { writeText("old") }
        val target = File(dir, "old.jpg")
        val legacy = TrashRecord(Uri.fromFile(hidden).toString(), null, target.name, null, 1L)
        db.insert(legacy)
        val displayed = checkNotNull(LocalTrash.forDisplay(legacy))
        check(displayed.fileStamp == null && displayed.observedStamp != null)
        val other = File(dir, "other.jpg")
        check(hidden.renameTo(other))
        hidden.writeText("replacement")
        check(!LocalTrash.restore(displayed, target))
        check(!LocalTrash.delete(displayed.trashedUri, checkNotNull(displayed.observedStamp)))
        check(TrashBinStore.cleanupExpiredTrash(context).removedUris.isEmpty())
        check(hidden.readText() == "replacement" && db.getAllRecords().single() == legacy)
        check(hidden.delete() && other.renameTo(hidden))
        check(LocalTrash.restore(displayed, target) && target.readText() == "old")
        db.removeByTrashedUris(listOf(legacy.trashedUri))
    }

    @Test fun rejectStaleOrUnsupportedFilesAndFailedInsert() {
        val dir = sandbox()
        val file = File(dir, "item.jpg").apply { writeText("original") }
        val stale = file.item()
        file.writeText("changed")
        check(LocalTrash.move(db, stale) == LocalTrash.Result.FAILED)
        val link = File(dir, "link.jpg")
        Os.symlink(file.absolutePath, link.absolutePath)
        check(LocalTrash.move(db, link.item()) == LocalTrash.Result.FAILED)
        val other = File(dir, "file.bin").apply { writeText("other") }
        check(LocalTrash.move(db, other.item()) == LocalTrash.Result.FAILED)

        val raw = db.writableDatabase
        raw.execSQL("CREATE TRIGGER fail_insert BEFORE INSERT ON trash_records " +
            "WHEN NEW.pending=1 BEGIN SELECT RAISE(ABORT, 'fail test prepare'); END")
        try {
            check(runCatching { LocalTrash.move(db, file.item()) }.isFailure)
            check(db.pendingMoves().isEmpty() && db.getAllRecords().isEmpty())
            check(file.readText() == "changed" && dir.listFiles()!!.size == 3)
        } finally {
            raw.execSQL("DROP TRIGGER fail_insert")
        }
    }

    /** Invoke seed and recover in separate processes, using the same unique runId. */
    @Test fun interruptedMoves() {
        val step = args.getString("step")
        assumeTrue(step in listOf("seed", "recover") && args.containsKey("runId"))
        val dir = sandbox(existing = step == "recover")
        val untouched = File(dir, "untouched.jpg")
        val original = File(dir, "moved.jpg")
        if (step == "seed") {
            untouched.writeText("never moved")
            db.insert(TrashRecord(Uri.fromFile(File(dir, ".trashed-not-created.jpg")).toString(),
                Uri.fromFile(untouched).toString(), untouched.name, untouched.absolutePath, 2L,
                checkNotNull(LocalTrash.stamp(untouched)), pending = true))
            original.writeText("saved")
            val raw = db.writableDatabase
            raw.execSQL("CREATE TRIGGER fail_publish BEFORE UPDATE ON trash_records " +
                "WHEN NEW.pending=0 BEGIN SELECT RAISE(ABORT, 'fail test finish'); END")
            try {
                check(LocalTrash.move(db, original.item()) == LocalTrash.Result.PENDING)
                check(!original.exists())
                original.writeText("replacement")
                check(db.pendingMoves().size == 2 && db.getAllRecords().isEmpty())
                check(TrashBinStore.cleanupExpiredTrash(context, Long.MAX_VALUE).removedUris.isEmpty())
                check(TrashBinStore.getTrashedRecords(context).isEmpty())
                check(db.pendingMoves().single().originalName == original.name)
            } finally {
                raw.execSQL("DROP TRIGGER fail_publish")
            }
            // Add a second unlaunched record for actual cold process recovery.
            db.insert(TrashRecord(Uri.fromFile(File(dir, ".trashed-not-created.jpg")).toString(),
                Uri.fromFile(untouched).toString(), untouched.name, untouched.absolutePath, 2L,
                checkNotNull(LocalTrash.stamp(untouched)), pending = true))
            return
        }
        check(db.pendingMoves().size == 2 && db.getAllRecords().isEmpty())
        val moved = TrashBinStore.getTrashedRecords(context).single()
        check(moved.originalPathHint == original.path && db.pendingMoves().isEmpty())
        check(TrashBinStore.getTrashedRecords(context).single() == moved)
        check(untouched.readText() == "never moved" && original.readText() == "replacement")
        check(!LocalTrash.restore(moved, original))
        val alternate = File(dir, "recovered.jpg")
        check(LocalTrash.restore(moved, alternate))
        check(original.readText() == "replacement" && alternate.readText() == "saved")
        db.removeByTrashedUris(listOf(moved.trashedUri))
    }
}
