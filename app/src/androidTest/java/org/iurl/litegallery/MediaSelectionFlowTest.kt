package org.iurl.litegallery

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.text.format.Formatter
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.FutureTask

/** Only on the disposable 100k JPEG fixture. Do not modify any media. */
class MediaSelectionFlowTest {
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

    private fun state(selected: Int, total: Int) {
        val toolbar = checkNotNull(bar())
        check(toolbar.isShown)
        check(toolbar.title == context.getString(R.string.media_selection_fraction, selected, total))
        check(toolbar.contentDescription == context.getString(R.string.media_selection_count, selected, total))
        check(toolbar.menu.findItem(R.id.action_select_all).isEnabled == (selected < total))
        check(toolbar.menu.findItem(R.id.action_share_selection).isEnabled == (selected > 0))
        check(toolbar.menu.findItem(R.id.action_clear_selection).isEnabled == (selected > 0))
    }

    private fun action(id: Int) = check(bar()!!.menu.performIdentifierAction(id, 0))

    private fun fixture(view: String, group: String, body: () -> Unit) {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") &&
            InstrumentationRegistry.getArguments().getString("selectionFlow") == "100000")
        check(LocalMediaAccess.scope(context).fullLibrary)
        runBlocking {
            MediaIndexRepository(context).synchronizeIndexIfNeeded()
            val album = MediaIndexDatabase.getInstance(context).mediaIndexDao().getFolders().single()
            check(album.path == folder && album.imageCount == 100_000 && album.itemCount == 100_000)
        }
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val previousView = prefs.getString("default_view_mode", null)
        val previousGroup = prefs.getString("default_group_by", null)
        try {
            prefs.edit().putString("default_view_mode", view).putString("default_group_by", group).commit()
            body()
        } finally {
            prefs.edit().putString("default_view_mode", previousView)
                .putString("default_group_by", previousGroup).commit()
        }
    }

    @Test fun groupedAllExceptAndBack() = fixture("grid", "date") {
        val intent = Intent(context, FolderViewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteGalleryBench")
        ActivityScenario.launch<FolderViewActivity>(intent).use { scenario ->
            await("grouped result") { ready() && grid()?.adapter is GroupedMediaAdapter }
            main {
                check(button(0) == null)
                check(row(1)!!.performLongClick())
                state(1, 100_000)
                val first = (grid()!!.adapter as GroupedMediaAdapter).getItem(1) as FolderDisplayItem.Media
                check(bar()!!.subtitle == Formatter.formatShortFileSize(context, first.skeleton.size))
                check(button(1)!!.checked == true && button(2)!!.checked == false)
                check(button(1)!!.createAccessibilityNodeInfo().isChecked)
                action(R.id.action_select_all)
                state(100_000, 100_000)
                action(R.id.action_share_selection)
                state(100_000, 100_000)
                check(button(2)!!.performClick())
                state(99_999, 100_000)
                check(button(2)!!.checked == false)
            }
            await("layout") { ready() }
            scenario.onActivity { it.dragGridThumbFromTop() }
            await("selected distant rows") {
                val list = grid() ?: return@await false
                val index = (list.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                ready() && index in 50_000..70_000 && button(index + 1)?.checked == true
            }
            main { grid()!!.scrollToPosition(0) }
            await("exception still unselected") { ready() && button(1)?.checked == true && button(2)?.checked == false }
            main {
                action(R.id.action_clear_selection)
                state(0, 100_000)
                check(row(2)!!.performClick())
                state(1, 100_000)
                check(button(2)!!.checked == true)
                (screen() as FolderViewActivity).onBackPressedDispatcher.onBackPressed()
                check(bar()?.isShown != true && button(2)!!.checked == null)
            }
            await("normal grid") { ready() && button(1)?.isShown == true }
            main { check(row(1)!!.performClick()) }
            await("viewer after exit") { screen() is MediaViewerActivity }
            main { screen()!!.finish() }
        }
    }

    private fun search(name: String) = GlobalSearchResultsActivity.createIntent(
        context, name, MediaTypeFilter.IMAGES, null, null, 100_000
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @Test fun filteredListMenuAndRecreation() = fixture("list", "none") {
        ActivityScenario.launch<GlobalSearchResultsActivity>(search("IMG_0001*")).use { scenario ->
            await("filtered list") { ready() && grid()?.adapter is MediaAdapter }
            main {
                val size = grid()!!.adapter!!.itemCount
                check(size in 2..999)
                val toolbar = screen()!!.findViewById<Toolbar>(R.id.toolbar)
                check(toolbar.menu.performIdentifierAction(R.id.action_media_select, 0))
                state(0, size)
                action(R.id.action_select_all)
                state(size, size)
                check(row(0)!!.performClick())
                state(size - 1, size)
            }
            scenario.recreate()
            await("selection discarded with old list") { ready() && bar()?.isShown != true }
            main { check(button(0)?.checked == null) }
        }
    }

    @Test fun preparesVerifiedShareWithoutLaunchingARecipient() = fixture("list", "none") {
        ActivityScenario.launch<GlobalSearchResultsActivity>(search("IMG_0001*")).use {
            await("filtered list") { ready() && grid()?.adapter is MediaAdapter }
            val selection = main {
                val items = (grid()!!.adapter as MediaAdapter).currentList
                val stats = FolderDisplayStats(items.size, items.sumOf { it.size }, 0)
                val scope = SelectionScope(items, stats, 0, LocalMediaAccess.scope(context),
                    MediaIndexDatabase.getInstance(context).publishedRevision.get())
                MediaSelection(scope).apply {
                    toggle(0)
                    toggle(1)
                    toggle(2)
                    toggle(1)
                }
            }
            val chooser = runBlocking { checkNotNull(MediaShareRequestBuilder.prepare(context, selection)) }
            val intent = checkNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            val clip = checkNotNull(intent.clipData)
            check(intent.action == Intent.ACTION_SEND_MULTIPLE && clip.itemCount == 2)
            check(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0)
            for ((n, position) in listOf(0, 2).withIndex()) {
                val uri = clip.getItemAt(n).uri
                check(android.content.ContentUris.parseId(uri) == selection.scope.items[position].id)
                context.contentResolver.openFileDescriptor(uri, "r")!!.use { fd -> check(fd.statSize > 0) }
            }
            val stale = selection.scope.items.first().copy(id = Long.MAX_VALUE)
            val rejected = MediaSelection(SelectionScope(listOf(stale), FolderDisplayStats(1, stale.size, 0),
                0, selection.scope.access, selection.scope.publishedRevision))
            rejected.toggle(0)
            check(runCatching { runBlocking { MediaShareRequestBuilder.prepare(context, rejected) } }.isFailure)
        }
    }

    @Test fun newIndexInvalidatesBothSelectionAndOldAlbum() = fixture("grid", "none") {
        val intent = Intent(context, FolderViewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
            .putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteGalleryBench")
        ActivityScenario.launch<FolderViewActivity>(intent).use {
            await("complete album") { ready() && grid()?.adapter is MediaAdapter }
            main {
                check(row(0)!!.performLongClick())
                state(1, 100_000)
                action(R.id.action_select_all)
                val list = grid()!!
                val adapter = list.adapter as MediaAdapter
                val cached = adapter.createViewHolder(list, adapter.getItemViewType(42))
                adapter.bindViewHolder(cached, 42)
                check(cached.itemView.findViewById<FavoriteOptionsView>(R.id.favoriteOptions).checked == null)
                check(!cached.itemView.isSelected)
                // Simulate publication without changing MediaStore, permissions or any files.
                MediaIndexDatabase.getInstance(context).publishedRevision.incrementAndGet()
                action(R.id.action_clear_selection)
                check(bar()?.isShown != true && button(0)?.checked == null)
            }
            await("normal album") { ready() }
            main {
                check(row(1)!!.performLongClick())
                check(bar()?.isShown != true)
            }
        }
    }

    @Test fun provisionalResultCannotBeSelected() = fixture("grid", "none") {
        val resume = CompletableDeferred<Unit>()
        MediaIndexRepository.afterFirstSearchPageForTest = { withTimeout(60_000) { resume.await() } }
        try {
            ActivityScenario.launch<GlobalSearchResultsActivity>(search("IMG")).use {
                await("first page") { row(0)?.isShown == true }
                main {
                    check(grid()!!.adapter!!.itemCount in 1 until 100_000)
                    check(row(0)!!.performLongClick())
                    check(bar()?.isShown != true)
                }
                resume.complete(Unit)
                await("final result") { ready() && grid()?.adapter?.itemCount == 100_000 }
                main {
                    check(row(0)!!.performLongClick())
                    state(1, 100_000)
                }
            }
        } finally {
            MediaIndexRepository.afterFirstSearchPageForTest = null
            resume.complete(Unit)
        }
    }
}
