package org.iurl.litegallery

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.imageview.ShapeableImageView
import org.iurl.litegallery.databinding.ItemMediaBinding
import org.iurl.litegallery.databinding.ItemMediaListBinding
import org.iurl.litegallery.databinding.ItemMediaDetailedBinding
import org.iurl.litegallery.theme.ThemeColorResolver
import java.text.SimpleDateFormat
import java.util.*

class MediaAdapter(
    private val onMediaClick: (MediaItemSkeleton, Int) -> Unit,
    private val onMediaLongClick: ((MediaItemSkeleton, Int) -> Unit)? = null,
    private val isItemSelected: ((MediaItemSkeleton) -> Boolean)? = null,
    private val sourceBadgeLabelProvider: ((MediaItemSkeleton) -> String?)? = null,
    private val sourceBadgeContentDescriptionProvider: ((MediaItemSkeleton) -> String?)? = null,
    private val onDetailedMetadataNeeded: ((MediaItemSkeleton, Int) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items = mutableListOf<MediaItemSkeleton>()

    /** Called only after detaching a destroyed screen. Drop the entire backing array. */
    internal fun releaseItems() {
        items = mutableListOf()
        pathIndex = null
    }

    // Materialize only for selections, edits and metadata updates. The temporary
    // grid shown during a photo scan usually never needs a path lookup.
    private var pathIndex: MutableMap<String, Int>? = null
    private val indexByPath: MutableMap<String, Int>
        get() = pathIndex ?: HashMap<String, Int>(items.size).also { index ->
            items.forEachIndexed { position, item -> index[item.path] = position }
            pathIndex = index
        }

    var viewMode: ViewMode = ViewMode.GRID
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount)
        }

    enum class ViewMode {
        GRID, LIST, DETAILED
    }

    companion object {
        private const val VIEW_TYPE_GRID = 0
        private const val VIEW_TYPE_LIST = 1
        private const val VIEW_TYPE_DETAILED = 2
        private const val PAYLOAD_SELECTION_STATE = "payload_selection_state"
        private const val PAYLOAD_NAME_CHANGED = "payload_name_changed"
        const val PAYLOAD_META_LOADED = "payload_meta_loaded"
        private const val SELECTION_STROKE_DP = 2f
    }

    @Suppress("UNUSED_PARAMETER")
    fun submitList(newItems: List<MediaItemSkeleton>, bypassDiff: Boolean = false, commitCallback: (() -> Unit)? = null) {
        // A completed preview can now be the immutable Viewer / grouped grid source.
        // Replacing the backing list must not clear that snapshot.
        replaceItems(ArrayList(newItems))
        commitCallback?.invoke()
    }

    private fun replaceItems(rows: ArrayList<MediaItemSkeleton>) {
        items = rows
        pathIndex = null
        notifyDataSetChanged()
    }

    /**
     * The temporary flat grid and the folder load grow one buffer on the main thread.
     * A refresh that keeps an existing grid never attaches the new buffer here.
     */
    internal fun showFolderPreview(rows: ArrayList<MediaItemSkeleton>) = replaceItems(rows)

    internal fun appendFolderPage(
        rows: ArrayList<MediaItemSkeleton>,
        delta: List<MediaItemSkeleton>,
        showInPreview: Boolean
    ): ArrayList<MediaItemSkeleton> {
        if (items !== rows) {
            rows.addAll(delta)
        } else if (showInPreview) {
            appendSkeletons(delta)
        } else {
            // The last page or a filter change must leave the visible prefix unchanged.
            return ArrayList<MediaItemSkeleton>(rows.size + delta.size).apply {
                addAll(rows)
                addAll(delta)
            }
        }
        return rows
    }

    fun appendSkeletons(deltaItems: List<MediaItemSkeleton>) {
        if (deltaItems.isEmpty()) return
        val start = items.size
        items.addAll(deltaItems)
        pathIndex?.let { index ->
            deltaItems.forEachIndexed { offset, skeleton ->
                index[skeleton.path] = start + offset
            }
        }
        notifyItemRangeInserted(start, deltaItems.size)
    }

    fun renameSkeleton(oldPath: String, updated: MediaItemSkeleton): Int {
        val index = indexByPath[oldPath] ?: return -1
        items[index] = updated
        indexByPath.remove(oldPath)
        indexByPath[updated.path] = index
        notifyItemChanged(index, PAYLOAD_NAME_CHANGED)
        return index
    }

    fun removeSkeletonPaths(paths: Set<String>): Boolean {
        if (paths.isEmpty()) return false
        var changed = false
        for (index in items.indices.reversed()) {
            if (items[index].path in paths) {
                items.removeAt(index)
                notifyItemRemoved(index)
                changed = true
            }
        }
        if (changed) pathIndex = null
        return changed
    }

    val currentList: List<MediaItemSkeleton>
        get() = items

    fun getItem(position: Int): MediaItemSkeleton = items[position]

    /**
     * Adapter position of the item with [id], looked up by its [path] in O(1). Falls back to a
     * scan only if the path is not found or belongs to another id, so the result is the same
     * as searching by id.
     */
    fun positionOf(path: String, id: Long): Int {
        val fast = indexByPath[path]
        if (fast != null && items.getOrNull(fast)?.id == id) return fast
        return items.indexOfFirst { it.id == id }
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int {
        return when (viewMode) {
            ViewMode.GRID -> VIEW_TYPE_GRID
            ViewMode.LIST -> VIEW_TYPE_LIST
            ViewMode.DETAILED -> VIEW_TYPE_DETAILED
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_GRID -> {
                val binding = ItemMediaBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                GridViewHolder(binding)
            }
            VIEW_TYPE_LIST -> {
                val binding = ItemMediaListBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                ListViewHolder(binding)
            }
            VIEW_TYPE_DETAILED -> {
                val binding = ItemMediaDetailedBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                DetailedViewHolder(binding)
            }
            else -> throw IllegalArgumentException("Unknown view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val skeleton = getItem(position)
        val metadata = if (skeleton.isVideo || holder is DetailedViewHolder) MediaMetadataCache.get(skeleton) else null

        when (holder) {
            is GridViewHolder -> holder.bind(skeleton, metadata, position)
            is ListViewHolder -> holder.bind(skeleton, metadata, position)
            is DetailedViewHolder -> {
                holder.bind(skeleton, metadata ?: skeleton.toBaselineMediaItem(), position)
                onDetailedMetadataNeeded?.invoke(skeleton, position)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_SELECTION_STATE)) {
            applySelectionState(holder.itemView, getItem(position))
            return
        }
        if (payloads.contains(PAYLOAD_META_LOADED) || payloads.contains(PAYLOAD_NAME_CHANGED)) {
            onBindViewHolder(holder, position)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    fun notifySelectionChanged(changedPaths: Collection<String>) {
        if (changedPaths.isEmpty()) return

        changedPaths.forEach { path ->
            val index = indexByPath[path] ?: return@forEach
            notifyItemChanged(index, PAYLOAD_SELECTION_STATE)
        }
    }

    // Grid View Holder
    inner class GridViewHolder(private val binding: ItemMediaBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(skeleton: MediaItemSkeleton, mediaItem: MediaItem?, position: Int) {
            if (skeleton.isRemote && skeleton.isVideo) {
                binding.thumbnailImageView.setImageResource(R.drawable.ic_image_placeholder)
            } else {
                MediaThumbnails.request(Glide.with(binding.root.context), skeleton)
                    .placeholder(R.drawable.ic_image_placeholder)
                    .error(R.drawable.ic_image_placeholder)
                    .into(binding.thumbnailImageView)
            }

            if (skeleton.isVideo) {
                binding.playIcon.visibility = android.view.View.VISIBLE
                val duration = mediaItem?.getFormattedDuration().orEmpty()
                if (duration.isNotEmpty()) {
                    binding.durationTextView.visibility = android.view.View.VISIBLE
                    binding.durationTextView.text = duration
                } else {
                    binding.durationTextView.visibility = android.view.View.GONE
                }
            } else {
                binding.playIcon.visibility = android.view.View.GONE
                binding.durationTextView.visibility = android.view.View.GONE
            }

            val sourceBadgeLabel = sourceBadgeLabelProvider?.invoke(skeleton)
            if (sourceBadgeLabel.isNullOrBlank()) {
                binding.sourceBadgeTextView.visibility = android.view.View.GONE
                binding.sourceBadgeTextView.contentDescription = null
            } else {
                binding.sourceBadgeTextView.visibility = android.view.View.VISIBLE
                binding.sourceBadgeTextView.text = sourceBadgeLabel
                binding.sourceBadgeTextView.contentDescription =
                    sourceBadgeContentDescriptionProvider?.invoke(skeleton)
            }

            binding.root.setOnClickListener {
                onMediaClick(skeleton, position)
            }

            binding.root.setOnLongClickListener {
                if (onMediaLongClick != null) {
                    onMediaLongClick.invoke(skeleton, position)
                    true
                } else {
                    false
                }
            }

            applySelectionState(binding.root, skeleton)
        }
    }

    // List View Holder
    inner class ListViewHolder(private val binding: ItemMediaListBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(skeleton: MediaItemSkeleton, mediaItem: MediaItem?, position: Int) {
            if (skeleton.isRemote && skeleton.isVideo) {
                binding.thumbnailImageView.setImageResource(R.drawable.ic_image_placeholder)
            } else {
                MediaThumbnails.request(Glide.with(binding.root.context), skeleton)
                    .placeholder(R.drawable.ic_image_placeholder)
                    .error(R.drawable.ic_image_placeholder)
                    .into(binding.thumbnailImageView)
            }

            if (skeleton.isVideo) {
                binding.playIcon.visibility = android.view.View.VISIBLE
                val duration = mediaItem?.getFormattedDuration().orEmpty()
                if (duration.isNotEmpty()) {
                    binding.durationTextView.visibility = android.view.View.VISIBLE
                    binding.durationTextView.text = duration
                } else {
                    binding.durationTextView.visibility = android.view.View.GONE
                }
            } else {
                binding.playIcon.visibility = android.view.View.GONE
                binding.durationTextView.visibility = android.view.View.GONE
            }

            binding.fileNameTextView.text = skeleton.name

            binding.root.setOnClickListener {
                onMediaClick(skeleton, position)
            }

            binding.root.setOnLongClickListener {
                if (onMediaLongClick != null) {
                    onMediaLongClick.invoke(skeleton, position)
                    true
                } else {
                    false
                }
            }

            applySelectionState(binding.root, skeleton)
        }
    }

    // Detailed View Holder
    inner class DetailedViewHolder(private val binding: ItemMediaDetailedBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(skeleton: MediaItemSkeleton, mediaItem: MediaItem, position: Int) {
            if (skeleton.isRemote && skeleton.isVideo) {
                binding.thumbnailImageView.setImageResource(R.drawable.ic_image_placeholder)
            } else {
                MediaThumbnails.request(Glide.with(binding.root.context), skeleton)
                    .placeholder(R.drawable.ic_image_placeholder)
                    .error(R.drawable.ic_image_placeholder)
                    .into(binding.thumbnailImageView)
            }

            if (skeleton.isVideo) {
                binding.playIcon.visibility = android.view.View.VISIBLE
                val duration = mediaItem.getFormattedDuration()
                if (duration.isNotEmpty()) {
                    binding.durationTextView.visibility = android.view.View.VISIBLE
                    binding.durationTextView.text = duration
                } else {
                    binding.durationTextView.visibility = android.view.View.GONE
                }
            } else {
                binding.playIcon.visibility = android.view.View.GONE
                binding.durationTextView.visibility = android.view.View.GONE
            }

            binding.fileNameTextView.text = skeleton.name

            if (mediaItem.width > 0 && mediaItem.height > 0) {
                binding.resolutionTextView.text = "${mediaItem.width} x ${mediaItem.height}"
                binding.resolutionTextView.visibility = android.view.View.VISIBLE
            } else {
                binding.resolutionTextView.visibility = android.view.View.GONE
            }

            val sizeStr = formatFileSize(mediaItem.size)
            if (sizeStr.isNotEmpty()) {
                binding.fileSizeTextView.text = sizeStr
                binding.fileSizeTextView.visibility = android.view.View.VISIBLE
            } else {
                binding.fileSizeTextView.visibility = android.view.View.GONE
            }

            val dateStr = formatDate(mediaItem.dateModified)
            if (dateStr.isNotEmpty()) {
                binding.dateTextView.text = dateStr
                binding.dateTextView.visibility = android.view.View.VISIBLE
            } else {
                binding.dateTextView.visibility = android.view.View.GONE
            }

            binding.root.setOnClickListener {
                onMediaClick(skeleton, position)
            }

            binding.root.setOnLongClickListener {
                if (onMediaLongClick != null) {
                    onMediaLongClick.invoke(skeleton, position)
                    true
                } else {
                    false
                }
            }

            applySelectionState(binding.root, skeleton)
        }
    }

    private fun applySelectionState(root: android.view.View, skeleton: MediaItemSkeleton) {
        val selected = isItemSelected?.invoke(skeleton) == true
        val thumbnail = root.findViewById<android.widget.ImageView>(R.id.thumbnailImageView)

        root.isSelected = selected
        root.alpha = 1f
        val color = if (selected) selectionStrokeColor(root.context) else null
        val width = if (selected) SELECTION_STROKE_DP * root.resources.displayMetrics.density else 0f
        when (thumbnail) {
            is GridThumbnailView -> thumbnail.setSelectionStroke(color, width)
            is ShapeableImageView -> {
                thumbnail.strokeColor = color?.let { ColorStateList.valueOf(it) }
                thumbnail.strokeWidth = width
            }
        }
    }

    private var cachedSelectionStrokeColor: Int? = null

    private fun selectionStrokeColor(context: Context): Int =
        cachedSelectionStrokeColor ?: ThemeColorResolver
            .resolveColor(context, com.google.android.material.R.attr.colorPrimary)
            .also { cachedSelectionStrokeColor = it }

    private fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return ""
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0

        return when {
            gb >= 1 -> String.format("%.2f GB", gb)
            mb >= 1 -> String.format("%.2f MB", mb)
            kb >= 1 -> String.format("%.1f KB", kb)
            else -> "$bytes B"
        }
    }

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    private fun formatDate(timestamp: Long): String {
        if (timestamp <= 0) return ""
        return dateFormat.format(Date(timestamp))
    }
}
