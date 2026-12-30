package org.iurl.litegallery

import android.os.Parcelable
import android.os.SystemClock
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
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
    var deferFastScrollerUntilFinalLoad = false
    var fastScrollStartedAt = 0L
    private var fastScrollSections: List<FastScrollSection> = emptyList()
    private var lockedFastScrollRange = 0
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
        binding.recyclerView.adapter = null
        mediaAdapter.releaseItems()
        groupedMediaAdapter.releaseItems()
        resetSections()
    }

    fun setupFastScroller() {
        binding.recyclerView.isVerticalScrollBarEnabled = false
        binding.fastScrollerView.setSections(emptyList())
        binding.fastScrollerView.setEnabledForContent(false)
        binding.fastScrollerView.setDragListener(object : FolderFastScrollerView.DragListener {
            override fun onDragStarted(): Boolean {
                if (binding.swipeRefresh.isRefreshing) return false

                val scrollRange = binding.recyclerView.computeVerticalScrollRange()
                val scrollExtent = binding.recyclerView.computeVerticalScrollExtent()
                val scrollableRange = scrollRange - scrollExtent
                if (scrollableRange <= 0) return false

                onDragStarted?.invoke()
                lockedFastScrollRange = scrollableRange
                swipeRefreshEnabledBeforeFastScroll = binding.swipeRefresh.isEnabled
                binding.swipeRefresh.isEnabled = false
                return true
            }

            override fun onDragMoved(fraction: Float) {
                val scrollableRange = lockedFastScrollRange
                if (scrollableRange <= 0) return

                val desiredOffset = (fraction * scrollableRange).roundToInt()
                val delta = desiredOffset - binding.recyclerView.computeVerticalScrollOffset()
                if (delta != 0) {
                    scrollRecyclerViewForFastDrag(fraction, delta)
                }
                syncFastScroller(showForScroll = false)
            }

            override fun onDragStopped() {
                lockedFastScrollRange = 0
                binding.swipeRefresh.isEnabled = swipeRefreshEnabledBeforeFastScroll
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

    private fun scrollRecyclerViewForFastDrag(fraction: Float, delta: Int) {
        val recyclerView = binding.recyclerView
        val jumpThreshold = recyclerView.height * 2
        if (kotlin.math.abs(delta) <= jumpThreshold) {
            recyclerView.scrollBy(0, delta)
            return
        }

        val itemCount = recyclerView.adapter?.itemCount ?: 0
        if (itemCount <= 0) return

        val targetPosition = (fraction * (itemCount - 1)).roundToInt()
            .coerceIn(0, itemCount - 1)
        (recyclerView.layoutManager as? LinearLayoutManager)
            ?.scrollToPositionWithOffset(targetPosition, 0)
    }

    fun syncFastScroller(showForScroll: Boolean = false) {
        val recyclerView = binding.recyclerView
        val scrollOffset = recyclerView.computeVerticalScrollOffset()
        val scrollRange = recyclerView.computeVerticalScrollRange()
        val scrollExtent = recyclerView.computeVerticalScrollExtent()
        val canScroll = recyclerView.visibility == View.VISIBLE &&
            itemCount > 0 &&
            scrollRange > scrollExtent &&
            !deferFastScrollerUntilFinalLoad

        binding.fastScrollerView.setScrollMetrics(scrollOffset, scrollRange, scrollExtent)
        binding.fastScrollerView.setEnabledForContent(canScroll)
        if (BuildConfig.DEBUG && canScroll && fastScrollStartedAt != 0L) {
            android.util.Log.i("IndexPerf", "fastScrollMs=${SystemClock.elapsedRealtime() - fastScrollStartedAt}")
            fastScrollStartedAt = 0L
        }
        updateFastScrollerSectionTitle()

        if (canScroll && showForScroll) {
            binding.fastScrollerView.show()
            binding.fastScrollerView.hideDelayed()
        }
    }

    private fun updateFastScrollerSectionTitle() {
        val firstVisiblePosition =
            (binding.recyclerView.layoutManager as? LinearLayoutManager)
                ?.findFirstVisibleItemPosition()
                ?: RecyclerView.NO_POSITION
        val title = FastScrollSectionIndex.titleForPosition(fastScrollSections, firstVisiblePosition)
        binding.fastScrollerView.setCurrentSectionTitle(title)
    }

    fun resetSections() {
        fastScrollSections = emptyList()
        binding.fastScrollerView.setSections(emptyList())
        binding.fastScrollerView.setCurrentSectionTitle(null)
        binding.fastScrollerView.setEnabledForContent(false)
    }

    fun commitSections(sections: List<FastScrollSection>) {
        fastScrollSections = sections
        binding.fastScrollerView.setSections(sections)
        updateFastScrollerSectionTitle()
        binding.recyclerView.post {
            syncFastScroller(showForScroll = false)
        }
    }

    fun updateLayoutManager(currentViewMode: MediaAdapter.ViewMode) {
        binding.recyclerView.layoutManager = when (currentViewMode) {
            MediaAdapter.ViewMode.GRID -> GridLayoutManager(binding.root.context, 3).apply {
                spanSizeLookup = MediaGridSpanLookup(spanCount) {
                    (binding.recyclerView.adapter as? GroupedMediaAdapter)?.currentList
                }
            }
            MediaAdapter.ViewMode.LIST, MediaAdapter.ViewMode.DETAILED -> LinearLayoutManager(binding.root.context)
        }
        mediaAdapter.viewMode = currentViewMode
        groupedMediaAdapter.viewMode = currentViewMode
        binding.recyclerView.post {
            syncFastScroller(showForScroll = false)
        }
    }
}
