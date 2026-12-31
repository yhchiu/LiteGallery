package org.iurl.litegallery

import android.os.Build
import android.text.format.Formatter
import android.view.Menu
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.iurl.litegallery.databinding.ActivityFolderViewBinding

/** Owns only the current screen. Never serialize positions or replay them on a new result. */
internal class GridSelectionController(
    private val owner: AppCompatActivity,
    private val binding: ActivityFolderViewBinding,
    private val grid: MediaGridPresenter,
    private val open: (MediaItemSkeleton, Int) -> Unit,
    private val snapshot: () -> SelectionScope?,
    private val collectionChanged: (() -> Unit)?,
    afterTrash: (changed: Boolean) -> Unit,
    private val albumId: Long?
) : View.OnLongClickListener, View.OnClickListener, RecyclerView.OnChildAttachStateChangeListener,
    DefaultLifecycleObserver {

    private val list get() = binding.recyclerView
    private var selection: MediaSelection? = null
    private var filterVisibility = View.GONE
    private var refreshEnabled = false
    private var work: Job? = null
    private var confirmation: AlertDialog? = null
    private val trash = if (Build.VERSION.SDK_INT >= 30) GridTrashController(owner) {
        work = null
        finish()
        afterTrash(it)
    } else null
    val trashBusy get() = trash?.busy == true

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = finish()
    }

    private val toolbar by lazy {
        (binding.selectionToolbarStub.inflate() as MaterialToolbar).apply {
            setNavigationOnClickListener { finish() }
            setOnMenuItemClickListener { item ->
                if (work?.isActive == true) return@setOnMenuItemClickListener true
                val state = current() ?: return@setOnMenuItemClickListener true
                when (item.itemId) {
                    R.id.action_add_favorites, R.id.action_remove_favorites -> {
                        confirmChange(state, item.itemId == R.id.action_add_favorites)
                        return@setOnMenuItemClickListener true
                    }
                    R.id.action_add_album, R.id.action_remove_album -> {
                        pickAlbum(state, item.itemId == R.id.action_add_album)
                        return@setOnMenuItemClickListener true
                    }
                    R.id.action_trash_selection -> {
                        inspectTrash(state)
                        return@setOnMenuItemClickListener true
                    }
                    R.id.action_share_selection -> {
                        share(state)
                        return@setOnMenuItemClickListener true
                    }
                    R.id.action_select_all -> state.selectAll(true)
                    R.id.action_clear_selection -> state.selectAll(false)
                    else -> return@setOnMenuItemClickListener false
                }
                updateSummary(state)
                repaint()
                true
            }
        }
    }

    init {
        owner.onBackPressedDispatcher.addCallback(owner, back)
        owner.lifecycle.addObserver(this)
    }

    fun addEntry(menu: Menu) {
        menu.add(Menu.NONE, R.id.action_media_select, Menu.NONE, R.string.media_select)
            .setOnMenuItemClickListener {
                if (selection == null) start(null)
                true
            }
    }

    fun bind(view: View, row: MediaItemSkeleton, index: Int) {
        view.tag = row
        view.setOnClickListener(this)
        view.setOnLongClickListener(this)
        // Prefetched holders may stay in the cache until after selection ends, without
        // a detach callback or another bind. Set their check only when attached.
        selection?.let { if (view.isAttachedToWindow) render(view, index, it) }
    }

    private fun indexOf(view: View): Int {
        val position = list.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION || view.tag != grid.itemAt(position)) return -1
        return grid.mediaIndexAt(position)
    }

    override fun onClick(view: View) {
        val index = indexOf(view)
        if (index < 0) return
        if (selection == null) open(view.tag as MediaItemSkeleton, index)
        else toggle(view, index)
    }

    override fun onLongClick(view: View): Boolean {
        val index = indexOf(view)
        if (index < 0) return true
        if (selection == null) start(index, view.tag) else toggle(view, index)
        return true
    }

    private fun sameSource(scope: SelectionScope): Boolean =
        scope.access != LocalMediaAccess.NONE && scope.access == LocalMediaAccess.scope(owner) &&
            scope.publishedRevision == MediaIndexDatabase.getInstance(owner).publishedRevision.get()

    private fun start(index: Int?, bound: Any? = null) {
        val scope = if (!trashBusy && grid.canSelect && list.isShown && !list.hasPendingAdapterUpdates()) snapshot() else null
        if (scope == null || scope.items.isEmpty()) {
            Toast.makeText(owner, R.string.media_selection_loading, Toast.LENGTH_SHORT).show()
            return
        }
        if (!sameSource(scope) || index != null && scope.items.getOrNull(index) != bound) {
            Toast.makeText(owner, R.string.media_selection_stale, Toast.LENGTH_SHORT).show()
            return
        }
        val state = MediaSelection(scope)
        if (index != null) state.toggle(index)
        list.stopScroll()
        selection = state
        back.isEnabled = true
        grid.selecting(true)
        list.addOnChildAttachStateChangeListener(this)
        filterVisibility = binding.searchFilterRow.visibility
        refreshEnabled = binding.swipeRefresh.isEnabled
        binding.toolbar.clearFocus()
        binding.toolbar.visibility = View.GONE
        binding.searchFilterRow.visibility = View.GONE
        binding.groupStatusChip.isEnabled = false
        binding.sortStatusChip.isEnabled = false
        binding.swipeRefresh.isEnabled = false
        toolbar.navigationContentDescription = owner.getString(R.string.close)
        toolbar.visibility = View.VISIBLE
        updateSummary(state)
        repaint()
    }

    private fun current(): MediaSelection? {
        val state = selection ?: return null
        val latest = snapshot()
        if (latest != null && state.scope.matches(latest) && sameSource(latest)) {
            return state
        }
        finish(stale = true)
        return null
    }

    private fun toggle(view: View, index: Int) {
        if (work?.isActive == true) return
        val state = current() ?: return
        if (state.scope.items.getOrNull(index) != view.tag) return finish(stale = true)
        state.toggle(index)
        updateSummary(state)
        render(view, index, state)
    }

    private fun updateSummary(state: MediaSelection) {
        val size = Formatter.formatShortFileSize(owner, state.knownBytes)
        val unknown = state.unknownSizeCount
        toolbar.title = owner.getString(R.string.media_selection_fraction, state.count, state.scope.items.size)
        toolbar.contentDescription = owner.getString(R.string.media_selection_count, state.count, state.scope.items.size)
        toolbar.subtitle = when {
            unknown > 0 -> owner.getString(R.string.media_selection_minimum, size) + " · " +
                owner.getString(R.string.media_selection_unknown, unknown)
            state.oversizedTotal != null -> owner.getString(R.string.media_selection_minimum, size)
            else -> size
        }
        val canFavorite = Build.VERSION.SDK_INT >= 30 && !state.scope.access.mustRefresh &&
            MediaIndexDatabase.getInstance(owner).favoriteSource.value
        toolbar.menu.findItem(R.id.action_add_favorites).apply {
            isVisible = canFavorite && (collectionChanged == null || albumId != null)
            isEnabled = state.count > 0
        }
        toolbar.menu.findItem(R.id.action_remove_favorites).apply {
            isVisible = canFavorite
            isEnabled = state.count > 0
        }
        toolbar.menu.findItem(R.id.action_add_album).apply {
            isVisible = AlbumFeatures.MANUAL_EDITS && canFavorite
            isEnabled = state.count > 0
        }
        toolbar.menu.findItem(R.id.action_remove_album).apply {
            isVisible = AlbumFeatures.MANUAL_EDITS && canFavorite && albumId != null
            isEnabled = state.count > 0
        }
        toolbar.menu.findItem(R.id.action_trash_selection).apply {
            isVisible = canFavorite && trash != null
            isEnabled = state.count > 0
        }
        toolbar.menu.findItem(R.id.action_share_selection).isEnabled = state.count > 0
        toolbar.menu.findItem(R.id.action_select_all).isEnabled = !state.isAllSelected
        toolbar.menu.findItem(R.id.action_clear_selection).isEnabled = state.count > 0
    }

    private fun inspectTrash(state: MediaSelection) {
        val controller = trash ?: return
        if (state.count == 0 || confirmation != null || controller.busy) return
        val total = state.count
        val rounds = (total - 1) / MediaTrashExecutor.LIMIT + 1
        toolbar.menu.setGroupEnabled(0, false)
        toolbar.navigationContentDescription = owner.getString(R.string.cancel)
        toolbar.subtitle = owner.getString(R.string.batch_favorites_progress, 0, total)
        work = owner.lifecycleScope.launch {
            try {
                val source = controller.inspect(state) { checked ->
                    withContext(Dispatchers.Main.immediate) {
                        if (selection === state) {
                            toolbar.subtitle = owner.getString(R.string.batch_favorites_progress, checked, total)
                        }
                    }
                }
                if (selection !== state || current() !== state ||
                    !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                confirmation = MaterialAlertDialogBuilder(owner)
                    .setTitle(R.string.move_to_trash)
                    .setMessage(owner.getString(R.string.batch_trash_confirm, total, rounds))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.move_to_trash) { _, _ ->
                        if (selection === state && current() === state && !controller.busy) {
                            toolbar.menu.setGroupEnabled(0, false)
                            toolbar.navigationContentDescription = owner.getString(R.string.cancel)
                            work = owner.lifecycleScope.launch {
                                controller.execute(state, source) { moved ->
                                    toolbar.subtitle = owner.getString(R.string.batch_trash_progress,
                                        moved / MediaTrashExecutor.LIMIT + 1, rounds)
                                }
                            }
                        }
                    }
                    .setOnDismissListener { confirmation = null }
                    .show()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(owner, R.string.batch_trash_unavailable, Toast.LENGTH_LONG).show()
            } finally {
                if (selection === state && !controller.busy) {
                    toolbar.navigationContentDescription = owner.getString(R.string.close)
                    updateSummary(state)
                }
            }
        }
    }

    fun removeMember(child: View) {
        if (albumId == null || selection != null) return
        val index = indexOf(child)
        if (index < 0) return
        start(index, child.tag)
        selection?.let { pickAlbum(it, false) }
    }

    private fun pickAlbum(state: MediaSelection, add: Boolean) {
        if (!AlbumFeatures.MANUAL_EDITS || state.count == 0 || confirmation != null) return
        val dialogs = AlbumDialogs(owner)
        val chosen = { album: VirtualAlbum ->
            if (selection === state && current() === state) confirmChange(state, add, album)
        }
        if (add) dialogs.choose(selected = chosen) else albumId?.let { dialogs.get(it, action = chosen) }
    }

    private fun confirmChange(state: MediaSelection, add: Boolean, album: VirtualAlbum? = null) {
        if (state.count == 0 || confirmation != null) return
        val action = when {
            album != null -> if (add) R.string.manual_album_add else R.string.manual_album_remove
            add -> R.string.favorite_add
            else -> R.string.favorite_remove
        }
        confirmation = MaterialAlertDialogBuilder(owner)
            .setTitle(if (album == null) owner.getString(action) else album.name)
            .setMessage(owner.getString(R.string.batch_favorites_confirm, state.count, BatchActionRunner.LIMIT))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(action) { _, _ ->
                if (selection === state && current() === state) changeCollection(state, add, album)
            }
            .setOnDismissListener { confirmation = null }
            .show()
    }

    private fun changeCollection(state: MediaSelection, add: Boolean, album: VirtualAlbum?) {
        val total = state.count
        val runner = BatchActionRunner.create(owner)
        toolbar.menu.setGroupEnabled(0, false)
        toolbar.navigationContentDescription = owner.getString(R.string.cancel)
        toolbar.subtitle = owner.getString(R.string.batch_favorites_progress, 0, total)
        work = owner.lifecycleScope.launch {
            try {
                runner.change(state, add, album) { progress ->
                    withContext(Dispatchers.Main.immediate) {
                        if (selection === state) {
                            toolbar.subtitle = owner.getString(R.string.batch_favorites_progress, progress.processed, total)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed batch rolls back. The summary counts only acknowledged commits.
            } finally {
                val result = runner.progress
                if (selection === state) {
                    work = null
                    finish()
                }
                if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !owner.isFinishing) {
                    val message = owner.getString(R.string.batch_favorites_result, result.changed,
                        result.unchanged, result.skipped, total - result.processed)
                    Toast.makeText(owner, message, Toast.LENGTH_LONG).show()
                    if (result.changed > 0 && (album == null) == (albumId == null)) collectionChanged?.invoke()
                }
            }
        }
    }

    private fun share(state: MediaSelection) {
        if (state.count == 0) return
        val limit = MediaShareRequestBuilder.MAX_ITEMS
        if (state.count > limit) {
            Toast.makeText(owner, owner.getString(R.string.media_share_limit, limit), Toast.LENGTH_LONG).show()
            return
        }
        toolbar.subtitle = owner.getString(R.string.media_share_preparing)
        toolbar.menu.setGroupEnabled(0, false)
        work = owner.lifecycleScope.launch {
            try {
                val chooser = MediaShareRequestBuilder.prepare(owner.applicationContext, state)
                if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || current() !== state) return@launch
                if (chooser == null) {
                    Toast.makeText(owner, R.string.media_share_too_large, Toast.LENGTH_LONG).show()
                } else {
                    owner.startActivity(chooser)
                    finish()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(owner, R.string.media_share_failed, Toast.LENGTH_LONG).show()
            } finally {
                if (selection === state) updateSummary(state)
            }
        }
    }

    private fun render(view: View, index: Int, state: MediaSelection) {
        val row = state.scope.items.getOrNull(index) ?: return
        if (row != view.tag) return
        val button = view.findViewById<FavoriteOptionsView>(R.id.favoriteOptions)
        button.tag = row
        button.visibility = View.VISIBLE
        button.isClickable = true
        val selected = state.contains(index)
        button.checked = selected
        view.isSelected = selected
    }

    private fun clear(view: View) {
        val button = view.findViewById<FavoriteOptionsView>(R.id.favoriteOptions) ?: return
        if (button.checked == null) return
        button.checked = null
        button.visibility = View.GONE
        view.isSelected = false
    }

    private fun repaint() {
        for (i in 0 until list.childCount) {
            val view = list.getChildAt(i)
            if (selection == null) clear(view) else onChildViewAttachedToWindow(view)
        }
    }

    override fun onChildViewAttachedToWindow(view: View) {
        if (view.tag is MediaItemSkeleton) selection?.let { render(view, indexOf(view), it) }
    }

    override fun onChildViewDetachedFromWindow(view: View) = clear(view)

    fun finish(stale: Boolean = false) {
        if (selection == null) return
        confirmation?.dismiss()
        work?.cancel()
        work = null
        selection = null
        back.isEnabled = false
        list.removeOnChildAttachStateChangeListener(this)
        toolbar.visibility = View.GONE
        binding.toolbar.visibility = View.VISIBLE
        binding.searchFilterRow.visibility = filterVisibility
        binding.groupStatusChip.isEnabled = true
        binding.sortStatusChip.isEnabled = true
        grid.restoreRefresh(refreshEnabled)
        repaint()
        grid.selecting(false)
        if (stale && !owner.isFinishing) {
            Toast.makeText(owner, R.string.media_selection_stale, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStop(owner: LifecycleOwner) = finish()
}
