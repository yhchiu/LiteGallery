package org.iurl.litegallery

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.iurl.litegallery.databinding.ItemPlaybackHistoryBinding

internal class PlaybackHistoryAdapter(
    private val rows: List<RecentVideo>,
    private val open: (RecentVideo) -> Unit,
    private val remove: (RecentVideo) -> Unit
) : RecyclerView.Adapter<PlaybackHistoryAdapter.Holder>() {
    class Holder(val binding: ItemPlaybackHistoryBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemPlaybackHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        val entry = row.history
        val context = holder.itemView.context
        val date = DateUtils.formatDateTime(context, entry.lastPlayedAtMs,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME or
                DateUtils.FORMAT_NUMERIC_DATE)
        val progress = if (entry.completed) context.getString(R.string.playback_history_complete)
            else context.getString(R.string.playback_history_progress,
                DateUtils.formatElapsedTime(entry.positionMs / 1000),
                DateUtils.formatElapsedTime(entry.durationMs / 1000))
        with(holder.binding) {
            videoName.text = row.name
            playedAt.text = context.getString(R.string.playback_history_detail, date, progress)
            root.setOnClickListener { open(row) }
            removeHistory.contentDescription = context.getString(R.string.playback_history_remove_label, row.name)
            removeHistory.setOnClickListener { remove(row) }
        }
    }
}
