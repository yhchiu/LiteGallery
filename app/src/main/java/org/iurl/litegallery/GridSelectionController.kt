package org.iurl.litegallery

import android.text.format.Formatter
import android.view.Menu
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import org.iurl.litegallery.databinding.ActivityFolderViewBinding

/** Owns only the current screen. Never serialize positions or replay them on a new result. */
internal class GridSelectionController(
    private val owner: AppCompatActivity,
    private val binding: ActivityFolderViewBinding,
    private val grid: MediaGridPresenter,
    private val open: (MediaItemSkeleton, Int) -> Unit,
    private val snapshot: () -> SelectionScope?
) : View.OnLongClickListener, View.OnClickListener, RecyclerView.OnChildAttachStateChangeListener,
    DefaultLifecycleObserver {

    private val list get() = binding.recyclerView
    private var selection: MediaSelection? = null
    private var filterVisibility = View.GONE
    private var refreshEnabled = false
    private var work: Job? = null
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
        selection?.let { render(view, index, it) }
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
        if (selection == null) start(index) else toggle(view, index)
        return true
    }

    private fun start(index: Int?) {
        val scope = if (grid.canSelect && list.isShown && !list.hasPendingAdapterUpdates()) snapshot() else null
        if (scope == null || scope.items.isEmpty() || scope.access == LocalMediaAccess.NONE ||
            scope.access != LocalMediaAccess.scope(owner) || index != null && index !in scope.items.indices) {
            Toast.makeText(owner, R.string.media_selection_loading, Toast.LENGTH_SHORT).show()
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
        toolbar.visibility = View.VISIBLE
        updateSummary(state)
        repaint()
    }

    private fun current(): MediaSelection? {
        val state = selection ?: return null
        val latest = snapshot()
        if (latest != null && state.scope.matches(latest) && latest.access == LocalMediaAccess.scope(owner)) {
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
        toolbar.menu.findItem(R.id.action_share_selection).isEnabled = state.count > 0
        toolbar.menu.findItem(R.id.action_select_all).isEnabled = !state.isAllSelected
        toolbar.menu.findItem(R.id.action_clear_selection).isEnabled = state.count > 0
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
        binding.swipeRefresh.isEnabled = refreshEnabled
        repaint()
        grid.selecting(false)
        if (stale && !owner.isFinishing) {
            Toast.makeText(owner, R.string.media_selection_stale, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStop(owner: LifecycleOwner) = finish()
}
