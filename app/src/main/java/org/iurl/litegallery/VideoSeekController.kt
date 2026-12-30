package org.iurl.litegallery

import android.view.MotionEvent
import android.widget.SeekBar
import androidx.media3.exoplayer.ExoPlayer
import org.iurl.litegallery.databinding.ActivityMediaViewerBinding

/** One progress row per Viewer. Both the thumb and the surrounding row preview without seeking. */
internal class VideoSeekController(
    private val binding: ActivityMediaViewerBinding,
    private val currentHolder: () -> VideoViewHolder?
) : SeekBar.OnSeekBarChangeListener {
    private class Drag(val holder: VideoViewHolder, val player: ExoPlayer) {
        var previewSecond = -1L
        val media = player.currentMediaItem
        val duration = player.duration
        val resume = holder.isRemote && player.playWhenReady
    }

    private var drag: Drag? = null
    val isSeeking get() = drag != null

    init {
        binding.progressSeekBar.apply {
            max = MAX_PROGRESS
            setOnSeekBarChangeListener(this@VideoSeekController)
            setOnTouchListener { _, event ->
                // Android also calls onStopTrackingTouch after CANCEL. Retire the drag first.
                when (event.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> finish(null)
                }
                false
            }
        }
        binding.videoProgressBar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    begin()
                    previewRow(event.x)
                }
                MotionEvent.ACTION_MOVE -> previewRow(event.x)
                MotionEvent.ACTION_UP -> finish(rowProgress(event.x))
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> finish(null)
            }
            true
        }
    }

    override fun onStartTrackingTouch(seekBar: SeekBar) = begin()
    override fun onStopTrackingTouch(seekBar: SeekBar) = finish(seekBar.progress)

    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
        if (fromUser) preview(progress)
    }

    private fun rowProgress(x: Float): Int = with(binding.progressSeekBar) {
        progressAt(x, left, width)
    }

    private fun previewRow(x: Float) {
        if (!isSeeking) return
        val progress = rowProgress(x)
        binding.progressSeekBar.progress = progress
        preview(progress)
    }

    private fun preview(progress: Int) {
        val pending = drag ?: return
        val position = positionAt(progress, pending.duration)
        val second = position / 1000
        if (pending.previewSecond == second) return
        pending.previewSecond = second
        binding.currentTimeText.text = formatTime(position)
    }

    private fun begin() {
        val holder = currentHolder() ?: return
        holder.ensurePreparedIfNeeded()
        holder.onSeekStarted()
        val player = holder.exoPlayer ?: return
        if (drag != null || player.duration <= 0 || !player.isCurrentMediaItemSeekable) return
        val pending = Drag(holder, player)
        drag = pending
        if (pending.resume) player.pause()
    }

    /** A lifecycle or page transition must never restart the old video. */
    fun abandon() {
        drag = null
    }

    private fun finish(progress: Int?) {
        val pending = drag ?: return
        drag = null
        val player = pending.player
        // The same ExoPlayer can already belong to another page or a reload on the same holder.
        if (currentHolder() !== pending.holder || pending.holder.exoPlayer !== player ||
            player.currentMediaItem !== pending.media) return
        if (progress != null && player.duration > 0 && player.isCurrentMediaItemSeekable) {
            val target = positionAt(progress, player.duration)
            player.seekTo(target)
            show(target, player.duration)
        }
        if (pending.resume) player.play()
        if (progress == null) update()
    }

    fun update() {
        if (isSeeking) return
        val player = currentHolder()?.exoPlayer
        if (player == null || player.duration <= 0) return reset()
        show(player.currentPosition, player.duration)
        binding.playPauseButton.setImageResource(
            if (player.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    fun reset() {
        binding.progressSeekBar.progress = 0
        binding.currentTimeText.text = "0:00"
        binding.durationText.text = "0:00"
        binding.playPauseButton.setImageResource(R.drawable.ic_play)
    }

    private fun show(position: Long, duration: Long) {
        binding.progressSeekBar.progress = progressFor(position, duration)
        binding.currentTimeText.text = formatTime(position)
        binding.durationText.text = formatTime(duration)
    }

    companion object {
        const val MAX_PROGRESS = 1000

        fun positionAt(progress: Int, duration: Long): Long {
            if (duration <= 0) return 0L
            val fraction = progress.coerceIn(0, MAX_PROGRESS).toDouble() / MAX_PROGRESS
            return (fraction * duration).toLong().coerceIn(0L, duration)
        }

        fun progressFor(position: Long, duration: Long): Int {
            if (duration <= 0) return 0
            val fraction = position.coerceIn(0L, duration).toDouble() / duration
            return (fraction * MAX_PROGRESS).toInt()
        }

        fun progressAt(x: Float, left: Int, width: Int): Int {
            val fraction = ((x - left) / width.coerceAtLeast(1)).coerceIn(0f, 1f)
            return (fraction * MAX_PROGRESS).toInt()
        }

        fun formatTime(timeMs: Long): String {
            val seconds = (timeMs / 1000) % 60
            val minutes = (timeMs / (1000 * 60)) % 60
            val hours = timeMs / (1000 * 60 * 60)

            return if (hours > 0) {
                String.format("%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format("%d:%02d", minutes, seconds)
            }
        }
    }
}
