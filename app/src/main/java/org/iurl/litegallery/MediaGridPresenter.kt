package org.iurl.litegallery

import android.os.Parcelable
import android.os.SystemClock
import android.view.View
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.OrientationHelper
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.RequestManager
import org.iurl.litegallery.databinding.ActivityFolderViewBinding
import kotlin.math.roundToInt

/** One displayed list. The screen still owns its load, sort/filter jobs and Viewer snapshot. */
internal class MediaGridPresenter(
    private val binding: ActivityFolderViewBinding,
    requests: RequestManager,
    private val mediaAdapter: MediaAdapter,
    private val groupedMediaAdapter: GroupedMediaAdapter,
    initiallyGrouped: Boolean,
    private val prefetch: (RecyclerView) -> Unit,
    private val onDragStarted: (() -> Unit)? = null,
    private val onDragStopped: (() -> Unit)? = null
) {
    private var favorites: GridFavorites? = null
    private var selection: GridSelectionController? = null
    private var committed = false
    val trashBusy get() = selection?.trashBusy == true
    internal val canSelect get() = committed && !deferFastScrollerUntilFinalLoad && dragRange == 0

    fun enableSelection(
        owner: androidx.appcompat.app.AppCompatActivity,
        open: (MediaItemSkeleton, Int) -> Unit,
        snapshot: () -> SelectionScope?,
        collectionChanged: (() -> Unit)? = null,
        afterTrash: (changed: Boolean) -> Unit,
        albumId: Long? = null
    ) {
        selection = GridSelectionController(owner, binding, this, open, snapshot, collectionChanged, afterTrash, albumId)
        mediaAdapter.selection = selection
        groupedMediaAdapter.selection = selection
    }

    fun addSelectionEntry(menu: android.view.Menu) {
        selection?.addEntry(menu)
    }

    fun selecting(value: Boolean) {
        favorites?.selecting(value)
    }

    fun restoreRefresh(enabled: Boolean) {
        // Back can close selection while another finger is still dragging the thumb.
        if (dragRange > 0) swipeRefreshEnabledBeforeFastScroll = enabled
        else binding.swipeRefresh.isEnabled = enabled
    }

    fun mediaIndexAt(position: Int): Int = when (binding.recyclerView.adapter) {
        mediaAdapter -> if (position in mediaAdapter.currentList.indices) position else -1
        groupedMediaAdapter ->
            (groupedMediaAdapter.currentList.getOrNull(position) as? FolderDisplayItem.Media)?.mediaIndex ?: -1
        else -> -1
    }

    fun enableFavorites(
        owner: androidx.appcompat.app.AppCompatActivity,
        collectionCurrent: (() -> Boolean)? = null,
        collectionChanged: (() -> Unit)? = null,
        manual: Boolean = false
    ) {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        favorites = GridFavorites(owner, binding.recyclerView, ::itemAt, collectionCurrent, collectionChanged,
            if (manual && AlbumFeatures.MANUAL_EDITS) { child -> selection?.removeMember(child) } else null)
        mediaAdapter.favorites = favorites
        groupedMediaAdapter.favorites = favorites
    }

    var deferFastScrollerUntilFinalLoad = false
        set(value) {
            field = value
            if (value) selection?.finish(stale = true)
            favorites?.loading(value)
        }
    var fastScrollStartedAt = 0L
    private var fastScrollSections: List<FastScrollSection> = emptyList()
    private lateinit var rows: MediaGridSpanLookup
    private lateinit var vertical: OrientationHelper
    private var mediaHeight = 0
    private var measuredHeaderHeight = 0
    // A restored list may start in the middle of a section, with no header attached.
    private val headerHeight get() = measuredHeaderHeight.takeIf { it > 0 } ?: mediaHeight
    private var dragRange = 0
    private var swipeRefreshEnabledBeforeFastScroll = true
    val itemCount get() = binding.recyclerView.adapter?.itemCount ?: 0

    init {
        binding.recyclerView.apply {
            setHasFixedSize(true)
            setItemViewCacheSize(20)
            addOnScrollListener(MediaThumbnails.preloader(requests, this, ::itemAt))
            adapter = if (initiallyGrouped) groupedMediaAdapter else mediaAdapter
        }
    }

    // Group headers have no thumbnail or media identity.
    fun itemAt(position: Int): MediaItemSkeleton? = when (binding.recyclerView.adapter) {
        mediaAdapter -> mediaAdapter.currentList.getOrNull(position)
        groupedMediaAdapter -> (groupedMediaAdapter.currentList.getOrNull(position) as? FolderDisplayItem.Media)?.skeleton
        else -> null
    }

    fun showFlat() {
        if (binding.recyclerView.adapter != mediaAdapter) {
            binding.recyclerView.adapter = mediaAdapter
            groupedMediaAdapter.releaseItems()
        }
    }

    fun submit(
        result: FolderDisplayResult,
        scrollToTop: Boolean,
        bypassDiff: Boolean,
        restore: Parcelable? = null,
        onCommitted: (() -> Unit)? = null
    ) {
        fun committed() {
            if (restore != null) binding.recyclerView.layoutManager?.onRestoreInstanceState(restore)
            else if (scrollToTop) binding.recyclerView.scrollToPosition(0)
            commitSections(result.fastScrollSections)
            onCommitted?.invoke()
        }
        if (result.isGrouped) {
            if (binding.recyclerView.adapter != groupedMediaAdapter) {
                binding.recyclerView.adapter = groupedMediaAdapter
                // Drop the flat preview and its optional path index.
                mediaAdapter.releaseItems()
            }
            groupedMediaAdapter.submitList(result.displayItems, bypassDiff, ::committed)
        } else {
            showFlat()
            mediaAdapter.submitList(result.sortedMediaItems, bypassDiff, ::committed)
        }
    }

    fun release() {
        // Framework callbacks may retain the stopped view hierarchy.
        binding.fastScrollerView.setDragListener(null)
        selection?.finish()
        selection = null
        mediaAdapter.selection = null
        groupedMediaAdapter.selection = null
        favorites?.release()
        mediaAdapter.favorites = null
        groupedMediaAdapter.favorites = null
        binding.recyclerView.adapter = null
        mediaAdapter.releaseItems()
        groupedMediaAdapter.releaseItems()
        resetSections()
    }

    fun setupFastScroller() {
        // ScrollingViewBehavior moves the full-height frame below the app bar.
        // Keep both the list and the track inside the remaining visible area.
        binding.folderAppBar.addOnOffsetChangedListener { bar, offset ->
            val clipped = (bar.totalScrollRange + offset).coerceAtLeast(0)
            val frame = binding.folderContentFrame
            if (frame.paddingBottom != clipped) {
                frame.updatePadding(bottom = clipped)
                // The app bar also dispatches offsets during layout, after the
                // frame's children have already been measured with the old padding.
                if (frame.isInLayout) frame.post { frame.requestLayout() }
            }
        }
        binding.recyclerView.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) syncFastScroller()
        }
        binding.recyclerView.isVerticalScrollBarEnabled = false
        binding.fastScrollerView.setSections(emptyList())
        binding.fastScrollerView.setEnabledForContent(false)
        binding.fastScrollerView.setDragListener(object : FolderFastScrollerView.DragListener {
            override fun onDragStarted(): Boolean {
                if (binding.swipeRefresh.isRefreshing) return false

                val list = binding.recyclerView
                if (list.hasPendingAdapterUpdates() || mediaHeight == 0 || itemCount == 0) return false
                val range = scrollableRange()
                if (range <= 0) return false
                list.stopScroll()
                favorites?.dragging(true)
                onDragStarted?.invoke()
                dragRange = range
                swipeRefreshEnabledBeforeFastScroll = binding.swipeRefresh.isEnabled
                binding.swipeRefresh.isEnabled = false
                return true
            }

            override fun onDragMoved(fraction: Float) {
                if (dragRange <= 0 || itemCount == 0) return
                val manager = binding.recyclerView.layoutManager as LinearLayoutManager
                // A jump is applied at the next layout. Always replace the pending
                // anchor, even when several moves arrive before the same frame.
                if (fraction >= 1f) {
                    // Let the layout manager close the end gap using the actual last row.
                    manager.scrollToPositionWithOffset(itemCount - 1, minOf(0, vertical.totalSpace - mediaHeight))
                } else {
                    val offset = (fraction.toDouble() * dragRange).roundToInt()
                    val target = rows.targetAt(offset, mediaHeight, headerHeight)
                    manager.scrollToPositionWithOffset(target.adapterPosition, target.offsetPx)
                }
            }

            override fun onDragStopped() {
                dragRange = 0
                binding.swipeRefresh.isEnabled = swipeRefreshEnabledBeforeFastScroll
                favorites?.dragging(false)
                onDragStopped?.invoke()
            }
        })

        binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                syncFastScroller(showForScroll = dy != 0)
                prefetch(recyclerView)
            }
        })
    }

    private fun scrollableRange(): Int =
        rows.rowTop(itemCount - 1, mediaHeight, headerHeight) + mediaHeight - vertical.totalSpace

    // RecyclerView estimates its range from the currently visible children.
    // A header or a partial row entering the viewport changes that estimate.
    // Measure one example of each row type, including decorations and margins.
    private fun measureRows(manager: LinearLayoutManager) {
        val list = binding.recyclerView
        val grouped = list.adapter === groupedMediaAdapter
        for (i in 0 until list.childCount) {
            if (mediaHeight > 0 && (!grouped || measuredHeaderHeight > 0)) break
            val view = list.getChildAt(i)
            if (grouped && groupedMediaAdapter.isHeaderPosition(manager.getPosition(view))) {
                measuredHeaderHeight = vertical.getDecoratedMeasurement(view)
            } else if (mediaHeight == 0) {
                mediaHeight = vertical.getDecoratedMeasurement(view)
            }
        }
    }

    fun syncFastScroller(showForScroll: Boolean = false) {
        val list = binding.recyclerView
        val manager = list.layoutManager as LinearLayoutManager
        val first = manager.findFirstVisibleItemPosition()
        val child = manager.findViewByPosition(first)
        if (list.visibility != View.VISIBLE || deferFastScrollerUntilFinalLoad ||
            first !in 0 until itemCount || child == null) {
            binding.fastScrollerView.setEnabledForContent(false)
            return
        }

        if (dragRange == 0) measureRows(manager)
        val extent = vertical.totalSpace
        val range = scrollableRange()
        val canScroll = mediaHeight > 0 && range > 0 && extent > 0
        val last = manager.findViewByPosition(itemCount - 1)
        val offset = if (last != null && vertical.getDecoratedEnd(last) <= vertical.endAfterPadding) {
            range
        } else {
            rows.rowTop(first, mediaHeight, headerHeight) + vertical.startAfterPadding - vertical.getDecoratedStart(child)
        }
        binding.fastScrollerView.setScrollMetrics(offset, range + extent, extent)
        binding.fastScrollerView.setEnabledForContent(canScroll)
        if (BuildConfig.DEBUG && canScroll && fastScrollStartedAt != 0L) {
            android.util.Log.i("IndexPerf", "fastScrollMs=${SystemClock.elapsedRealtime() - fastScrollStartedAt}")
            fastScrollStartedAt = 0L
        }
        updateFastScrollerSectionTitle(first)

        if (canScroll && showForScroll) {
            binding.fastScrollerView.show()
            binding.fastScrollerView.hideDelayed()
        }
    }

    private fun updateFastScrollerSectionTitle(first: Int) {
        val title = FastScrollSectionIndex.titleForPosition(fastScrollSections, first)
        binding.fastScrollerView.setCurrentSectionTitle(title)
    }

    fun resetSections() {
        committed = false
        selection?.finish(stale = true)
        favorites?.reset()
        fastScrollSections = emptyList()
        binding.fastScrollerView.setSections(emptyList())
        binding.fastScrollerView.setCurrentSectionTitle(null)
        binding.fastScrollerView.setEnabledForContent(false)
    }

    fun commitSections(sections: List<FastScrollSection>) {
        committed = true
        favorites?.settle()
        fastScrollSections = sections
        binding.fastScrollerView.setSections(sections)
        val manager = binding.recyclerView.layoutManager as LinearLayoutManager
        updateFastScrollerSectionTitle(manager.findFirstVisibleItemPosition())
        binding.recyclerView.post {
            syncFastScroller(showForScroll = false)
        }
    }

    fun updateLayoutManager(currentViewMode: MediaAdapter.ViewMode) {
        binding.fastScrollerView.setEnabledForContent(false)
        mediaHeight = 0
        measuredHeaderHeight = 0
        val columns = if (currentViewMode == MediaAdapter.ViewMode.GRID) 3 else 1
        rows = MediaGridSpanLookup(columns) {
            (binding.recyclerView.adapter as? GroupedMediaAdapter)?.currentList
        }
        val manager = if (columns > 1) {
            GridLayoutManager(binding.root.context, columns).apply { spanSizeLookup = rows }
        } else LinearLayoutManager(binding.root.context)
        vertical = OrientationHelper.createVerticalHelper(manager)
        binding.recyclerView.layoutManager = manager
        mediaAdapter.viewMode = currentViewMode
        groupedMediaAdapter.viewMode = currentViewMode
        binding.recyclerView.post {
            syncFastScroller(showForScroll = false)
        }
    }
}
