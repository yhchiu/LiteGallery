package org.iurl.litegallery

import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.text.format.DateUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.launch

/** Owned by exactly one active binding, never by a preloaded page or the process-wide player. */
internal class ViewerPlaybackHistory private constructor(
    private val host: MediaViewerActivity,
    private val holder: VideoViewHolder,
    private val player: Player,
    private val mode: String,
    private val session: PlaybackHistoryActions.Session
) : Player.Listener {
    private val state = PlaybackSessionController()
    private var hasPendingSave = false
    private var saved: PlaybackProgress? = null
    private var prompt: AlertDialog? = null
    private val read = host.lifecycleScope.launch {
        saved = session.loaded.await()
        offerIfReady()
    }

    private fun eligible(): Boolean = state.canResume() && !host.isFinishing && !host.isDestroyed &&
        host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        host.isCurrentVideo(holder) && session.visit.active() && playbackMode(host) == mode &&
        !player.playWhenReady && player.currentPosition == 0L && player.isCurrentMediaItemSeekable &&
        player.playbackState == Player.STATE_READY

    private fun offerIfReady() {
        val progress = saved ?: return
        if (!eligible()) return
        val position = state.offer(progress, player.duration) ?: return
        if (mode == PLAYBACK_AUTO) {
            player.seekTo(position)
            return
        }
        val time = DateUtils.formatElapsedTime(position / 1000L)
        val dialog = AlertDialog.Builder(host)
            .setMessage(host.getString(R.string.playback_resume_at, time))
            .setNegativeButton(R.string.playback_from_start, null)
            .setPositiveButton(R.string.playback_resume) { _, _ ->
                if (eligible() && progress.resumeAt(player.duration) == position) player.seekTo(position)
            }
            .show()
        prompt = dialog
        ThemeHelper.applyRuntimeCustomColors(dialog)
    }

    fun userInput() {
        state.userInput()
        prompt?.dismiss()
        prompt = null
    }

    // READY can precede the first decoded frame. Seeking in that gap can leave a paused
    // decoder stuck buffering even when the entire file is already buffered.
    override fun onRenderedFirstFrame() {
        state.firstFrame()
        offerIfReady()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY) offerIfReady()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) userInput() else pause()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) state.playing()
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) userInput()
    }

    fun pause() {
        userInput()
        save(state.pause(player.currentPosition, player.duration))
    }

    fun ended() {
        save(state.ended(player.duration))
    }

    private fun save(progress: PlaybackProgress?) {
        if (progress == null) return
        hasPendingSave = true
        PlaybackHistoryActions.save(host, session, progress)
    }

    fun close() {
        player.removeListener(this)
        read.cancel()
        prompt?.dismiss()
        prompt = null
        save(state.close(player.currentPosition, player.duration))
        // Drop lookups for pages passed over during a quick swipe.
        if (!hasPendingSave) session.loaded.cancel()
    }

    companion object {
        fun attach(
            holder: VideoViewHolder, player: ExoPlayer, item: MediaItem, reusing: Boolean = false
        ): ViewerPlaybackHistory? {
            if (Build.VERSION.SDK_INT < 30 || !item.path.startsWith('/') || item.id <= 0) return null
            val host = holder.itemView.context as? MediaViewerActivity ?: return null
            if (host.intent.action == Intent.ACTION_VIEW) return null
            val mode = playbackMode(host)
            if (mode == PLAYBACK_OFF) return null
            val session = PlaybackHistoryActions.open(host, item) ?: return null
            return ViewerPlaybackHistory(host, holder, player, mode, session).also {
                player.addListener(it)
                if (player.isPlaying) it.state.playing()
                if (reusing && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0) {
                    it.onRenderedFirstFrame()
                }
            }
        }
    }
}
