package org.iurl.litegallery

import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.signature.ObjectKey
import org.iurl.litegallery.databinding.ItemMediaViewerBinding

class MediaViewerAdapter(
    private val onMediaClick: () -> Unit
) : RecyclerView.Adapter<MediaViewerAdapter.MediaViewHolder>() {

    private var items: ViewerMediaList = ViewerMediaList.empty()
    private var onVideoDoubleClick: (() -> Unit)? = null
    private var onZoomChange: ((Float) -> Unit)? = null
    private var onBrightnessChange: ((Float) -> Unit)? = null
    private var onVolumeChange: ((Float) -> Unit)? = null
    private var onValueDisplay: ((String, Float) -> Unit)? = null
    private var onFirstContentReady: (() -> Unit)? = null
    private var activePosition: Int = RecyclerView.NO_POSITION

    val currentList: List<MediaItem>
        get() = items

    override fun getItemCount(): Int = items.size

    fun getItem(position: Int): MediaItem = items[position]

    /**
     * Replaces the displayed list immediately without running DiffUtil over 50k+ items.
     * Single-item mutations use [removeItemAt] and [updateItemAt] for targeted notifications.
     */
    fun submitList(newItems: List<MediaItem>?, commitCallback: (() -> Unit)? = null) {
        items = when (newItems) {
            null -> ViewerMediaList.empty()
            is ViewerMediaList -> newItems.shallowCopy()
            else -> ViewerMediaList.fromItems(newItems)
        }
        if (activePosition !in 0 until items.size) {
            activePosition = RecyclerView.NO_POSITION
        }
        notifyDataSetChanged()
        commitCallback?.invoke()
    }

    internal fun expandAroundTarget(full: ViewerMediaList, targetIndex: Int) {
        check(items.size == 1 && items.pathAt(0) == full.pathAt(targetIndex))
        items = full.shallowCopy()
        activePosition = targetIndex
        if (targetIndex > 0) notifyItemRangeInserted(0, targetIndex)
        val trailing = items.size - targetIndex - 1
        if (trailing > 0) notifyItemRangeInserted(targetIndex + 1, trailing)
    }

    fun removeItemAt(position: Int) {
        if (position !in 0 until items.size) return
        items.removeAt(position)
        activePosition = when {
            activePosition == position -> RecyclerView.NO_POSITION
            activePosition > position -> activePosition - 1
            else -> activePosition
        }
        notifyItemRemoved(position)
    }

    fun updateItemAt(position: Int, updatedItem: MediaItem) {
        if (position !in 0 until items.size) return
        items.setAt(position, updatedItem)
        notifyItemChanged(position)
    }

    internal fun getActivePositionForTest(): Int = activePosition

    fun setActivePosition(position: Int) {
        val normalizedPosition = if (position in 0 until itemCount) {
            position
        } else {
            RecyclerView.NO_POSITION
        }

        if (activePosition == normalizedPosition) return

        val oldPosition = activePosition
        activePosition = normalizedPosition

        val updateTask = Runnable {
            if (oldPosition in 0 until itemCount) {
                notifyItemChanged(oldPosition, PAYLOAD_ACTIVE_STATE)
            }
            if (normalizedPosition in 0 until itemCount) {
                notifyItemChanged(normalizedPosition, PAYLOAD_ACTIVE_STATE)
            }
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post(updateTask)
    }
    
    fun setVideoDoubleClickListener(listener: () -> Unit) {
        android.util.Log.d("MediaViewerAdapter", "Video double-click listener set")
        onVideoDoubleClick = listener
    }
    
    fun setZoomChangeListener(listener: (Float) -> Unit) {
        onZoomChange = listener
    }

    fun setBrightnessChangeListener(listener: (Float) -> Unit) {
        onBrightnessChange = listener
    }

    fun setVolumeChangeListener(listener: (Float) -> Unit) {
        onVolumeChange = listener
    }

    fun setValueDisplayListener(listener: (String, Float) -> Unit) {
        onValueDisplay = listener
    }

    /**
     * One-shot callback invoked after the initially active page finishes loading its media
     * (photo or video thumbnail), used to call Activity.reportFullyDrawn() for launch timing.
     */
    fun setOnFirstContentReadyListener(listener: () -> Unit) {
        onFirstContentReady = listener
    }

    internal fun notifyFirstContentReady() {
        val listener = onFirstContentReady ?: return
        onFirstContentReady = null
        listener.invoke()
    }

    private fun firstContentReadyListener(targetView: View): RequestListener<Drawable> =
        object : RequestListener<Drawable> {
            override fun onLoadFailed(
                e: GlideException?,
                model: Any?,
                target: Target<Drawable>?,
                isFirstResource: Boolean
            ): Boolean {
                targetView.post { notifyFirstContentReady() }
                return false
            }

            override fun onResourceReady(
                resource: Drawable?,
                model: Any?,
                target: Target<Drawable>?,
                dataSource: DataSource?,
                isFirstResource: Boolean
            ): Boolean {
                targetView.post { notifyFirstContentReady() }
                return false
            }
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MediaViewHolder {
        val binding = ItemMediaViewerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return MediaViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MediaViewHolder, position: Int) {
        val mediaItem = getItem(position)

        // Selective state reset - only reset what's necessary
        holder.prepareForNewContent(mediaItem)
        
        // Bind the new content
        holder.bind(mediaItem, position == activePosition)
    }

    override fun onBindViewHolder(
        holder: MediaViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_ACTIVE_STATE)) {
            holder.setVideoActive(position == activePosition)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun onViewRecycled(holder: MediaViewHolder) {
        super.onViewRecycled(holder)
        android.util.Log.d("MediaViewerAdapter", "ViewHolder recycled - selective cleanup")
        
        // Release player if this holder has one
        holder.releasePlayer()
        
        // Clear Glide image cache for this holder
        holder.clearGlideCache()
        
        android.util.Log.d("MediaViewerAdapter", "ViewHolder selective cleanup completed")
    }
    
    override fun onViewAttachedToWindow(holder: MediaViewHolder) {
        super.onViewAttachedToWindow(holder)
        android.util.Log.d("MediaViewerAdapter", "ViewHolder attached to window")
    }
    
    override fun onViewDetachedFromWindow(holder: MediaViewHolder) {
        super.onViewDetachedFromWindow(holder)
        android.util.Log.d("MediaViewerAdapter", "ViewHolder detached from window")
        // Pause any active video when detached
        holder.onPause()
    }

    inner class MediaViewHolder(private val binding: ItemMediaViewerBinding) :
        RecyclerView.ViewHolder(binding.root) {

        var videoViewHolder: VideoViewHolder? = null
            private set

        fun bind(mediaItem: MediaItem, shouldActivateVideo: Boolean) {
            if (mediaItem.isVideo) {
                // Hide image view, show video container
                binding.photoImageView.visibility = View.GONE
                binding.videoContainer.visibility = View.VISIBLE
                
                // Load video thumbnail as fallback (skip for SMB - can't extract frames from network)
                if (!mediaItem.isRemote) {
                    val context = binding.root.context
                    if (context is android.app.Activity && !context.isDestroyed && !context.isFinishing) {
                        binding.videoThumbnail?.clearColorFilter()
                        val request = Glide.with(context)
                            .load(mediaItem.path)
                            .signature(ObjectKey("${mediaItem.path}_${mediaItem.dateModified}_${mediaItem.size}"))
                            .fitCenter()
                        if (shouldActivateVideo && onFirstContentReady != null) {
                            request.listener(firstContentReadyListener(binding.root))
                        }
                        request.into(binding.videoThumbnail)
                    }
                } else {
                    binding.videoThumbnail?.setImageResource(R.drawable.ic_play_circle)
                    binding.videoThumbnail?.setColorFilter(android.graphics.Color.WHITE, android.graphics.PorterDuff.Mode.SRC_IN)
                    if (shouldActivateVideo && onFirstContentReady != null) {
                        binding.root.post { notifyFirstContentReady() }
                    }
                }
                
                // Set up video player
                if (videoViewHolder == null) {
                    videoViewHolder = VideoViewHolder(
                        binding = binding,
                        onMediaClick = onMediaClick,
                        onPlayPauseClick = { onVideoDoubleClick?.invoke() }
                    )
                }
                videoViewHolder?.bind(mediaItem, shouldActivateVideo)
                
                // CRITICAL: Set up gesture detection for videos AFTER player is ready
                setupVideoGestures()
                
                android.util.Log.d("MediaViewerAdapter", "Video gestures setup completed for: ${mediaItem.name}")
                    
            } else {
                // Show image, hide video container
                binding.photoImageView.visibility = View.VISIBLE
                binding.videoContainer.visibility = View.GONE
                
                // Release any video player
                releasePlayer()
                
                // Load image with Glide
                val context = binding.root.context
                if (context is android.app.Activity && !context.isDestroyed && !context.isFinishing) {
                    val signature = "${mediaItem.path}_${mediaItem.dateModified}_${mediaItem.size}"
                    val scope = MediaSourceRegistry.forPath(mediaItem.path)?.imageCacheScope()
                    val request = Glide.with(context)
                        .load(mediaItem.path)
                        .signature(ObjectKey(if (scope == null) signature else "${scope}_$signature"))
                        .fitCenter()
                    if (shouldActivateVideo && onFirstContentReady != null) {
                        request.listener(firstContentReadyListener(binding.photoImageView))
                    }
                    request.into(binding.photoImageView)
                }

                // Set click listener for photos using ZoomImageView's method
                binding.photoImageView.setOnImageClickListener {
                    onMediaClick()
                }
                
                // Set zoom change listener for photos
                binding.photoImageView.setOnZoomChangeListener { zoomLevel ->
                    onZoomChange?.invoke(zoomLevel)
                }
                
                // Remove any touch listeners that might interfere
                binding.root.setOnTouchListener(null)
            }
        }

        fun setVideoActive(isActive: Boolean) {
            videoViewHolder?.setVideoActive(isActive)
        }
        
        private fun setupVideoGestures() {
            android.util.Log.d("MediaViewerAdapter", "Setting up video gestures")
            
            // Set up gesture detection for videos without interfering with ViewPager2
            // SWAPPED: Single-tap -> play/pause, Double-tap -> show/hide UI
            val gestureDetector = android.view.GestureDetector(binding.root.context, object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                    android.util.Log.d("MediaViewerAdapter", "Single tap detected on gesture detector -> toggle playback")
                    onVideoDoubleClick?.let { callback ->
                        android.util.Log.d("MediaViewerAdapter", "Invoking single-tap playback toggle")
                        callback.invoke()
                    } ?: run {
                        android.util.Log.w("MediaViewerAdapter", "Playback toggle callback is null!")
                    }
                    return true
                }
                
                override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                    android.util.Log.d("MediaViewerAdapter", "Double tap detected on gesture detector -> toggle UI")
                    onMediaClick()
                    return true
                }
            })
            
            // Set up gesture listeners on ZoomablePlayerView with configurable actions
            (binding.playerView as? org.iurl.litegallery.ZoomablePlayerView)?.let { zoomablePlayerView ->
                android.util.Log.d("MediaViewerAdapter", "Setting up ZoomablePlayerView gestures")

                // Set up gesture action listeners
                zoomablePlayerView.setOnPlayPauseListener {
                    android.util.Log.d("MediaViewerAdapter", "Play/Pause gesture triggered")
                    onVideoDoubleClick?.invoke()
                }

                zoomablePlayerView.setOnToggleUIListener {
                    android.util.Log.d("MediaViewerAdapter", "Toggle UI gesture triggered")
                    onMediaClick()
                }

                zoomablePlayerView.setOnShowUIListener {
                    android.util.Log.d("MediaViewerAdapter", "Show UI gesture triggered")
                    // Show UI if it's hidden - can reuse onMediaClick if UI is hidden
                    onMediaClick()
                }

                zoomablePlayerView.setOnHideUIListener {
                    android.util.Log.d("MediaViewerAdapter", "Hide UI gesture triggered")
                    // Hide UI if it's shown - can reuse onMediaClick if UI is shown
                    onMediaClick()
                }

                zoomablePlayerView.setOnBrightnessChangeListener { brightness ->
                    android.util.Log.d("MediaViewerAdapter", "Brightness change: $brightness")
                    onBrightnessChange?.invoke(brightness)
                }

                zoomablePlayerView.setOnVolumeChangeListener { volume ->
                    android.util.Log.d("MediaViewerAdapter", "Volume change: $volume")
                    onVolumeChange?.invoke(volume)
                }

                zoomablePlayerView.setOnValueDisplayListener { type, value ->
                    android.util.Log.d("MediaViewerAdapter", "Value display: $type = $value")
                    onValueDisplay?.invoke(type, value)
                }

                zoomablePlayerView.setOnZoomChangeListener { zoomLevel ->
                    android.util.Log.d("MediaViewerAdapter", "Zoom change detected: $zoomLevel")
                    onZoomChange?.invoke(zoomLevel)
                }
            } ?: run {
                android.util.Log.w("MediaViewerAdapter", "PlayerView is not ZoomablePlayerView!")
            }
            
            // PRIORITY 2: Add gesture detection to video thumbnail for when player isn't ready
            binding.videoThumbnail?.setOnTouchListener { _, event ->
                android.util.Log.d("MediaViewerAdapter", "Touch event on video thumbnail")
                gestureDetector.onTouchEvent(event)
                true // Consume the event for video-specific gestures
            }
            
            // PRIORITY 3: Add gesture detection to video container as fallback
            binding.videoContainer.setOnTouchListener { _, event ->
                android.util.Log.d("MediaViewerAdapter", "Touch event on video container")
                gestureDetector.onTouchEvent(event)
                false // Don't consume to allow child views to handle
            }
            
            android.util.Log.d("MediaViewerAdapter", "Video gesture setup completed")
        }

        fun releasePlayer() {
            videoViewHolder?.releasePlayer()
            videoViewHolder = null
        }

        fun onResume() {
            videoViewHolder?.onResume()
        }

        fun onPause() {
            videoViewHolder?.onPause()
        }
        
        fun getZoomImageView(): org.iurl.litegallery.ZoomImageView? {
            return binding.photoImageView as? org.iurl.litegallery.ZoomImageView
        }
        
        fun clearGlideCache() {
            val context = binding.root.context
            if (context is android.app.Activity && !context.isDestroyed && !context.isFinishing) {
                com.bumptech.glide.Glide.with(context).clear(binding.photoImageView)
            }
        }
        
        fun resetPhotoZoom() {
            getZoomImageView()?.resetZoom()
        }
        
        fun getZoomablePlayerView(): org.iurl.litegallery.ZoomablePlayerView? {
            return videoViewHolder?.getZoomablePlayerView()
        }
        
        fun prepareForNewContent(mediaItem: MediaItem) {
            android.util.Log.d("MediaViewerAdapter", "Preparing ViewHolder for new content: ${mediaItem.name}")
            
            // Only reset what's actually needed based on content type
            if (mediaItem.isVideo) {
                // Prepare for video content
                if (binding.videoContainer.visibility != View.VISIBLE) {
                    // Clear any existing image content
                    val context = binding.root.context
                    if (context is android.app.Activity && !context.isDestroyed && !context.isFinishing) {
                        com.bumptech.glide.Glide.with(context).clear(binding.photoImageView)
                    }
                    binding.photoImageView.visibility = View.GONE
                    binding.videoContainer.visibility = View.VISIBLE
                }
                
                // Reset video-specific UI elements
                binding.videoThumbnail?.visibility = View.VISIBLE
                binding.playButton?.visibility = View.VISIBLE
                
                // Only reset PlayerView zoom if it exists
                (binding.playerView as? org.iurl.litegallery.ZoomablePlayerView)?.resetZoom()
                
            } else {
                // Prepare for photo content
                if (binding.photoImageView.visibility != View.VISIBLE) {
                    // Release any existing video player only if switching from video
                    releasePlayer()
                    binding.photoImageView.visibility = View.VISIBLE
                    binding.videoContainer.visibility = View.GONE
                }
                
                // Reset photo-specific zoom
                resetPhotoZoom()
            }
        }
        
        fun forceCompleteReset() {
            android.util.Log.d("MediaViewerAdapter", "Force complete reset of ViewHolder")
            
            // Release any existing video player
            releasePlayer()
            
            // Reset all UI elements to default state
            binding.photoImageView.visibility = View.VISIBLE
            binding.videoContainer.visibility = View.GONE
            binding.videoThumbnail?.visibility = View.VISIBLE
            binding.playButton?.visibility = View.VISIBLE
            
            // Clear image from Glide
            val context = binding.root.context
            if (context is android.app.Activity && !context.isDestroyed && !context.isFinishing) {
                com.bumptech.glide.Glide.with(context).clear(binding.photoImageView)
            }
            
            // Reset zoom states
            resetPhotoZoom()
            
            // Force PlayerView reset
            binding.playerView?.let { playerView ->
                playerView.player = null
                (playerView as? org.iurl.litegallery.ZoomablePlayerView)?.resetZoom()
            }
        }
        
        fun clearAllReferences() {
            android.util.Log.d("MediaViewerAdapter", "Clearing all ViewHolder references")
            
            // Clear VideoViewHolder reference completely
            videoViewHolder?.let { vh ->
                vh.releasePlayer()
                videoViewHolder = null
            }
            
            // Clear all touch listeners that might hold references
            binding.root.setOnTouchListener(null)
            binding.photoImageView.setOnTouchListener(null)
            binding.playerView?.setOnTouchListener(null)
            binding.playButton?.setOnClickListener(null)
            
            // Clear gesture listeners
            (binding.photoImageView as? org.iurl.litegallery.ZoomImageView)?.let { zoomImageView ->
                zoomImageView.setOnImageClickListener {}
                zoomImageView.setOnZoomChangeListener {}
            }
            
            (binding.playerView as? org.iurl.litegallery.ZoomablePlayerView)?.let { zoomPlayerView ->
                zoomPlayerView.setOnPlayPauseListener {}
                zoomPlayerView.setOnToggleUIListener {}
                zoomPlayerView.setOnShowUIListener {}
                zoomPlayerView.setOnHideUIListener {}
                zoomPlayerView.setOnBrightnessChangeListener {}
                zoomPlayerView.setOnVolumeChangeListener {}
                zoomPlayerView.setOnValueDisplayListener { _, _ -> }
                zoomPlayerView.setOnZoomChangeListener {}
            }
            
            // Force clear any cached bitmaps in ImageViews
            binding.photoImageView.setImageDrawable(null)
            binding.videoThumbnail?.setImageDrawable(null)
            
            android.util.Log.d("MediaViewerAdapter", "All ViewHolder references cleared")
        }
    }

    companion object {
        private const val PAYLOAD_ACTIVE_STATE = "payload_active_state"
    }
}
