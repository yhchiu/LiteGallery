package org.iurl.litegallery

import android.os.Bundle
import android.view.MotionEvent
import android.widget.Toast
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Created only for an opted-in local folder. All view state is owned by this screen. */
internal class FolderPositionController(
    private val activity: FolderViewActivity,
    private val list: RecyclerView,
    private val visit: FolderPositionStore.Visit,
    savedState: Bundle?,
    private val browsing: () -> Boolean,
    private val layout: () -> FolderGridLayout
) : RecyclerView.OnScrollListener() {
    private var page: LoadEvent.Progress? = null
    private var display: FolderDisplayResult? = null
    private var restoreJob: Job? = null
    private var recreated = savedState?.getBundle(STATE)
    private var canRestore = savedState == null || recreated != null
    private var dragging = false
    private var dirty = false

    private val touch = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelRestore()
            return false
        }
    }

    init {
        list.addOnScrollListener(this)
        list.addOnItemTouchListener(touch)
    }

    fun cancelRestore() {
        canRestore = false
        recreated = null
        visit.cancelRestore()
        restoreJob?.cancel()
        restoreJob = null
    }

    fun changingDisplay(invalidateSource: Boolean = false) {
        cancelRestore()
        dragging = false
        display = null
        if (invalidateSource) page = null
    }

    fun loaded(event: LoadEvent.Progress) {
        // A cached final delta can itself be a sublist of a large grid.
        page = if (event.stamp == null) null else event.copy(deltaItems = emptyList())
    }

    fun committed(result: FolderDisplayResult) {
        if (page == null) return
        display = result
        if (!canRestore) return
        list.doOnPreDraw {
            if (!canRestore || display !== result || !ready()) return@doOnPreDraw
            canRestore = false
            val grid = grid() ?: return@doOnPreDraw
            val state = recreated
            recreated = null
            if (state != null) {
                restoreInstance(state, grid)?.let(::scroll)
                return@doOnPreDraw
            }
            restoreJob = activity.lifecycleScope.launch {
                try {
                    FolderPositionActions.awaitWrites()
                    val target = visit.restore(grid) ?: return@launch
                    if (BuildConfig.DEBUG) beforeApplyForTest?.invoke()
                    if (display === result && ready() && layout() == grid.layout &&
                        MediaIndexDatabase.getInstance(activity).publishedRevision.get() == grid.stamp.revision) {
                        scroll(target)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Toast.makeText(activity, R.string.folder_position_read_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun ready() = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        !activity.isFinishing && browsing() && list.isShown && !list.hasPendingAdapterUpdates() &&
        !dragging && list.scrollState == RecyclerView.SCROLL_STATE_IDLE

    private fun grid(): FolderPositionGrid? {
        val proof = page ?: return null
        val rows = display ?: return null
        return FolderPositionGrid.from(proof, rows, layout(), filtered = !browsing())
    }

    private fun scroll(target: FolderScrollTarget) {
        (list.layoutManager as? LinearLayoutManager)
            ?.scrollToPositionWithOffset(target.adapterPosition, target.offsetPx)
    }

    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
        when (newState) {
            RecyclerView.SCROLL_STATE_DRAGGING -> startDrag()
            RecyclerView.SCROLL_STATE_IDLE -> stopDrag()
        }
    }

    fun startDrag() {
        cancelRestore()
        dragging = browsing() && display != null
    }

    fun stopDrag() {
        if (!dragging) return
        dragging = false
        // The fast scroller can jump using a pending layout without changing RecyclerView state.
        if (list.isLayoutRequested) {
            val rows = display
            list.doOnPreDraw { if (rows === display) remember() }
        } else remember()
    }

    private fun remember() {
        if (!ready()) return
        val grid = grid() ?: return
        val target = visible(grid) ?: return
        if (visit.remember(grid, target.adapterPosition, target.adapterPosition) { target.offsetPx }) dirty = true
    }

    private fun visible(grid: FolderPositionGrid): FolderScrollTarget? {
        val manager = list.layoutManager as? LinearLayoutManager ?: return null
        var first = manager.findFirstVisibleItemPosition()
        if (first < 0) return null
        if (FolderAnchorResolver.mediaAt(grid.display, first) == null) first++
        if (first > manager.findLastVisibleItemPosition()) return null
        val view = manager.findViewByPosition(first) ?: return null
        val margin = (view.layoutParams as RecyclerView.LayoutParams).topMargin
        return FolderScrollTarget(first, manager.getDecoratedTop(view) - margin - list.paddingTop)
    }

    // Framework layout state may be consumed by a flat preview before grouped rows arrive.
    // Keep only a hint for the very same source and display. Never read an older disk position.
    fun saveInstance(out: Bundle) {
        if (list.hasPendingAdapterUpdates()) return
        val grid = grid() ?: return
        val target = visible(grid) ?: return
        val item = FolderAnchorResolver.mediaAt(grid.display, target.adapterPosition) ?: return
        out.putBundle(STATE, Bundle().apply {
            putInt("position", target.adapterPosition)
            putInt("offset", target.offsetPx)
            putLong("id", item.id)
            putBoolean("video", item.isVideo)
            putString("version", grid.stamp.version)
            putLong("generation", grid.stamp.generation)
            putString("sort", grid.layout.sortOrder)
            putString("group", grid.layout.groupBy.preferenceValue)
            putString("mode", grid.layout.viewMode.name)
            putInt("width", grid.layout.widthPx)
            putInt("span", grid.layout.spanCount)
            putInt("density", grid.layout.densityDpi)
        })
    }

    private fun restoreInstance(state: Bundle, grid: FolderPositionGrid): FolderScrollTarget? {
        val position = state.getInt("position", -1)
        val item = FolderAnchorResolver.mediaAt(grid.display, position) ?: return null
        val layout = grid.layout
        if (state.getString("version") != grid.stamp.version || state.getLong("generation") != grid.stamp.generation ||
            state.getString("sort") != layout.sortOrder || state.getString("group") != layout.groupBy.preferenceValue ||
            state.getLong("id") != item.id || state.getBoolean("video") != item.isVideo) return null
        val offset = state.getInt("offset")
        val sameLayout = state.getString("mode") == layout.viewMode.name && state.getInt("span") == layout.spanCount &&
            state.getInt("width") == layout.widthPx && state.getInt("density") == layout.densityDpi
        return FolderScrollTarget(position, if (sameLayout && layout.accepts(offset)) offset else 0)
    }

    fun pause() {
        cancelRestore()
        dragging = false
        if (dirty) {
            dirty = false
            FolderPositionActions.save(activity, visit)
        }
    }

    fun release() {
        changingDisplay(invalidateSource = true)
        list.removeOnScrollListener(this)
        list.removeOnItemTouchListener(touch)
    }

    companion object {
        private const val STATE = "folderPosition"
        internal var beforeApplyForTest: (suspend () -> Unit)? = null
    }
}
