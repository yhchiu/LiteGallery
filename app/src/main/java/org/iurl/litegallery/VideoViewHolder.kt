package org.iurl.litegallery

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.RecyclerView
import org.iurl.litegallery.databinding.ItemMediaViewerBinding
import java.io.File

class VideoViewHolder(
    private val binding: ItemMediaViewerBinding,
    private val onMediaClick: () -> Unit,
    private val onPlayPauseClick: () -> Unit
) : RecyclerView.ViewHolder(binding.root) {

    var exoPlayer: ExoPlayer? = null
        private set

    private var boundMediaItem: org.iurl.litegallery.MediaItem? = null
    internal val isRemote get() = boundMediaItem?.isRemote == true
    private var history: ViewerPlaybackHistory? = null
    private var hasBeenPlayed = false
    private var isPlayerReady = false
    private var hasRenderedFrame = false
    private var showLoadingIndicatorRunnable: Runnable? = null
    private var isActive = false
    var isInvalidVideo = false
        private set

    fun bind(mediaItem: org.iurl.litegallery.MediaItem, shouldActivate: Boolean) {
        boundMediaItem = mediaItem
        isActive = shouldActivate

        binding.photoImageView.visibility = View.GONE
        binding.videoContainer.visibility = View.VISIBLE
        binding.videoThumbnail?.visibility = View.GONE
        binding.videoLoadingIndicator?.visibility = View.GONE
        binding.playButton?.visibility = if (hasBeenPlayed) View.GONE else View.VISIBLE

        binding.root.setOnClickListener {
            onMediaClick()
        }
        binding.playButton?.setOnClickListener {
            onPlayPauseClick()
        }

        if (shouldActivate) {
            activateSharedPlayer()
        } else {
            deactivateSharedPlayer()
        }
    }

    fun setVideoActive(shouldActivate: Boolean) {
        isActive = shouldActivate
        if (shouldActivate) {
            activateSharedPlayer()
        } else {
            deactivateSharedPlayer()
        }
    }

    fun ensurePreparedIfNeeded() {
        if (!isActive) return
        if (exoPlayer == null) {
            activateSharedPlayer()
        }
    }

    fun isPlayerAvailable(): Boolean {
        return exoPlayer != null && !isInvalidVideo
    }

    fun reloadVideo() {
        retryCount = 0
        isInvalidVideo = false
        hasBeenPlayed = false
        hasRenderedFrame = false
        hideLoadingIndicator()
        PlaybackDiagnostics.recordManualReload(binding.root.context, boundMediaItem?.path)
        if (!isActive) {
            isActive = true
            activateSharedPlayer()
            return
        }
        prepareCurrentMedia()
    }

    internal fun onSeekStarted() {
        history?.userInput()
    }

    private fun closeHistory() {
        history?.close()
        history = null
    }

    fun onPause() {
        if (activeOwner === this) {
            // Stop first. onPlayWhenReadyChanged saves the pause position. If the player
            // was already paused, still cancel any outstanding resume prompt.
            sharedPlayer?.pause()
            history?.pause()
        }
    }

    fun onResume() {
        if (activeOwner === this) {
            sharedPlayer?.playWhenReady = false
        }
    }

    fun releasePlayer() {
        deactivateSharedPlayer()
    }

    fun getZoomablePlayerView(): org.iurl.litegallery.ZoomablePlayerView? {
        return binding.playerView as? org.iurl.litegallery.ZoomablePlayerView
    }

    private fun activateSharedPlayer() {
        val mediaItem = boundMediaItem ?: return
        val player = ensureSharedPlayer(binding.root.context, mediaItem.isRemote)

        if (activeOwner !== this) {
            cancelLoadingTimeout()
            activeOwner?.closeHistory()
            activeOwner?.hideLoadingIndicator()
            activeOwner?.detachPlayerViewOnly()
            activeOwner?.exoPlayer = null
            activeOwner = this
            retryCount = 0
        }

        attachPlayer(player)

        if (activeItem?.path != mediaItem.path || activeItem?.id != mediaItem.id ||
            activeItem?.size != mediaItem.size || activeItem?.dateModified != mediaItem.dateModified ||
            player.currentMediaItem == null || isInvalidVideo) {
            hasBeenPlayed = false
            isInvalidVideo = false
            prepareCurrentMedia()
            return
        }

        if (history == null) history = ViewerPlaybackHistory.attach(this, player, mediaItem, reusing = true)
        hasBeenPlayed = player.currentPosition > 0L
        isPlayerReady = player.playbackState == Player.STATE_READY
        hasRenderedFrame = hasRenderedFrame || hasLikelyRenderedFrame(player)
        if (hasRenderedFrame) {
            showReadyUi()
        } else {
            showLoadingUi()
        }
        if (!isPlayerReady) {
            scheduleLoadingTimeout()
        }
    }

    private fun deactivateSharedPlayer() {
        closeHistory()
        hideLoadingIndicator()
        if (activeOwner === this) {
            sharedPlayer?.pause()
            cancelLoadingTimeout()
            detachPlayerViewOnly()
            activeOwner = null
        }
        exoPlayer = null
    }

    private fun attachPlayer(player: ExoPlayer) {
        if (binding.playerView.player !== player) {
            binding.playerView.player = player
        }
        binding.playerView.setKeepContentOnPlayerReset(true)
        binding.playerView.useController = false
        exoPlayer = player
    }

    private fun detachPlayerViewOnly() {
        if (binding.playerView.player != null) {
            binding.playerView.player = null
        }
    }

    private fun prepareCurrentMedia() {
        val item = boundMediaItem ?: return
        val player = sharedPlayer ?: return
        if (!isActive || activeOwner !== this) return

        closeHistory()

        isPlayerReady = false
        hasRenderedFrame = false
        hideLoadingIndicator()
        showLoadingUi()

        val remoteSource = MediaSourceRegistry.forPath(item.path)
        if (remoteSource != null) {
            // Remote streaming (e.g. SMB): use the source's custom Media3 media source.
            player.setMediaSource(remoteSource.createExoMediaSource(binding.root.context, item.path), true)
        } else {
            val mediaUri = if (item.path.startsWith("content://")) {
                Uri.parse(item.path)
            } else {
                Uri.fromFile(File(item.path))
            }
            player.setMediaItem(MediaItem.fromUri(mediaUri), true)
        }

        activeItem = item
        history = ViewerPlaybackHistory.attach(this, player, item)
        player.prepare()
        scheduleLoadingTimeout()
    }

    private fun showLoadingUi() {
        scheduleLoadingIndicator()
        binding.videoThumbnail?.visibility = View.GONE
        binding.playButton?.visibility = View.GONE
    }

    private fun showReadyUi() {
        hideLoadingIndicator()
        hasRenderedFrame = true
        binding.videoThumbnail?.visibility = View.GONE
        binding.playButton?.visibility = if (hasBeenPlayed) View.GONE else View.VISIBLE
    }

    private fun showInvalidUi() {
        hideLoadingIndicator()
        hasRenderedFrame = false
        binding.videoThumbnail?.visibility = View.VISIBLE
        binding.playButton?.visibility = View.GONE
    }

    private fun scheduleLoadingIndicator() {
        if (showLoadingIndicatorRunnable != null) return
        val loadingIndicator = binding.videoLoadingIndicator ?: return
        val runnable = Runnable {
            showLoadingIndicatorRunnable = null
            if (!isActive || activeOwner !== this) return@Runnable
            loadingIndicator.visibility = View.VISIBLE
        }
        showLoadingIndicatorRunnable = runnable
        loadingIndicator.postDelayed(runnable, LOADING_INDICATOR_DELAY_MS)
    }

    private fun hideLoadingIndicator() {
        showLoadingIndicatorRunnable?.let { runnable ->
            binding.videoLoadingIndicator?.removeCallbacks(runnable)
        }
        showLoadingIndicatorRunnable = null
        binding.videoLoadingIndicator?.visibility = View.GONE
    }

    private fun onSharedPlaybackStateChanged(playbackState: Int) {
        if (activeOwner !== this) return
        if (isInvalidVideo) {
            cancelLoadingTimeout()
            showInvalidUi()
            return
        }

        when (playbackState) {
            Player.STATE_READY -> {
                isPlayerReady = true
                retryCount = 0
                cancelLoadingTimeout()
                if (hasLikelyRenderedFrame(exoPlayer)) {
                    showReadyUi()
                } else {
                    showLoadingUi()
                }
            }

            Player.STATE_BUFFERING -> {
                isPlayerReady = false
                showLoadingUi()
            }

            Player.STATE_ENDED -> {
                hideLoadingIndicator()
                history?.ended()
                exoPlayer?.pause()
                exoPlayer?.seekTo(0)
            }

            Player.STATE_IDLE -> {
                isPlayerReady = false
                hasRenderedFrame = false
                showLoadingUi()
            }
        }
    }

    private fun onSharedIsPlayingChanged(isPlaying: Boolean) {
        if (activeOwner !== this) return

        if (isPlaying && !hasBeenPlayed) {
            hasBeenPlayed = true
            binding.playButton?.visibility = View.GONE
        }

        if (!isPlaying && isPlayerReady && !hasBeenPlayed) {
            binding.playButton?.visibility = View.VISIBLE
        }
    }

    private fun onSharedPlayerError(error: PlaybackException) {
        if (activeOwner !== this) return

        PlaybackDiagnostics.recordPlaybackError(
            context = binding.root.context,
            mediaPath = boundMediaItem?.path,
            errorCodeName = error.errorCodeName,
            errorMessage = error.message,
            retryCount = retryCount
        )

        android.util.Log.e(
            "VideoViewHolder",
            "Playback error: ${error.errorCodeName}, ${error.message}"
        )

        if (error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION) {
            cancelLoadingTimeout()
            isInvalidVideo = true
            showInvalidUi()
            android.util.Log.e("VideoViewHolder", "Marking video invalid immediately: permission denied")
            return
        }

        retryPrepare("player_error")
    }

    private fun onSharedVideoSizeChanged(videoSize: VideoSize) {
        if (activeOwner !== this) return
        getZoomablePlayerView()?.setVideoSize(videoSize.width, videoSize.height)
    }

    private fun onSharedRenderedFirstFrame() {
        if (activeOwner !== this) return
        showReadyUi()
    }

    private fun hasLikelyRenderedFrame(player: ExoPlayer?): Boolean {
        val currentPlayer = player ?: return false
        if (currentPlayer.currentPosition > 0L) return true
        val videoSize = currentPlayer.videoSize
        return currentPlayer.playbackState == Player.STATE_READY &&
            videoSize.width > 0 &&
            videoSize.height > 0
    }

    private fun retryPrepare(reason: String) {
        if (!isActive || activeOwner !== this) return

        if (retryCount >= MAX_RETRIES) {
            isInvalidVideo = true
            PlaybackDiagnostics.recordMarkedInvalid(
                context = binding.root.context,
                mediaPath = boundMediaItem?.path,
                reason = reason,
                retryCount = retryCount
            )
            showInvalidUi()
            android.util.Log.e("VideoViewHolder", "Marking video invalid after retries: $reason")
            return
        }

        retryCount++
        PlaybackDiagnostics.recordRetry(
            context = binding.root.context,
            mediaPath = boundMediaItem?.path,
            reason = reason,
            retryCount = retryCount,
            maxRetries = MAX_RETRIES
        )
        android.util.Log.w("VideoViewHolder", "Retrying playback ($retryCount/$MAX_RETRIES): $reason")
        prepareCurrentMedia()
    }

    companion object {
        private var sharedPlayer: ExoPlayer? = null
        private var sharedPlayerListener: Player.Listener? = null
        private var activeOwner: VideoViewHolder? = null
        private var activeItem: org.iurl.litegallery.MediaItem? = null
        private var retryCount = 0

        private const val MAX_RETRIES = 3
        private const val LOADING_TIMEOUT_MS = 30000L
        private const val LOADING_INDICATOR_DELAY_MS = 250L

        private val mainHandler = Handler(Looper.getMainLooper())
        private var loadingTimeoutRunnable: Runnable? = null

        @Synchronized
        private fun ensureSharedPlayer(context: Context, remote: Boolean): ExoPlayer {
            sharedPlayer?.let { existing ->
                if (activeItem?.isRemote == remote) return existing
                releaseSharedPlayer()
            }

            val builder = ExoPlayer.Builder(context.applicationContext)
            if (remote) {
                // Aim for a quick start after opening or seeking. Keep Media3's
                // larger recovery buffer if playback actually runs out of data.
                builder.setLoadControl(
                    DefaultLoadControl.Builder()
                        .setBufferDurationsMs(
                            DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                            DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                            750,
                            DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                        )
                        .build()
                )
            }
            val player = builder.build()
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    activeOwner?.onSharedPlaybackStateChanged(playbackState)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    activeOwner?.onSharedIsPlayingChanged(isPlaying)
                }

                override fun onPlayerError(error: PlaybackException) {
                    activeOwner?.onSharedPlayerError(error)
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    activeOwner?.onSharedVideoSizeChanged(videoSize)
                }

                override fun onRenderedFirstFrame() {
                    activeOwner?.onSharedRenderedFirstFrame()
                }
            }
            player.addListener(listener)

            sharedPlayerListener = listener
            sharedPlayer = player
            return player
        }

        private fun scheduleLoadingTimeout() {
            cancelLoadingTimeout()
            loadingTimeoutRunnable = Runnable {
                val owner = activeOwner ?: return@Runnable
                val player = sharedPlayer ?: return@Runnable
                if (owner.isPlayerReady || player.playbackState == Player.STATE_READY) {
                    return@Runnable
                }
                PlaybackDiagnostics.recordLoadingTimeout(
                    context = owner.binding.root.context,
                    mediaPath = owner.boundMediaItem?.path,
                    playbackState = player.playbackState,
                    retryCount = retryCount,
                    maxRetries = MAX_RETRIES
                )
                owner.retryPrepare("loading_timeout")
            }
            mainHandler.postDelayed(loadingTimeoutRunnable!!, LOADING_TIMEOUT_MS)
        }

        private fun cancelLoadingTimeout() {
            loadingTimeoutRunnable?.let {
                mainHandler.removeCallbacks(it)
                loadingTimeoutRunnable = null
            }
        }

        @JvmStatic
        fun releaseSharedPlayer() {
            cancelLoadingTimeout()

            activeOwner?.closeHistory()
            activeOwner?.hideLoadingIndicator()
            activeOwner?.detachPlayerViewOnly()
            activeOwner?.exoPlayer = null
            activeOwner = null
            activeItem = null
            retryCount = 0

            sharedPlayer?.let { player ->
                sharedPlayerListener?.let { listener ->
                    player.removeListener(listener)
                }
                player.release()
            }

            sharedPlayer = null
            sharedPlayerListener = null
        }
    }
}
