package org.iurl.litegallery

import android.graphics.Color
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import java.text.NumberFormat
import org.iurl.litegallery.theme.GradientHelper
import org.iurl.litegallery.theme.ThemeColorResolver

/**
 * Single-item adapter for the Home screen hero overview (Phase 1).
 *
 * Renders the masthead overview card and the "Folders" section header above the
 * folder grid. A null snapshot keeps all shortcuts inactive during indexing.
 */
class HomeOverviewAdapter(
    private val onSortClick: () -> Unit,
    private val onMediaClick: (MediaTypeFilter) -> Unit,
    private val onFoldersClick: () -> Unit,
    private val onManageHidden: () -> Unit = {},
    private val onLargeFiles: () -> Unit = {}
) : RecyclerView.Adapter<HomeOverviewAdapter.HeaderViewHolder>() {

    private var stats: OverviewStats? = null
    private var sortLabel: String? = null
    private var sortContentDescription: String? = null

    @StringRes private var folderNotice = 0

    fun submitFolderNotice(@StringRes message: Int) {
        if (folderNotice == message) return
        folderNotice = message
        notifyItemChanged(0)
    }

    fun submitStats(newStats: OverviewStats?) {
        if (stats == newStats) return
        stats = newStats
        notifyItemChanged(0)
    }

    fun submitSortIndicator(label: String, contentDescription: String) {
        if (sortLabel == label && sortContentDescription == contentDescription) return
        sortLabel = label
        sortContentDescription = contentDescription
        notifyItemChanged(0)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HeaderViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.header_home_overview, parent, false)
        return HeaderViewHolder(view)
    }

    override fun onBindViewHolder(holder: HeaderViewHolder, position: Int) {
        holder.bind()
    }

    override fun getItemCount(): Int = 1

    override fun getItemViewType(position: Int): Int = HEADER_VIEW_TYPE

    inner class HeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val heroCard: MaterialCardView = itemView.findViewById(R.id.heroOverviewCard)
        private val heroInnerLayout: ViewGroup = itemView.findViewById(R.id.heroInnerLayout)
        private val divider: View = itemView.findViewById(R.id.overviewDivider)
        private val totalView: TextView = itemView.findViewById(R.id.overviewTotal)
        private val overviewLabel: TextView = itemView.findViewById(R.id.overviewLabel)
        private val openPhotos: View = itemView.findViewById(R.id.openPhotos)
        private val openVideos: View = itemView.findViewById(R.id.openVideos)
        private val searchFolders: View = itemView.findViewById(R.id.searchFolders)
        private val photosView: TextView = itemView.findViewById(R.id.statPhotos)
        private val videosView: TextView = itemView.findViewById(R.id.statVideos)
        private val foldersView: TextView = itemView.findViewById(R.id.statFolders)
        private val largeFiles: View = itemView.findViewById(R.id.openLargeFiles)
        private val sizeView: TextView = itemView.findViewById(R.id.statSize)
        private val sectionTitle: TextView = itemView.findViewById(R.id.folderSectionTitle)
        private val sortLabelView: Chip = itemView.findViewById(R.id.sortLabel)
        private val numberFormat: NumberFormat = NumberFormat.getNumberInstance()

        init {
            applyGradientIfAvailable()
            sortLabelView.setOnClickListener {
                if (folderNotice == 0) onSortClick() else onManageHidden()
            }
        }

        fun bind() {
            val snapshot = stats
            overviewLabel.setText(if (snapshot == null) R.string.scanning_for_media else R.string.home_overview_label)
            totalView.text = snapshot?.let { numberFormat.format(it.totalItems) } ?: "…"
            sizeView.text = snapshot?.let { Formatter.formatShortFileSize(itemView.context, it.totalSizeBytes) } ?: "…"
            largeFiles.isEnabled = AlbumFeatures.LARGE_FILE_ENTRY && snapshot != null
            largeFiles.contentDescription = if (AlbumFeatures.LARGE_FILE_ENTRY) {
                itemView.context.getString(R.string.large_files_label, sizeView.text)
            } else sizeView.text
            largeFiles.setOnClickListener {
                if (AlbumFeatures.LARGE_FILE_ENTRY && snapshot != null && snapshot === stats) onLargeFiles()
            }
            bindAction(openPhotos, photosView, snapshot?.totalPhotos, R.string.home_browse_photos,
                if (snapshot?.totalPhotos == null) R.string.home_photos_not_granted else R.string.home_no_photos
            ) { onMediaClick(MediaTypeFilter.IMAGES) }
            bindAction(openVideos, videosView, snapshot?.totalVideos, R.string.home_browse_videos,
                if (snapshot?.totalVideos == null) R.string.home_videos_not_granted else R.string.home_no_videos
            ) { onMediaClick(MediaTypeFilter.VIDEOS) }
            bindAction(searchFolders, foldersView, snapshot?.totalFolders, R.string.home_search_folders,
                R.string.home_no_folders, onFoldersClick)
            if (folderNotice != 0) {
                sectionTitle.setText(folderNotice)
                sortLabelView.isChipIconVisible = false
                sortLabelView.setText(R.string.folder_manage)
                sortLabelView.contentDescription = itemView.context.getString(R.string.folder_manage_hidden)
                return
            }
            if (!sortLabelView.isChipIconVisible) {
                sectionTitle.setText(R.string.home_section_folders)
                sortLabelView.isChipIconVisible = true
            }
            val label = sortLabel ?: itemView.context.getString(R.string.folder_sort_chip_date_desc)
            sortLabelView.text = label
            sortLabelView.contentDescription = sortContentDescription
                ?: itemView.context.getString(R.string.folder_sort_content_description, label)
        }

        private fun bindAction(
            action: View,
            value: TextView,
            count: Int?,
            @StringRes label: Int,
            @StringRes unavailable: Int,
            open: () -> Unit
        ) {
            val snapshot = stats
            val context = itemView.context
            val text = when {
                snapshot == null -> "…"
                count == null -> "—"
                else -> numberFormat.format(count)
            }
            value.text = text
            action.contentDescription = when {
                snapshot == null -> context.getString(label, overviewLabel.text)
                count == null -> context.getString(unavailable)
                else -> context.getString(label, text)
            }
            action.isEnabled = snapshot != null
            action.setOnClickListener {
                // The adapter can receive a new snapshot before RecyclerView rebinds.
                if (snapshot == null || snapshot !== stats) return@setOnClickListener
                if (count == null || count == 0) {
                    Toast.makeText(context, unavailable, Toast.LENGTH_SHORT).show()
                } else {
                    open()
                }
            }
        }

        private fun applyGradientIfAvailable() {
            val context = itemView.context
            val gradient = GradientHelper.createForCurrentPack(context, heroCard.radius) ?: return
            val onGradient = ThemeColorResolver.resolveColor(
                context,
                com.google.android.material.R.attr.colorOnPrimary,
                Color.WHITE,
            )

            heroInnerLayout.background = gradient
            heroInnerLayout.setTag(R.id.tag_custom_theme_skip_subtree, true)
            heroCard.strokeWidth = 0
            heroCard.setCardBackgroundColor(Color.TRANSPARENT)
            divider.setBackgroundColor(onGradient.withAlpha(0x33))
            applyTextColor(heroInnerLayout, onGradient)
        }

        private fun applyTextColor(view: View, color: Int) {
            if (view is TextView) {
                view.setTextColor(color)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    applyTextColor(view.getChildAt(i), color)
                }
            }
        }

        private fun Int.withAlpha(alpha: Int): Int =
            (this and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
    }

    companion object {
        const val HEADER_VIEW_TYPE = 1
    }
}
