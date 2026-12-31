package org.iurl.litegallery
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import org.iurl.litegallery.databinding.ItemGroupHeaderBinding
import org.iurl.litegallery.databinding.ItemMediaBinding
import org.iurl.litegallery.databinding.ItemMediaDetailedBinding
import org.iurl.litegallery.databinding.ItemMediaListBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GroupedMediaAdapter(
    private val onMediaClick: (MediaItemSkeleton, Int) -> Unit,
    private val onDetailedMetadataNeeded: ((MediaItemSkeleton, Int) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val differ = androidx.recyclerview.widget.AsyncListDiffer(
        this,
        object : androidx.recyclerview.widget.DiffUtil.ItemCallback<FolderDisplayItem>() {
            override fun areItemsTheSame(oldItem: FolderDisplayItem, newItem: FolderDisplayItem): Boolean {
                if (oldItem is FolderDisplayItem.Header && newItem is FolderDisplayItem.Header) {
                    return oldItem.title == newItem.title
                }
                if (oldItem is FolderDisplayItem.Media && newItem is FolderDisplayItem.Media) {
                    return oldItem.skeleton.path == newItem.skeleton.path
                }
                return false
            }

            override fun areContentsTheSame(oldItem: FolderDisplayItem, newItem: FolderDisplayItem): Boolean {
                return oldItem == newItem
            }
        }
    )

    internal var favorites: GridFavorites? = null
    internal var selection: GridSelectionController? = null

    var viewMode: MediaAdapter.ViewMode = MediaAdapter.ViewMode.GRID
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount)
        }

    companion object {
        private const val VIEW_TYPE_HEADER = 10
        private const val VIEW_TYPE_GRID = 11
        private const val VIEW_TYPE_LIST = 12
        private const val VIEW_TYPE_DETAILED = 13
    }

    fun submitList(newItems: List<FolderDisplayItem>?, bypassDiff: Boolean = false, commitCallback: (() -> Unit)? = null) {
        val safeItems = newItems ?: emptyList()
        if (bypassDiff || differ.currentList.isEmpty()) {
            differ.submitList(null)
            differ.submitList(safeItems, commitCallback)
        } else {
            differ.submitList(safeItems, commitCallback)
        }
    }

    val currentList: List<FolderDisplayItem>
        get() = differ.currentList

    fun getItem(position: Int): FolderDisplayItem = differ.currentList[position]

    // Path -> adapter position of the list the differ shows. AsyncListDiffer hands out the
    // same read-only list until a new one is committed, so the index is rebuilt (O(N)) only
    // once per list change and each lookup is O(1).
    private var indexedList: List<FolderDisplayItem>? = null
    private var indexByPath = HashMap<String, Int>()

    init {
        // A later list may never request metadata. Retire the previous path index
        // on commit rather than keeping its paths and display rows until a lookup.
        differ.addListListener { previous, _ ->
            if (indexedList === previous) {
                indexedList = null
                indexByPath = HashMap()
            }
        }
    }

    internal fun releaseItems() {
        // Submitting null invalidates outstanding diffs without diffing the outgoing list.
        differ.submitList(null)
    }

    /**
     * Adapter position of the media item with [id], looked up by its [path] in O(1). Falls back
     * to a scan only if the path is not found or belongs to another id, so the result is the
     * same as searching by id.
     */
    fun positionOf(path: String, id: Long): Int {
        val list = differ.currentList
        if (list !== indexedList) {
            indexByPath.clear()
            list.forEachIndexed { index, item ->
                if (item is FolderDisplayItem.Media) indexByPath[item.skeleton.path] = index
            }
            indexedList = list
        }
        val fast = indexByPath[path]
        if (fast != null && (list.getOrNull(fast) as? FolderDisplayItem.Media)?.skeleton?.id == id) {
            return fast
        }
        return list.indexOfFirst { it is FolderDisplayItem.Media && it.skeleton.id == id }
    }

    override fun getItemCount(): Int = differ.currentList.size

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is FolderDisplayItem.Header -> VIEW_TYPE_HEADER
            is FolderDisplayItem.Media -> when (viewMode) {
                MediaAdapter.ViewMode.GRID -> VIEW_TYPE_GRID
                MediaAdapter.ViewMode.LIST -> VIEW_TYPE_LIST
                MediaAdapter.ViewMode.DETAILED -> VIEW_TYPE_DETAILED
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> HeaderViewHolder(ItemGroupHeaderBinding.inflate(inflater, parent, false))
            VIEW_TYPE_GRID -> GridViewHolder(ItemMediaBinding.inflate(inflater, parent, false), parent)
            VIEW_TYPE_LIST -> ListViewHolder(ItemMediaListBinding.inflate(inflater, parent, false))
            VIEW_TYPE_DETAILED -> DetailedViewHolder(ItemMediaDetailedBinding.inflate(inflater, parent, false))
            else -> throw IllegalArgumentException("Unknown view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is FolderDisplayItem.Header -> (holder as HeaderViewHolder).bind(item)
            is FolderDisplayItem.Media -> {
                val skeleton = item.skeleton
                favorites?.bind(holder.itemView, skeleton)
                val metadata = if (skeleton.isVideo || holder is DetailedViewHolder) MediaMetadataCache.get(skeleton) else null

                when (holder) {
                    is GridViewHolder -> holder.bind(item, metadata, position)
                    is ListViewHolder -> holder.bind(item, metadata)
                    is DetailedViewHolder -> {
                        holder.bind(item, metadata ?: skeleton.toBaselineMediaItem())
                        onDetailedMetadataNeeded?.invoke(skeleton, position)
                    }
                }
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(MediaAdapter.PAYLOAD_META_LOADED)) {
            onBindViewHolder(holder, position)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    fun isHeaderPosition(position: Int): Boolean {
        return differ.currentList.getOrNull(position) is FolderDisplayItem.Header
    }

    private fun bindActions(view: android.view.View, row: FolderDisplayItem.Media) {
        val controller = selection
        if (controller != null) controller.bind(view, row.skeleton, row.mediaIndex)
        else view.setOnClickListener { onMediaClick(row.skeleton, row.mediaIndex) }
    }

    inner class HeaderViewHolder(private val binding: ItemGroupHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(header: FolderDisplayItem.Header) {
            binding.groupHeaderTextView.text = if (header.count > 0) {
                "${header.title} (${header.count})"
            } else {
                header.title
            }
        }
    }

    inner class GridViewHolder(private val binding: ItemMediaBinding, private val list: ViewGroup) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(displayItem: FolderDisplayItem.Media, mediaItem: MediaItem?, position: Int) {
            val skeleton = displayItem.skeleton
            MediaThumbnails.bindGrid(binding.thumbnailImageView, skeleton, list, position)
            bindVideoOverlay(
                isVideo = skeleton.isVideo,
                duration = mediaItem?.getFormattedDuration().orEmpty(),
                playIcon = binding.playIcon,
                durationView = binding.durationTextView
            )

            binding.sourceBadgeTextView.visibility = android.view.View.GONE
            binding.sourceBadgeTextView.contentDescription = null

            bindActions(binding.root, displayItem)
        }
    }

    inner class ListViewHolder(private val binding: ItemMediaListBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(displayItem: FolderDisplayItem.Media, mediaItem: MediaItem?) {
            val skeleton = displayItem.skeleton
            bindThumbnail(binding, skeleton, mediaItem)
            binding.fileNameTextView.text = skeleton.name
            bindActions(binding.root, displayItem)
        }
    }

    inner class DetailedViewHolder(private val binding: ItemMediaDetailedBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(displayItem: FolderDisplayItem.Media, mediaItem: MediaItem) {
            val skeleton = displayItem.skeleton
            bindThumbnail(binding, skeleton, mediaItem)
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

            bindActions(binding.root, displayItem)
        }
    }

    private fun bindThumbnail(binding: ItemMediaListBinding, skeleton: MediaItemSkeleton, mediaItem: MediaItem?) {
        if (skeleton.isRemote && skeleton.isVideo) {
            binding.thumbnailImageView.setImageResource(R.drawable.ic_image_placeholder)
        } else {
            MediaThumbnails.request(Glide.with(binding.root.context), skeleton)
                .placeholder(R.drawable.ic_image_placeholder)
                .error(R.drawable.ic_image_placeholder)
                .into(binding.thumbnailImageView)
        }

        bindVideoOverlay(
            isVideo = skeleton.isVideo,
            duration = mediaItem?.getFormattedDuration().orEmpty(),
            playIcon = binding.playIcon,
            durationView = binding.durationTextView
        )
    }

    private fun bindThumbnail(binding: ItemMediaDetailedBinding, skeleton: MediaItemSkeleton, mediaItem: MediaItem) {
        if (skeleton.isRemote && skeleton.isVideo) {
            binding.thumbnailImageView.setImageResource(R.drawable.ic_image_placeholder)
        } else {
            MediaThumbnails.request(Glide.with(binding.root.context), skeleton)
                .placeholder(R.drawable.ic_image_placeholder)
                .error(R.drawable.ic_image_placeholder)
                .into(binding.thumbnailImageView)
        }

        bindVideoOverlay(
            isVideo = skeleton.isVideo,
            duration = mediaItem.getFormattedDuration(),
            playIcon = binding.playIcon,
            durationView = binding.durationTextView
        )
    }

    private fun bindVideoOverlay(
        isVideo: Boolean,
        duration: String,
        playIcon: android.view.View,
        durationView: android.widget.TextView
    ) {
        if (isVideo) {
            playIcon.visibility = android.view.View.VISIBLE
            if (duration.isNotEmpty()) {
                durationView.visibility = android.view.View.VISIBLE
                durationView.text = duration
            } else {
                durationView.visibility = android.view.View.GONE
            }
        } else {
            playIcon.visibility = android.view.View.GONE
            durationView.visibility = android.view.View.GONE
        }
    }

    private fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return ""
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0

        return when {
            gb >= 1 -> String.format(Locale.getDefault(), "%.2f GB", gb)
            mb >= 1 -> String.format(Locale.getDefault(), "%.2f MB", mb)
            kb >= 1 -> String.format(Locale.getDefault(), "%.1f KB", kb)
            else -> "$bytes B"
        }
    }

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    private fun formatDate(timestamp: Long): String {
        if (timestamp <= 0) return ""
        return dateFormat.format(Date(timestamp))
    }
}
