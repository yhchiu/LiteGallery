package org.iurl.litegallery

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import org.iurl.litegallery.databinding.ActivityMediaViewerBinding
import org.iurl.litegallery.theme.ThemeColorResolver
import org.iurl.litegallery.theme.ThemeVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MediaViewerActivity : AppCompatActivity() {
    
    companion object {
        const val EXTRA_MEDIA_PATH = "extra_media_path"
        const val EXTRA_FOLDER_PATH = "extra_folder_path"
        const val EXTRA_CURRENT_POSITION = "extra_current_position"
        internal const val EXTRA_TARGET_ID = "extra_target_id"
        internal const val EXTRA_TARGET_VIDEO = "extra_target_video"
        internal const val EXTRA_FOLDER_SORT = "extra_folder_sort"
        const val RESULT_MEDIA_CHANGED = "result_media_changed"
        const val RESULT_FOLDER_PATH = "result_folder_path"
        const val RESULT_DELETED_PATHS = "result_deleted_paths"
        const val RESULT_RENAMED_OLD_PATHS = "result_renamed_old_paths"
        const val RESULT_RENAMED_NEW_PATHS = "result_renamed_new_paths"
        const val RESULT_RENAMED_NEW_NAMES = "result_renamed_new_names"
        const val RESULT_RENAMED_IDS = "result_renamed_ids"
        
        // Rename history constants
        private const val RENAME_HISTORY_PREFS = "rename_history"
        private const val RENAME_PREFIXES_KEY = "prefixes_list"
        private const val RENAME_SUFFIXES_KEY = "suffixes_list"

        // Delete/Trash constants
        private const val DELETE_PREFS = "delete_prefs"
        private const val DELETE_MOVE_TO_TRASH_KEY = "delete_move_to_trash"

        // Video brightness memory preference keys
        private const val REMEMBER_VIDEO_BRIGHTNESS_KEY = "remember_video_brightness"
        private const val SAVED_VIDEO_BRIGHTNESS_KEY = "saved_video_brightness"
        private const val MIN_VIDEO_BRIGHTNESS = 0.1f
        private const val MAX_VIDEO_BRIGHTNESS = 1.0f
        private const val BRIGHTNESS_SEEK_BAR_MAX = 100
        private const val VIDEO_PROGRESS_MAX = 1000

        // Media Viewer info sheet memory preference keys
        private const val REMEMBER_MEDIA_VIEWER_INFO_SHEET_STATE_KEY = "remember_media_viewer_info_sheet_state"
        private const val SAVED_MEDIA_VIEWER_INFO_SHEET_MINIMIZED_KEY = "saved_media_viewer_info_sheet_minimized"
        private const val STATE_INFO_SHEET_MINIMIZED = "state_info_sheet_minimized"

    }
    
    private lateinit var binding: ActivityMediaViewerBinding
    private lateinit var mediaViewerAdapter: MediaViewerAdapter
    private lateinit var mediaScanner: MediaScanner
    private var isUIVisible = false
    private var mediaItems: ViewerMediaList = ViewerMediaList.empty()
    private var currentPosition = 0
    private var hasMediaCollectionChanged = false
    private val resultDeletedPaths = linkedSetOf<String>()
    private val resultRenamedOldPaths = mutableListOf<String>()
    private val resultRenamedNewPaths = mutableListOf<String>()
    private val resultRenamedNewNames = mutableListOf<String>()
    private val resultRenamedIds = mutableListOf<Long>()
    private var sourceFolderPath: String? = null
    private var hasReportedFullyDrawn = false
    private var localAccess: LocalMediaAccess? = null
    private var recheckSelection = false
    private var qrScanJob: Job? = null
    
    // Video control variables
    private var progressUpdateHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var progressUpdateRunnable: Runnable? = null
    private var isUserSeeking = false
    private var resumeAfterSeek = false
    private var isZoomed = false
    private var currentPackKey: String? = null
    private var isFrameForwardModeEnabled = false
    private var isInfoSheetMinimized = false

    // Track last swipe direction for rename auto-navigation
    private var lastSwipeDirection = 0 // -1 for left (previous), 1 for right (next), 0 for none
    private var previousPosition = 0
    private var pendingExternalFolderTargetUri: android.net.Uri? = null
    private var pendingExternalFolderTargetName: String? = null
    private var hasPromptedExternalFolderAccessForCurrentIntent = false
    private var pendingDeleteUserAction: PendingDeleteUserAction? = null

    private val openExternalFolderTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        val targetUri = pendingExternalFolderTargetUri
        val targetName = pendingExternalFolderTargetName
        pendingExternalFolderTargetUri = null
        pendingExternalFolderTargetName = null

        if (treeUri == null || targetUri == null) {
            android.widget.Toast.makeText(this, R.string.external_folder_access_cancelled, android.widget.Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }

        try {
            contentResolver.takePersistableUriPermission(
                treeUri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
            // Keep going; provider may already have a persisted grant.
        }

        applyTreeFolderContinuation(treeUri, targetUri, targetName) { success ->
            if (success) {
                ExternalFolderGrantStore.rememberTreeUriForContentUri(this, targetUri, treeUri)
            } else {
                showExternalFolderGrantRetryDialog(targetUri, targetName)
            }
        }
    }

    private val deleteUserActionLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = pendingDeleteUserAction
        pendingDeleteUserAction = null
        if (pending == null) return@registerForActivityResult

        if (result.resultCode == RESULT_OK) {
            lifecycleScope.launch {
                val requiresRetry = android.os.Build.VERSION.SDK_INT == android.os.Build.VERSION_CODES.Q
                val postActionSuccess = if (requiresRetry) {
                    withContext(Dispatchers.IO) {
                        when (pending.actionType) {
                            DeleteUserActionType.DELETE_URI -> deleteContentUriDirect(pending.uri)
                            DeleteUserActionType.TRASH_URI -> trashContentUriDirect(pending.uri)
                        }
                    }
                } else {
                    true
                }

                if (postActionSuccess) {
                    onDeleteSuccess(pending.item)
                } else {
                    android.widget.Toast.makeText(this@MediaViewerActivity, R.string.error, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            android.widget.Toast.makeText(this@MediaViewerActivity, R.string.error, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        // Apply theme pack before setting content view (FullScreen variant for the viewer)
        ThemeHelper.applyTheme(this)
        ThemeHelper.applyPackTheme(this, ThemeVariant.FullScreen)

        super.onCreate(savedInstanceState)
        ThemeHelper.captureCustomThemeGeneration(this)
        binding = ActivityMediaViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        isInfoSheetMinimized = resolveInitialInfoSheetMinimized(savedInstanceState)

        // Track current pack so onResume can detect changes from Settings/Picker
        currentPackKey = ThemeHelper.getCurrentPack(this).key
        
        setupFullScreen()
        setupViewPager()
        setupUI()
        ThemeHelper.applyRuntimeCustomColors(this)
        sourceFolderPath = intent.getStringExtra(EXTRA_FOLDER_PATH)
        val source = sourceFolderPath
        if (source != null && !MediaSourceRegistry.isManaged(source)) {
            localAccess = LocalMediaAccess.scope(this)
            LocalVolumeChanges.observe(this) { root, mounted, _ ->
                if (!mounted && (FolderMediaRepository.isSearchKey(source) || LocalVolumeChanges.contains(root, source))) {
                    binding.root.visibility = View.INVISIBLE
                    mediaViewerAdapter.setActivePosition(androidx.recyclerview.widget.RecyclerView.NO_POSITION)
                    finish()
                }
            }
        }
        loadMedia()

        // Apply initial filename max lines setting
        applyFilenameMaxLinesSetting()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_INFO_SHEET_MINIMIZED, isInfoSheetMinimized)
        super.onSaveInstanceState(outState)
    }

    override fun finish() {
        if (hasMediaCollectionChanged) {
            setResult(
                RESULT_OK,
                android.content.Intent().apply {
                    putExtra(RESULT_MEDIA_CHANGED, true)
                    sourceFolderPath?.let { putExtra(RESULT_FOLDER_PATH, it) }
                    if (resultDeletedPaths.isNotEmpty()) {
                        putStringArrayListExtra(RESULT_DELETED_PATHS, ArrayList(resultDeletedPaths))
                    }
                    if (resultRenamedOldPaths.isNotEmpty()) {
                        putStringArrayListExtra(RESULT_RENAMED_OLD_PATHS, ArrayList(resultRenamedOldPaths))
                        putStringArrayListExtra(RESULT_RENAMED_NEW_PATHS, ArrayList(resultRenamedNewPaths))
                        putStringArrayListExtra(RESULT_RENAMED_NEW_NAMES, ArrayList(resultRenamedNewNames))
                        putExtra(RESULT_RENAMED_IDS, resultRenamedIds.toLongArray())
                    }
                }
            )
        }
        super.finish()
    }
    
    override fun onResume() {
        super.onResume()
        if (localAccess != null && (localAccess != LocalMediaAccess.scope(this) || recheckSelection)) {
            binding.root.visibility = View.INVISIBLE
            mediaViewerAdapter.setActivePosition(androidx.recyclerview.widget.RecyclerView.NO_POSITION)
            FolderMediaRepository.invalidate(sourceFolderPath)
            MediaMetadataCache.clear()
            finish()
            return
        }
        // Apply theme in case it was changed in settings
        ThemeHelper.applyTheme(this)

        // Recreate if the pack changed (e.g., user picked a new pack from settings)
        val newPackKey = ThemeHelper.getCurrentPack(this).key
        if (currentPackKey != null && currentPackKey != newPackKey) {
            recreate()
            return
        }
        currentPackKey = newPackKey
        if (ThemeHelper.checkAndRecreateForCustomThemeChange(this)) return

        // Re-apply action bar customization in case user changed settings
        applyActionBarCustomization()

        // Re-apply filename max lines setting in case user changed it
        applyFilenameMaxLinesSetting()
    }
    
    override fun onPause() {
        // The system photo picker can return without onStop and keep the same grant flags.
        recheckSelection = localAccess == LocalMediaAccess.LIMITED
        if (recheckSelection) binding.root.visibility = View.INVISIBLE
        super.onPause()
        resumeAfterSeek = false
        isUserSeeking = false
        // Pause visible videos.
        pauseAllVisibleVideos()
        stopProgressUpdate()
    }

    override fun onStop() {
        super.onStop()
        mediaViewerAdapter.setActivePosition(androidx.recyclerview.widget.RecyclerView.NO_POSITION)
        // When activity is no longer visible, fully release to free resources
        releaseAllVisibleVideos()
        VideoViewHolder.releaseSharedPlayer()
        // Ensure progress updates are stopped
        stopProgressUpdate()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // User left the app (e.g., Home key) ??pause playback
        pauseAllVisibleVideos()
    }

    override fun onStart() {
        super.onStart()
        // Never prepare the old video while returning from a possible change of selection.
        if (recheckSelection || localAccess != null && localAccess != LocalMediaAccess.scope(this)) return
        mediaViewerAdapter.setActivePosition(currentPosition)
        applyRememberedBrightnessIfEnabledForVideo(currentPosition)
        // Re-initialize players if user returns to the app (remain paused)
        prepareVisibleVideosIfNeeded()
        // Resume progress updates only if UI is visible and current item is a video
        if (isUIVisible && currentPosition < mediaItems.size && mediaItems[currentPosition].isVideo) {
            startProgressUpdate()
        }
    }

    
    override fun onDestroy() {
        qrScanJob?.cancel()
        stopProgressUpdate()
        releaseAllVisibleVideos()
        VideoViewHolder.releaseSharedPlayer()
        binding.viewPager.adapter = null
        // Scrollbar callbacks can retain the destroyed Activity well beyond the last frame.
        mediaViewerAdapter.submitList(null)
        mediaItems = ViewerMediaList.empty()
        super.onDestroy()
    }
    
    override fun onLowMemory() {
        super.onLowMemory()
        releaseAllVisibleVideos()
        com.bumptech.glide.Glide.get(this).clearMemory()
    }
    
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        android.util.Log.w("MediaViewerActivity", "Memory trim requested: level $level")
        
        when (level) {
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                releaseAllVisibleVideos()
                com.bumptech.glide.Glide.get(this).clearMemory()
            }
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                pauseAllVisibleVideos()
                com.bumptech.glide.Glide.get(this).onTrimMemory(level)
            }
        }
    }
    
    private fun setupFullScreen() {
        // Use WindowInsetsController for proper insets handling with 3-button navigation
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            val controller = window.insetsController
            controller?.hide(android.view.WindowInsets.Type.statusBars())
            controller?.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        }
        
        // Handle window insets to avoid navigation bar overlap
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            binding.root.setOnApplyWindowInsetsListener { view, insets ->
                val navigationInsets = insets.getInsets(android.view.WindowInsets.Type.navigationBars())
                val statusInsets = insets.getInsets(android.view.WindowInsets.Type.statusBars())
                
                // Apply padding to bottom overlay to avoid navigation bar
                binding.bottomOverlay.setPadding(
                    binding.bottomOverlay.paddingLeft,
                    binding.bottomOverlay.paddingTop,
                    binding.bottomOverlay.paddingRight,
                    navigationInsets.bottom
                )
                
                // Apply padding to top overlay to avoid status bar
                binding.topOverlay.setPadding(
                    binding.topOverlay.paddingLeft,
                    statusInsets.top,
                    binding.topOverlay.paddingRight,
                    binding.topOverlay.paddingBottom
                )
                
                insets
            }
        } else {
            // Legacy approach for older Android versions
            @Suppress("DEPRECATION")
            binding.root.setOnApplyWindowInsetsListener { view, insets ->
                binding.bottomOverlay.setPadding(
                    binding.bottomOverlay.paddingLeft,
                    binding.bottomOverlay.paddingTop,
                    binding.bottomOverlay.paddingRight,
                    insets.systemWindowInsetBottom
                )
                
                binding.topOverlay.setPadding(
                    binding.topOverlay.paddingLeft,
                    insets.systemWindowInsetTop,
                    binding.topOverlay.paddingRight,
                    binding.topOverlay.paddingBottom
                )
                
                insets
            }
        }
    }
    
    private fun setupViewPager() {
        mediaScanner = MediaScanner(this)
        
        // Set up single tap callback that can switch between UI toggle and frame forward
        mediaViewerAdapter = MediaViewerAdapter {
            if (isFrameForwardModeEnabled && currentPosition < mediaItems.size && mediaItems[currentPosition].isVideo) {
                seekFrameForward()
            } else {
                toggleUI()
            }
        }
        
        // Set up video single-tap listener (note: method name is misleading, it's actually single-tap)
        mediaViewerAdapter.setVideoDoubleClickListener {
            if (isFrameForwardModeEnabled) {
                seekFrameForward()
            } else {
                toggleVideoPlayback()
            }
        }
        
        // Set up zoom change listener
        mediaViewerAdapter.setZoomChangeListener { zoomLevel ->
            isZoomed = zoomLevel > 1f
            setViewPagerSwipingEnabled(!isZoomed)
            updateZoomLevelDisplay(zoomLevel)
        }

        // Set up brightness change listener
        mediaViewerAdapter.setBrightnessChangeListener { brightness ->
            setBrightness(brightness)
        }

        // Set up volume change listener
        mediaViewerAdapter.setVolumeChangeListener { volume ->
            setVolume(volume)
        }

        // Set up value display listener
        mediaViewerAdapter.setValueDisplayListener { type, value ->
            showValueDisplay(type, value)
        }

        mediaViewerAdapter.setOnFirstContentReadyListener(::markViewerFullyDrawn)
        
        binding.viewPager.adapter = mediaViewerAdapter
        
        // Add page change callback to handle video transitions
        binding.viewPager.registerOnPageChangeCallback(object : androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                // Track navigation direction based on actual page transition
                val oldPosition = currentPosition
                if (position > oldPosition) {
                    lastSwipeDirection = 1 // Moving to next item
                } else if (position < oldPosition) {
                    lastSwipeDirection = -1 // Moving to previous item
                }

                if (position != oldPosition) {
                    resumeAfterSeek = false
                    isUserSeeking = false
                }
                previousPosition = oldPosition
                currentPosition = position
                mediaViewerAdapter.setActivePosition(position)
                updateFileName(position)

                // Reset progress bar when switching to a video (will be updated when player is ready)
                if (position < mediaItems.size && mediaItems[position].isVideo) {
                    resetVideoProgress()
                    applyRememberedBrightnessIfEnabledForVideo(position)
                }
            }
            
            override fun onPageScrollStateChanged(state: Int) {
                super.onPageScrollStateChanged(state)
                // Pause all videos when starting to scroll
                if (state == androidx.viewpager2.widget.ViewPager2.SCROLL_STATE_DRAGGING) {
                    pauseAllVisibleVideos()
                }
            }
        })
    }

    private fun pauseAllVisibleVideos() {
        val recyclerView = binding.viewPager.getChildAt(0) as? androidx.recyclerview.widget.RecyclerView ?: return
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            val holder = recyclerView.getChildViewHolder(child)
            val mediaHolder = holder as? MediaViewerAdapter.MediaViewHolder
            mediaHolder?.videoViewHolder?.onPause()
        }
    }

    private fun releaseAllVisibleVideos() {
        val recyclerView = binding.viewPager.getChildAt(0) as? androidx.recyclerview.widget.RecyclerView ?: return
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            val holder = recyclerView.getChildViewHolder(child)
            val mediaHolder = holder as? MediaViewerAdapter.MediaViewHolder
            mediaHolder?.videoViewHolder?.releasePlayer()
        }
    }

    private fun prepareVisibleVideosIfNeeded() {
        val recyclerView = binding.viewPager.getChildAt(0) as? androidx.recyclerview.widget.RecyclerView ?: return
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            val holder = recyclerView.getChildViewHolder(child)
            val mediaHolder = holder as? MediaViewerAdapter.MediaViewHolder
            mediaHolder?.videoViewHolder?.ensurePreparedIfNeeded()
        }
    }
    
    private fun setupUI() {
        // Initially hide UI overlays
        hideUI()
        
        // Set up action buttons
        binding.deleteButton.setOnClickListener {
            confirmAndDeleteCurrent()
        }
        
        binding.shareButton.setOnClickListener {
            shareCurrent()
        }
        
        binding.editButton.setOnClickListener {
            editCurrent()
        }
        
        binding.renameButton.setOnClickListener {
            showRenameDialog()
        }
        
        // Rotate screen orientation
        binding.rotateButton.setOnClickListener {
            toggleScreenOrientation()
        }
        
        binding.propertiesButton.setOnClickListener {
            showPropertiesDialog()
        }

        binding.scanQrButton?.setOnClickListener {
            scanQrCodeForCurrentPhoto()
        }

        binding.rotatePhotoButton?.setOnClickListener {
            rotatePhotoPreview()
        }

        binding.copyButton?.setOnClickListener {
            android.widget.Toast.makeText(this, "Copy: coming soon", android.widget.Toast.LENGTH_SHORT).show()
        }
        
        binding.moveButton?.setOnClickListener {
            android.widget.Toast.makeText(this, "Move: coming soon", android.widget.Toast.LENGTH_SHORT).show()
        }

        binding.reloadVideoButton?.setOnClickListener {
            reloadCurrentVideo()
        }

        binding.menuButton.setOnClickListener {
            showMediaViewerMenu(it)
        }
        
        // Video controls
        setupVideoControls()
        
        binding.expandControlsButton.setOnClickListener {
            toggleAdvancedControls()
        }

        binding.infoSheetHandleButton.setOnClickListener {
            setInfoSheetMinimized(!isInfoSheetMinimized)
        }

        binding.infoSheetTrailingExpandButton.setOnClickListener {
            setInfoSheetMinimized(false)
        }
        
        // Zoom button
        binding.zoomButton.setOnClickListener {
            cycleZoom()
        }

        // Build action bar per user customization
        applyActionBarCustomization()
    }

    private fun applyActionBarCustomization() {
        val prefs = getSharedPreferences(ActionBarPreferences.PREFS_NAME, MODE_PRIVATE)
        val defaultOrder = ActionBarPreferences.DEFAULT_ACTION_ORDER
        val order = ActionBarPreferences.resolveOrder(
            prefs.getString(ActionBarPreferences.KEY_ORDER, null),
            defaultOrder + listOf("share", "edit", "rotate_photo", "copy", "move")
        )
        val visible = (prefs.getString(ActionBarPreferences.KEY_VISIBLE, null)?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: defaultOrder.toSet())

        val container = binding.actionButtonsContainer
        container.removeAllViews()

        val map = mutableMapOf<String, android.view.View?>()
        map["delete"] = binding.deleteButton
        map["share"] = binding.shareButton
        map["edit"] = binding.editButton
        map["rename"] = binding.renameButton
        map["rotate_screen"] = binding.rotateButton
        map["properties"] = binding.propertiesButton
        map[ActionBarPreferences.ACTION_SCAN_QR] = binding.scanQrButton
        map["rotate_photo"] = binding.rotatePhotoButton
        map["copy"] = binding.copyButton
        map["move"] = binding.moveButton
        map["reload_video"] = binding.reloadVideoButton

        // Add in the specified order, respecting visibility
        order.forEach { key ->
            val v = map[key]
            if (v != null) {
                v.visibility = if (visible.contains(key)) android.view.View.VISIBLE else android.view.View.GONE
                if (v.visibility == android.view.View.VISIBLE) {
                    // Ensure proper layout params
                    if (v.parent != null) (v.parent as? android.view.ViewGroup)?.removeView(v)
                    container.addView(v)
                }
            }
        }
        // Include any remaining visible items not present in order
        map.forEach { (key, v) ->
            if (v != null && v.parent == null && visible.contains(key)) {
                container.addView(v)
            }
        }

        // Update reload button visibility based on current media type
        updateMediaTypeDependentUi(currentPosition)
        applyInfoSheetMinimizedState()
    }

    private fun setInfoSheetMinimized(minimized: Boolean) {
        if (isInfoSheetMinimized == minimized) return
        isInfoSheetMinimized = minimized
        saveRememberedInfoSheetMinimizedIfEnabled(minimized)
        applyInfoSheetMinimizedState()
    }

    private fun resolveInitialInfoSheetMinimized(savedInstanceState: Bundle?): Boolean {
        savedInstanceState?.let {
            return it.getBoolean(STATE_INFO_SHEET_MINIMIZED, false)
        }

        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        if (!prefs.getBoolean(REMEMBER_MEDIA_VIEWER_INFO_SHEET_STATE_KEY, false)) {
            return false
        }

        return prefs.getBoolean(SAVED_MEDIA_VIEWER_INFO_SHEET_MINIMIZED_KEY, false)
    }

    private fun saveRememberedInfoSheetMinimizedIfEnabled(minimized: Boolean) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        if (!prefs.getBoolean(REMEMBER_MEDIA_VIEWER_INFO_SHEET_STATE_KEY, false)) return

        prefs.edit().putBoolean(SAVED_MEDIA_VIEWER_INFO_SHEET_MINIMIZED_KEY, minimized).apply()
    }

    private fun applyInfoSheetMinimizedState() {
        val minimized = isInfoSheetMinimized
        binding.infoSheetHandleButton.visibility = if (minimized) View.GONE else View.VISIBLE
        binding.infoSheetTrailingExpandButton.visibility = if (minimized) View.VISIBLE else View.GONE
        binding.infoSheetDetailsContainer.visibility = if (minimized) View.GONE else View.VISIBLE
        binding.infoSheetHandleButton.setImageResource(
            R.drawable.ic_expand_more
        )
        binding.infoSheetHandleButton.contentDescription = getString(
            R.string.minimize_info_sheet
        )
        binding.infoSheetTrailingExpandButton.contentDescription = getString(R.string.expand_info_sheet)

        binding.infoSheetContent.setPadding(
            dp(20),
            dp(if (minimized) 4 else 0),
            dp(20),
            dp(if (minimized) 4 else 10)
        )

        (binding.infoSheetActionsRow.layoutParams as? android.widget.LinearLayout.LayoutParams)?.let { params ->
            params.topMargin = dp(if (minimized) 0 else 6)
            binding.infoSheetActionsRow.layoutParams = params
        }

        applyInfoSheetActionButtonMode(minimized)
    }

    private fun applyInfoSheetActionButtonMode(compact: Boolean) {
        val itemWidth = dp(if (compact) 48 else 64)
        val itemPadding = dp(if (compact) 2 else 4)
        val labelVisibility = if (compact) View.GONE else View.VISIBLE
        val containerPadding = dp(if (compact) 4 else 6)

        binding.actionButtonsContainer.setPadding(0, containerPadding, 0, containerPadding)
        for (i in 0 until binding.actionButtonsContainer.childCount) {
            val child = binding.actionButtonsContainer.getChildAt(i)
            val params = child.layoutParams.apply {
                width = itemWidth
            }
            child.layoutParams = params
            child.setPadding(itemPadding, itemPadding, itemPadding, itemPadding)
            setNestedTextViewVisibility(child, labelVisibility)
        }
    }

    private fun setNestedTextViewVisibility(view: View, visibility: Int) {
        if (view is android.widget.TextView) {
            view.visibility = visibility
            return
        }

        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                setNestedTextViewVisibility(view.getChildAt(i), visibility)
            }
        }
    }

    private fun updateMediaTypeDependentUi(position: Int = currentPosition) {
        val currentItem = mediaItems.getOrNull(position)
        val isVideo = currentItem?.isVideo == true

        // Type-specific action buttons in bottom toolbar.
        binding.reloadVideoButton?.let { button ->
            if (button.parent != null) {
                button.visibility = if (isVideo) android.view.View.VISIBLE else android.view.View.GONE
            }
        }
        binding.rotatePhotoButton?.let { button ->
            if (button.parent != null) {
                button.visibility = if (isVideo) android.view.View.GONE else android.view.View.VISIBLE
            }
        }
        binding.scanQrButton?.let { button ->
            if (button.parent != null) {
                button.visibility = if (isVideo) android.view.View.GONE else android.view.View.VISIBLE
            }
        }

        // Type-specific playback controls.
        if (isUIVisible && isVideo) {
            binding.videoProgressBar.visibility = View.VISIBLE
            binding.videoControls.visibility = View.VISIBLE
            startProgressUpdate()
        } else {
            binding.videoProgressBar.visibility = View.GONE
            binding.videoControls.visibility = View.GONE
            binding.advancedControls.visibility = View.GONE
            stopProgressUpdate()
        }
    }

    private fun getCurrentMediaItem(): MediaItem? = mediaItems.getOrNull(currentPosition)

    private fun confirmAndDeleteCurrent() {
        val item = getCurrentMediaItem() ?: return
        val supportsTrashOption = supportsTrashOption(item)
        val dialogView = layoutInflater.inflate(R.layout.dialog_delete_media, null)
        val messageTextView = dialogView.findViewById<android.widget.TextView>(R.id.deleteMessageTextView)
        val moveToTrashCheckbox = dialogView.findViewById<android.widget.CheckBox>(R.id.moveToTrashCheckBox)
        messageTextView.text = getString(R.string.delete_confirmation)
        moveToTrashCheckbox.isChecked = supportsTrashOption && shouldMoveToTrashByDefault()
        moveToTrashCheckbox.visibility = if (supportsTrashOption) View.VISIBLE else View.GONE

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(R.string.delete)
            .setView(dialogView)
            .setPositiveButton(R.string.delete, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            val positiveButton = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            val updatePositiveButtonText = {
                val textRes = if (supportsTrashOption && moveToTrashCheckbox.isChecked) {
                    R.string.move_to_trash
                } else {
                    R.string.delete_permanently
                }
                positiveButton.text = getString(textRes)
            }

            updatePositiveButtonText()

            if (supportsTrashOption) {
                moveToTrashCheckbox.setOnCheckedChangeListener { _, _ ->
                    updatePositiveButtonText()
                }
            }

            positiveButton.setOnClickListener {
                val moveToTrash = supportsTrashOption && moveToTrashCheckbox.isChecked
                if (supportsTrashOption) {
                    saveMoveToTrashPreference(moveToTrash)
                }
                performDelete(item, moveToTrash)
                dialog.dismiss()
            }
        }

        dialog.showThemed()
    }

    private fun shouldMoveToTrashByDefault(): Boolean {
        val prefs = getSharedPreferences(DELETE_PREFS, MODE_PRIVATE)
        return prefs.getBoolean(DELETE_MOVE_TO_TRASH_KEY, true)
    }

    private fun saveMoveToTrashPreference(moveToTrash: Boolean) {
        val prefs = getSharedPreferences(DELETE_PREFS, MODE_PRIVATE)
        prefs.edit().putBoolean(DELETE_MOVE_TO_TRASH_KEY, moveToTrash).apply()
    }

    private fun performDelete(item: MediaItem, moveToTrash: Boolean) {
        lifecycleScope.launch {
            val deleteResult = withContext(Dispatchers.IO) {
                try {
                    if (item.path.startsWith("content://")) {
                        val contentUri = android.net.Uri.parse(item.path)
                        if (moveToTrash) {
                            val mediaStoreUri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                                resolveMediaStoreUriForItem(item)
                            } else {
                                null
                            }
                            if (mediaStoreUri != null) {
                                trashContentUriWithFallback(mediaStoreUri)
                            } else {
                                moveContentUriToAppTrash(contentUri, item.name)
                            }
                        } else {
                            deleteContentUriWithFallback(contentUri)
                        }
                    } else {
                        val file = java.io.File(item.path)
                        if (!file.exists()) {
                            DeleteOperationResult(success = false)
                        } else {
                            val mediaUri = MediaRefResolver.resolveFile(contentResolver, item)?.uri
                            // A stale indexed selection must not fall through to deleting a replacement file.
                            if (item.id > MediaItem.NO_MEDIASTORE_ID && mediaUri == null) {
                                DeleteOperationResult(success = false)
                            } else if (moveToTrash) {
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && mediaUri != null) {
                                    trashContentUriWithFallback(mediaUri)
                                } else {
                                    moveLocalFileToAppTrash(file)
                                }
                            } else {
                                if (file.delete()) {
                                    DeleteOperationResult(success = true)
                                } else {
                                    if (mediaUri == null) {
                                        DeleteOperationResult(success = false)
                                    } else {
                                        deleteContentUriWithFallback(mediaUri)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    DeleteOperationResult(success = false, error = e)
                }
            }

            if (deleteResult.success) {
                onDeleteSuccess(item)
            } else if (deleteResult.userActionIntentSender != null && deleteResult.userActionType != null && deleteResult.userActionUri != null) {
                pendingDeleteUserAction = PendingDeleteUserAction(
                    item = item,
                    uri = deleteResult.userActionUri,
                    actionType = deleteResult.userActionType
                )
                try {
                    val request = androidx.activity.result.IntentSenderRequest.Builder(deleteResult.userActionIntentSender).build()
                    deleteUserActionLauncher.launch(request)
                } catch (e: Exception) {
                    pendingDeleteUserAction = null
                    android.util.Log.e("MediaViewerActivity", "Failed to launch delete user action: ${e.message}")
                    android.widget.Toast.makeText(this@MediaViewerActivity, R.string.error, android.widget.Toast.LENGTH_SHORT).show()
                }
            } else {
                deleteResult.error?.let { e ->
                    android.util.Log.e("MediaViewerActivity", "Delete failed: ${e.message}")
                }
                android.widget.Toast.makeText(this@MediaViewerActivity, R.string.error, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun moveLocalFileToAppTrash(file: java.io.File): DeleteOperationResult {
        val parent = file.parentFile ?: return DeleteOperationResult(success = false)
        val originalName = file.name

        for (index in 0..9999) {
            val candidateName = buildTrashedCandidateName(originalName, index)
            val candidateFile = java.io.File(parent, candidateName)
            if (candidateFile.exists()) continue
            if (!file.renameTo(candidateFile)) {
                return DeleteOperationResult(success = false)
            }
            TrashBinStore.rememberTrashedFile(
                context = applicationContext,
                trashedUri = android.net.Uri.fromFile(candidateFile),
                originalUri = android.net.Uri.fromFile(file),
                originalName = originalName,
                originalPathHint = file.absolutePath
            )
            return DeleteOperationResult(success = true)
        }

        return DeleteOperationResult(success = false)
    }

    private fun moveContentUriToAppTrash(
        sourceUri: android.net.Uri,
        displayNameHint: String?
    ): DeleteOperationResult {
        if (!android.provider.DocumentsContract.isDocumentUri(this, sourceUri)) {
            return DeleteOperationResult(success = false)
        }

        val originalName = resolveDisplayNameForUri(sourceUri)
            ?: displayNameHint?.takeIf { it.isNotBlank() }
            ?: sourceUri.lastPathSegment
            ?: return DeleteOperationResult(success = false)
        if (originalName.startsWith(TrashBinStore.TRASH_FILE_PREFIX)) {
            return DeleteOperationResult(success = false)
        }

        for (index in 0..9999) {
            val candidateName = buildTrashedCandidateName(originalName, index)
            val trashedUri = try {
                android.provider.DocumentsContract.renameDocument(contentResolver, sourceUri, candidateName)
            } catch (_: Exception) {
                null
            }
            if (trashedUri != null) {
                TrashBinStore.rememberTrashedFile(
                    context = applicationContext,
                    trashedUri = trashedUri,
                    originalUri = sourceUri,
                    originalName = originalName,
                    originalPathHint = buildOriginalPathHint(sourceUri)
                )
                return DeleteOperationResult(success = true)
            }
        }

        return DeleteOperationResult(success = false)
    }

    private fun resolveDisplayNameForUri(uri: android.net.Uri): String? {
        return try {
            contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (index < 0 || cursor.isNull(index)) null else cursor.getString(index)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildOriginalPathHint(uri: android.net.Uri): String {
        if (!android.provider.DocumentsContract.isDocumentUri(this, uri)) {
            return uri.toString()
        }
        return try {
            val documentId = android.provider.DocumentsContract.getDocumentId(uri)
            if (uri.authority == "com.android.externalstorage.documents") {
                val volume = documentId.substringBefore(':', "")
                val relativePath = documentId.substringAfter(':', "").trim('/')
                val root = if (volume.equals("primary", ignoreCase = true)) {
                    android.os.Environment.getExternalStorageDirectory().absolutePath
                } else {
                    "/storage/$volume"
                }
                if (relativePath.isBlank()) root else "$root/$relativePath"
            } else {
                uri.toString()
            }
        } catch (_: Exception) {
            uri.toString()
        }
    }

    private fun buildTrashedCandidateName(originalName: String, index: Int): String {
        return if (index == 0) {
            "${TrashBinStore.TRASH_FILE_PREFIX}$originalName"
        } else {
            "${TrashBinStore.TRASH_FILE_PREFIX}${index}-$originalName"
        }
    }

    private fun supportsTrashOption(item: MediaItem): Boolean {
        if (!item.path.startsWith("content://")) return true
        val uri = runCatching { android.net.Uri.parse(item.path) }.getOrNull() ?: return false
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
            resolveMediaStoreUriForItem(item) != null
        ) {
            return true
        }
        return android.provider.DocumentsContract.isDocumentUri(this, uri)
    }

    private fun resolveMediaStoreUriForItem(item: MediaItem): android.net.Uri? {
        if (item.path.startsWith("content://")) {
            val uri = android.net.Uri.parse(item.path)
            return if (isDirectMediaStoreUri(uri)) uri else null
        }
        return MediaRefResolver.resolveFile(contentResolver, item)?.uri
    }

    private fun isDirectMediaStoreUri(uri: android.net.Uri): Boolean {
        return uri.scheme == "content" && uri.authority == "media"
    }

    private fun onDeleteSuccess(item: MediaItem) {
        hasMediaCollectionChanged = true
        resultDeletedPaths.add(item.path)
        android.widget.Toast.makeText(this@MediaViewerActivity, R.string.success, android.widget.Toast.LENGTH_SHORT).show()
        if (!item.path.startsWith("content://")) {
            notifyMediaScanner(item.path, null)
        }
        lifecycleScope.launch {
            mediaScanner.removeIndexedMediaPath(item.path)
        }
        removeDeletedItemFromViewer(item.path)
    }

    private fun deleteContentUriWithFallback(uri: android.net.Uri): DeleteOperationResult {
        return try {
            val deleted = deleteContentUriDirect(uri)
            if (deleted) {
                DeleteOperationResult(success = true)
            } else {
                val intentSender = buildDeleteIntentSender(uri, null)
                if (intentSender != null) {
                    DeleteOperationResult(
                        success = false,
                        userActionIntentSender = intentSender,
                        userActionUri = uri,
                        userActionType = DeleteUserActionType.DELETE_URI
                    )
                } else {
                    DeleteOperationResult(success = false)
                }
            }
        } catch (securityException: SecurityException) {
            val intentSender = buildDeleteIntentSender(uri, securityException)
            if (intentSender != null) {
                DeleteOperationResult(
                    success = false,
                    userActionIntentSender = intentSender,
                    userActionUri = uri,
                    userActionType = DeleteUserActionType.DELETE_URI
                )
            } else {
                DeleteOperationResult(success = false, error = Exception(securityException))
            }
        } catch (e: Exception) {
            DeleteOperationResult(success = false, error = e)
        }
    }

    private fun trashContentUriWithFallback(uri: android.net.Uri): DeleteOperationResult {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            return DeleteOperationResult(success = false)
        }
        return try {
            val trashed = trashContentUriDirect(uri)
            if (trashed) {
                DeleteOperationResult(success = true)
            } else {
                val intentSender = buildTrashIntentSender(uri)
                if (intentSender != null) {
                    DeleteOperationResult(
                        success = false,
                        userActionIntentSender = intentSender,
                        userActionUri = uri,
                        userActionType = DeleteUserActionType.TRASH_URI
                    )
                } else {
                    DeleteOperationResult(success = false)
                }
            }
        } catch (securityException: SecurityException) {
            val intentSender = buildTrashIntentSender(uri)
            if (intentSender != null) {
                DeleteOperationResult(
                    success = false,
                    userActionIntentSender = intentSender,
                    userActionUri = uri,
                    userActionType = DeleteUserActionType.TRASH_URI
                )
            } else {
                DeleteOperationResult(success = false, error = Exception(securityException))
            }
        } catch (e: Exception) {
            DeleteOperationResult(success = false, error = e)
        }
    }

    private fun buildDeleteIntentSender(
        uri: android.net.Uri,
        securityException: SecurityException?
    ): android.content.IntentSender? {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            return try {
                android.provider.MediaStore.createDeleteRequest(contentResolver, listOf(uri)).intentSender
            } catch (_: Exception) {
                null
            }
        }
        return if (android.os.Build.VERSION.SDK_INT == android.os.Build.VERSION_CODES.Q &&
            securityException is android.app.RecoverableSecurityException
        ) {
            securityException.userAction.actionIntent.intentSender
        } else {
            null
        }
    }

    private fun buildTrashIntentSender(uri: android.net.Uri): android.content.IntentSender? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        return try {
            android.provider.MediaStore.createTrashRequest(contentResolver, listOf(uri), true).intentSender
        } catch (_: Exception) {
            null
        }
    }

    private fun deleteContentUriDirect(uri: android.net.Uri): Boolean {
        if (android.provider.DocumentsContract.isDocumentUri(this, uri) &&
            android.provider.DocumentsContract.deleteDocument(contentResolver, uri)
        ) {
            return true
        }
        return contentResolver.delete(uri, null, null) > 0
    }

    private fun trashContentUriDirect(uri: android.net.Uri): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return false
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.IS_TRASHED, 1)
        }
        return contentResolver.update(uri, values, null, null) > 0
    }

    private fun removeDeletedItemFromViewer(deletedPath: String) {
        val deletedIndex = when {
            currentPosition in mediaItems.indices && mediaItems.pathAt(currentPosition) == deletedPath ->
                currentPosition
            else -> mediaItems.indexOfPathDirect(deletedPath).takeIf { it >= 0 } ?: currentPosition
        }
        if (deletedIndex in mediaItems.indices) {
            val removed = mediaItems.removeAt(deletedIndex)
            removeFromSourceFolderCache(removed.path)
            mediaViewerAdapter.removeItemAt(deletedIndex)
        }

        if (mediaItems.isEmpty()) {
            finish()
            return
        }
        // Deletion navigation rule:
        // - Delete first item  -> stay on new first (old second)
        // - Delete last item   -> jump to new last
        // - Delete middle item -> follow last navigation direction
        //   (next/none keeps same index, previous goes to index - 1)
        val directionBeforeDelete = lastSwipeDirection
        currentPosition = when {
            deletedIndex <= 0 -> 0
            deletedIndex >= mediaItems.size -> (mediaItems.size - 1).coerceAtLeast(0)
            directionBeforeDelete < 0 -> (deletedIndex - 1).coerceAtLeast(0)
            else -> deletedIndex
        }
        previousPosition = currentPosition
        lastSwipeDirection = 0

        binding.viewPager.setCurrentItem(currentPosition, false)
        mediaViewerAdapter.setActivePosition(currentPosition)
        updateFileName(currentPosition)
    }

    private fun recordRenameResult(oldPath: String, updatedItem: MediaItem) {
        hasMediaCollectionChanged = true
        resultRenamedOldPaths.add(oldPath)
        resultRenamedNewPaths.add(updatedItem.path)
        resultRenamedNewNames.add(updatedItem.name)
        resultRenamedIds.add(updatedItem.id)
    }

    private fun shareCurrent() {
        val item = getCurrentMediaItem() ?: return
        try {
            val uri = buildSecureUriForItem(item) ?: return
            val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = item.mimeType
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                clipData = android.content.ClipData.newUri(contentResolver, "media", uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(android.content.Intent.createChooser(shareIntent, getString(R.string.share)))
        } catch (e: Exception) {
            android.util.Log.e("MediaViewerActivity", "Share failed: ${e.message}")
        }
    }

    private fun editCurrent() {
        val item = getCurrentMediaItem() ?: return
        try {
            val uri = buildSecureUriForItem(item) ?: return
            val editIntent = android.content.Intent(android.content.Intent.ACTION_EDIT).apply {
                setDataAndType(uri, item.mimeType)
                clipData = android.content.ClipData.newUri(contentResolver, "media", uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            startActivity(editIntent)
        } catch (e: Exception) {
            android.util.Log.e("MediaViewerActivity", "Edit failed: ${e.message}")
        }
    }

    private fun buildSecureUriForItem(item: MediaItem): android.net.Uri? {
        if (item.path.startsWith("content://")) {
            return android.net.Uri.parse(item.path)
        }

        val file = java.io.File(item.path)
        if (!file.exists()) return null

        return try {
            androidx.core.content.FileProvider.getUriForFile(
                this,
                "${applicationContext.packageName}.fileprovider",
                file
            )
        } catch (e: Exception) {
            android.util.Log.e("MediaViewerActivity", "Failed to build FileProvider URI: ${e.message}")
            null
        }
    }

    private fun toggleScreenOrientation() {
        val current = requestedOrientation
        requestedOrientation = if (current == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }

    private fun rotatePhotoPreview() {
        val holder = getCurrentPhotoHolder() ?: return
        val ziv = holder.getZoomImageView() ?: return
        // Apply temporary display rotation by 90 degrees
        val currentRotation = ziv.rotation
        ziv.rotation = (currentRotation + 90f) % 360f
    }

    private fun showPropertiesDialog() {
        val position = currentPosition
        val item = mediaItems.getOrNull(position) ?: return

        lifecycleScope.launch {
            val enrichedItem = try {
                mediaScanner.enrichItemWithSizeAndDimensions(item)
            } catch (_: Exception) {
                item
            }

            if (position in mediaItems.indices &&
                mediaItems.pathAt(position) == item.path &&
                mediaItems[position] != enrichedItem
            ) {
                mediaItems.setAt(position, enrichedItem)
                replaceInSourceFolderCache(item.path, enrichedItem)
            }

            showPropertiesDialogForItem(enrichedItem)
        }
    }

    private fun showPropertiesDialogForItem(item: MediaItem) {
        val file = java.io.File(item.path)
        val unknown = getString(R.string.unknown_value)

        val fileName = item.name.ifBlank { file.name.ifBlank { unknown } }
        val mimeType = item.mimeType.ifBlank { unknown }
        val sizeBytes = when {
            item.size > 0L -> item.size
            file.exists() -> file.length()
            else -> -1L
        }
        val sizeText = formatSize(sizeBytes)
        val modifiedMs = when {
            file.exists() && file.lastModified() > 0L -> file.lastModified()
            item.dateModified > 0L -> item.dateModified
            else -> -1L
        }
        val dateText = formatDateTime(modifiedMs)
        val hasResolution = item.width > 0 && item.height > 0
        val resolutionText = if (hasResolution) "${item.width} x ${item.height}" else unknown
        val showDuration = item.isVideo
        val durationText = if (item.duration > 0L) formatTime(item.duration) else unknown
        val pathText = item.path.ifBlank { unknown }

        val dialogView = layoutInflater.inflate(R.layout.dialog_media_properties, null)
        val fileNameValue = dialogView.findViewById<android.widget.TextView>(R.id.propertyFileNameValue)
        val fileTypeValue = dialogView.findViewById<android.widget.TextView>(R.id.propertyFileTypeValue)
        val fileSizeValue = dialogView.findViewById<android.widget.TextView>(R.id.propertyFileSizeValue)
        val fileDateValue = dialogView.findViewById<android.widget.TextView>(R.id.propertyFileDateValue)
        val resolutionRow = dialogView.findViewById<android.view.View>(R.id.propertyResolutionRow)
        val resolutionValue = dialogView.findViewById<android.widget.TextView>(R.id.propertyResolutionValue)
        val durationRow = dialogView.findViewById<android.view.View>(R.id.propertyDurationRow)
        val durationValue = dialogView.findViewById<android.widget.TextView>(R.id.propertyDurationValue)
        val pathValue = dialogView.findViewById<android.widget.TextView>(R.id.propertyPathValue)
        val copyPathButton = dialogView.findViewById<android.widget.Button>(R.id.propertyCopyPathButton)

        fileNameValue.text = fileName
        fileTypeValue.text = mimeType
        fileSizeValue.text = sizeText
        fileDateValue.text = dateText

        resolutionRow.visibility = if (hasResolution) View.VISIBLE else View.GONE
        resolutionValue.text = resolutionText

        durationRow.visibility = if (showDuration) View.VISIBLE else View.GONE
        durationValue.text = durationText

        pathValue.text = pathText
        copyPathButton.setOnClickListener {
            if (copyTextToClipboard(getString(R.string.file_path), pathText)) {
                android.widget.Toast.makeText(this, R.string.properties_path_copied, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        val copySummary = buildPropertiesCopyText(
            fileName = fileName,
            mimeType = mimeType,
            fileSize = sizeText,
            fileDate = dateText,
            resolution = if (hasResolution) resolutionText else null,
            duration = if (showDuration) durationText else null,
            filePath = pathText
        )

        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.properties)
            .setView(dialogView)
            .setNeutralButton(R.string.copy_all_info) { _, _ ->
                if (copyTextToClipboard(getString(R.string.properties), copySummary)) {
                    android.widget.Toast.makeText(this, R.string.properties_copied, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            .setPositiveButton(R.string.ok, null)
            .showThemed()
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 0L) return getString(R.string.unknown_value)
        return android.text.format.Formatter.formatFileSize(this, bytes)
    }

    private fun formatDateTime(timestampMs: Long): String {
        if (timestampMs <= 0L) return getString(R.string.unknown_value)
        return java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.MEDIUM,
            java.text.DateFormat.SHORT,
            java.util.Locale.getDefault()
        ).format(java.util.Date(timestampMs))
    }

    private fun copyTextToClipboard(label: String, text: String): Boolean {
        val clipboardManager = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            ?: return false
        clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        return true
    }

    private fun buildPropertiesCopyText(
        fileName: String,
        mimeType: String,
        fileSize: String,
        fileDate: String,
        resolution: String?,
        duration: String?,
        filePath: String
    ): String {
        return buildString {
            append(getString(R.string.file_name)).append(": ").append(fileName).append('\n')
            append(getString(R.string.file_type)).append(": ").append(mimeType).append('\n')
            append(getString(R.string.file_size)).append(": ").append(fileSize).append('\n')
            append(getString(R.string.file_date)).append(": ").append(fileDate).append('\n')
            resolution?.let { append(getString(R.string.resolution)).append(": ").append(it).append('\n') }
            duration?.let { append(getString(R.string.duration)).append(": ").append(it).append('\n') }
            append(getString(R.string.file_path)).append(": ").append(filePath)
        }
    }
    
    private fun loadMedia() {
        // Check if this is an external intent (ACTION_VIEW)
        if (intent.action == android.content.Intent.ACTION_VIEW) {
            handleExternalIntent()
            return
        }
        
        // Handle internal app navigation
        val mediaPath = intent.getStringExtra(EXTRA_MEDIA_PATH)
        val folderPath = intent.getStringExtra(EXTRA_FOLDER_PATH)
        currentPosition = intent.getIntExtra(EXTRA_CURRENT_POSITION, 0)
        previousPosition = currentPosition // Initialize previousPosition
        
        folderPath?.let { path ->
            val hintPosition = currentPosition
            lifecycleScope.launch {
                try {
                    val targetPath = mediaPath
                    val pending = FolderMediaRepository.takePendingViewer(path, targetPath)
                    if (pending != null) {
                        currentPosition = 0
                        previousPosition = 0
                        mediaItems = ViewerMediaList.fromSkeletons(listOf(pending.target))
                        mediaViewerAdapter.submitList(mediaItems)
                        mediaViewerAdapter.setActivePosition(0)
                        updateFileName(0)
                        applyRememberedBrightnessIfEnabledForVideo(0)
                        pending.load.join()
                        // Lifecycle cancellation can precede the source Activity's onDestroy callback.
                        if (pending.load.isCancelled && pending.recovery != null) kotlinx.coroutines.yield()
                        if (hasMediaCollectionChanged || isFinishing) return@launch
                    }
                    // Off the main thread: keep skeleton snapshots lazy (avoiding 50k MediaItem
                    // allocations) and resolve the target index before returning to the UI thread.
                    val (loadedItems, resolvedIndex) = withContext(Dispatchers.Default) {
                        val cachedSnapshot = FolderMediaRepository.get(path, targetPath)
                        val items = if (cachedSnapshot != null) {
                            ViewerMediaList.fromItems(cachedSnapshot.items)
                        } else {
                            val skeletonSnapshot = FolderMediaRepository.getCompleteSkeleton(path, targetPath)
                            if (skeletonSnapshot != null) {
                                ViewerMediaList.fromSkeletons(skeletonSnapshot.items)
                            } else if (FolderMediaRepository.isSearchKey(path)) {
                                // Only an active handoff can recover a destroyed search owner.
                                // Never scan a virtual folder or recover from an Intent alone.
                                pending?.recovery?.recover(this@MediaViewerActivity, mediaScanner)
                                    ?: return@withContext null
                            } else if (intent.hasExtra(EXTRA_TARGET_ID) && !MediaSourceRegistry.isManaged(path)) {
                                // Android can destroy the stopped grid mid-load. Read only skeletons
                                // on a miss, including after a process restart without a pending job.
                                recoverViewerFolder(
                                    this@MediaViewerActivity, mediaScanner, path,
                                    intent.getStringExtra(EXTRA_FOLDER_SORT) ?: "date_desc", localAccess,
                                    targetPath, intent.getLongExtra(EXTRA_TARGET_ID, 0L),
                                    intent.getBooleanExtra(EXTRA_TARGET_VIDEO, false)
                                ) ?: return@withContext null
                            } else {
                                val scannedItems = scanFolderMediaForViewer(path, targetPath).also { scanned ->
                                    FolderMediaRepository.put(folderPath = path, items = scanned)
                                }
                                ViewerMediaList.fromItems(scannedItems)
                            }
                        }
                        val index = if (!targetPath.isNullOrBlank()) {
                            MediaPathMatcher.indexOfPath(items, targetPath, hintIndex = hintPosition)
                        } else {
                            hintPosition
                        }
                        items to index
                    } ?: run {
                        finish()
                        return@launch
                    }

                    if (pending != null) {
                        if (hasMediaCollectionChanged || isFinishing) return@launch
                        if (resolvedIndex !in loadedItems.indices ||
                            loadedItems.pathAt(resolvedIndex) != pending.target.path ||
                            loadedItems[resolvedIndex].id != pending.target.id ||
                            loadedItems[resolvedIndex].isVideo != pending.target.isVideo) {
                            finish()
                            return@launch
                        }
                        // Insert around the bound page so the current zoom/player survives the handoff.
                        mediaItems = loadedItems
                        currentPosition = resolvedIndex
                        previousPosition = resolvedIndex
                        mediaViewerAdapter.expandAroundTarget(loadedItems, resolvedIndex)
                        binding.viewPager.setCurrentItem(resolvedIndex, false)
                        return@launch
                    }
                    mediaItems = loadedItems
                    if (resolvedIndex >= 0) {
                        currentPosition = resolvedIndex
                        previousPosition = resolvedIndex
                    }

                    mediaViewerAdapter.submitList(mediaItems) {
                        // Set active position before jumping so the initial bind knows it is active
                        // and can call reportFullyDrawn() once its image finishes loading.
                        if (currentPosition < mediaItems.size) {
                            mediaViewerAdapter.setActivePosition(currentPosition)
                            binding.viewPager.setCurrentItem(currentPosition, false)
                            updateFileName(currentPosition)
                            applyRememberedBrightnessIfEnabledForVideo(currentPosition)
                        } else {
                            mediaViewerAdapter.setActivePosition(androidx.recyclerview.widget.RecyclerView.NO_POSITION)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Do not leave the initially bound page visible after a failed reload.
                    finish()
                }
            }
        } ?: run {
            // Single media item case
            mediaPath?.let { path ->
                handleSingleMediaFile(path)
            }
        }
    }

    private suspend fun scanFolderMediaForViewer(folderPath: String, targetPath: String?): List<MediaItem> {
        MediaSourceRegistry.forPath(folderPath)?.let { source ->
            return source.scanFolder(this@MediaViewerActivity, folderPath)
        }

        var scannedItems = mediaScanner.scanMediaInFolder(
            folderPath = folderPath,
            includeDeferredMetadata = false,
            includeVideoDuration = false,
            mergeFileSystemFallback = false
        )

        val shouldFallbackToFileSystem = scannedItems.isEmpty() || (
            !targetPath.isNullOrBlank() && findMediaItemIndexByPath(scannedItems, targetPath) < 0
        )

        if (shouldFallbackToFileSystem) {
            scannedItems = mediaScanner.scanMediaInFolder(
                folderPath = folderPath,
                includeDeferredMetadata = false,
                includeVideoDuration = false,
                mergeFileSystemFallback = true
            )
        }

        return scannedItems
    }

    // The viewer changes one item at a time (delete, rename, more metadata): update just that
    // item in the folder's snapshots instead of rebuilding all of them (50k objects per change).
    private fun sourceFolderCachePath(): String? = sourceFolderPath ?: intent.getStringExtra(EXTRA_FOLDER_PATH)

    private fun removeFromSourceFolderCache(path: String) {
        FolderMediaRepository.removeItem(sourceFolderCachePath(), path)
    }

    private fun replaceInSourceFolderCache(oldPath: String, item: MediaItem) {
        FolderMediaRepository.replaceItem(sourceFolderCachePath(), oldPath, item)
    }
    
    private fun handleExternalIntent() {
        val uri = intent.data
        if (uri != null) {
            val path = getRealPathFromURI(uri)
            if (path != null && shouldScanParentFolderForExternalIntent(path)) {
                // Parent-folder scan uses path-based items. Only use it when direct
                // file-path access is actually available to avoid EACCES playback loops.
                scanParentFolder(path)
            } else {
                // Handle URI directly (single-item fallback)
                handleContentUri(uri)
            }
        }
    }

    private fun shouldScanParentFolderForExternalIntent(path: String): Boolean {
        if (!canScanParentFolderForExternalIntent()) return false
        return canAccessPathDirectly(path)
    }
    
    private fun handleSingleMediaFile(path: String) {
        val fileName = path.substringAfterLast("/")
        binding.fileNameTextView.text = fileName

        lifecycleScope.launch {
            val probe = withContext(Dispatchers.IO) {
                val file = java.io.File(path)
                Triple(getMediaDimensionsFromPath(path), file.lastModified(), file.length())
            }
            val (dimensions, lastModifiedMs, sizeBytes) = probe
            val mediaItem = MediaItem(
                id = MediaItem.NO_MEDIASTORE_ID,
                name = fileName,
                path = path,
                dateModified = if (lastModifiedMs > 0L) lastModifiedMs else System.currentTimeMillis(),
                size = sizeBytes.coerceAtLeast(0L),
                mimeType = MediaMimeTypes.fromPath(path),
                width = dimensions.first,
                height = dimensions.second
            )
            mediaItems = ViewerMediaList.fromItems(listOf(mediaItem))
            mediaViewerAdapter.submitList(mediaItems) {
                currentPosition = 0
                mediaViewerAdapter.setActivePosition(currentPosition)
                applyRememberedBrightnessIfEnabledForVideo(currentPosition)
                bindInfoSheet(mediaItem, currentPosition)
            }
        }
    }
    
    private fun handleContentUri(uri: android.net.Uri) {
        // Show loading for content URI processing
        showLoadingIndicator()
        
        lifecycleScope.launch {
            try {
                val mediaProbe = withContext(Dispatchers.IO) {
                    withTimeoutOrNull(2_000L) {
                        val name = getFileNameFromUri(uri) ?: "Unknown"
                        val mimeType = contentResolver.getType(uri) ?: "image/*"
                        val dimensions = getMediaDimensionsFromUri(uri)
                        Triple(name, mimeType, dimensions)
                    } ?: Triple(
                        "Unknown",
                        runCatching { contentResolver.getType(uri) }.getOrNull() ?: "image/*",
                        Pair(0, 0)
                    )
                }
                val fileName = mediaProbe.first
                val mimeType = mediaProbe.second
                val dimensions = mediaProbe.third

                binding.fileNameTextView.text = fileName
                val mediaItem = MediaItem(
                    id = MediaItem.NO_MEDIASTORE_ID,
                    name = fileName,
                    path = uri.toString(),
                    dateModified = System.currentTimeMillis(),
                    size = 0,
                    mimeType = mimeType,
                    width = dimensions.first,
                    height = dimensions.second
                )
                mediaItems = ViewerMediaList.fromItems(listOf(mediaItem))
                mediaViewerAdapter.submitList(mediaItems)
                currentPosition = 0
                mediaViewerAdapter.setActivePosition(currentPosition)
                binding.viewPager.post {
                    if (mediaItems.isNotEmpty()) {
                        binding.viewPager.setCurrentItem(0, false)
                    }
                }
                applyRememberedBrightnessIfEnabledForVideo(currentPosition)
                bindInfoSheet(mediaItem, currentPosition)
                hideLoadingIndicator()
                maybeTryContinueExternalFolderBrowsing(uri, fileName)
            } catch (e: Exception) {
                // Hide loading on error
                hideLoadingIndicator()
            }
        }
    }

    private fun maybeTryContinueExternalFolderBrowsing(uri: android.net.Uri, targetName: String?) {
        if (intent.action != android.content.Intent.ACTION_VIEW) return

        val persistedTreeUri = ExternalFolderGrantStore.findTreeUriForContentUri(this, uri)
        if (persistedTreeUri != null) {
            applyTreeFolderContinuation(persistedTreeUri, uri, targetName) { success ->
                if (!success) {
                    android.widget.Toast.makeText(
                        this,
                        R.string.external_folder_access_failed,
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
            return
        }

        if (hasPromptedExternalFolderAccessForCurrentIntent) return
        if (!shouldShowExternalFolderAccessPrompt()) {
            hasPromptedExternalFolderAccessForCurrentIntent = true
            showExternalFolderAccessCancelledToast()
            return
        }
        hasPromptedExternalFolderAccessForCurrentIntent = true
        promptExternalFolderAccess(uri, targetName)
    }

    private fun promptExternalFolderAccess(uri: android.net.Uri, targetName: String?) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_external_folder_access, null)
        val messageTextView = dialogView.findViewById<android.widget.TextView>(R.id.externalFolderAccessMessageTextView)
        val pathLabelTextView = dialogView.findViewById<android.widget.TextView>(R.id.externalFolderAccessPathLabelTextView)
        val pathTextView = dialogView.findViewById<android.widget.TextView>(R.id.externalFolderAccessPathTextView)
        val dontShowAgainCheckBox = dialogView.findViewById<android.widget.CheckBox>(R.id.externalFolderAccessDontShowAgainCheckBox)
        val targetFolderPathInfo = resolveExpectedFolderPathInfo(uri, targetName)
        messageTextView.text = buildString {
            append(getString(R.string.external_folder_access_message))
            append("\n\n")
            append(getString(R.string.external_folder_access_if_not_opened_hint))
        }
        pathLabelTextView.text = getString(R.string.external_folder_access_target_folder_label)
        pathTextView.text = targetFolderPathInfo.displayPath

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(R.string.external_folder_access_title)
            .setView(dialogView)
            .setPositiveButton(R.string.grant_folder_access) { _, _ ->
                saveShouldShowExternalFolderAccessPrompt(!dontShowAgainCheckBox.isChecked)
                pendingExternalFolderTargetUri = uri
                pendingExternalFolderTargetName = targetName
                android.widget.Toast.makeText(
                    this,
                    getString(R.string.external_folder_access_select_folder_hint, targetFolderPathInfo.displayPath),
                    android.widget.Toast.LENGTH_LONG
                ).show()
                openExternalFolderTreeLauncher.launch(resolveInitialUriForOpenDocumentTree(uri))
            }
            .setNeutralButton(R.string.copy_path, null)
            .setNegativeButton(R.string.cancel) { _, _ ->
                saveShouldShowExternalFolderAccessPrompt(!dontShowAgainCheckBox.isChecked)
                showExternalFolderAccessCancelledToast()
            }
            .create()

        dialog.setOnShowListener {
            val copyButton = dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL)
            copyButton?.setOnClickListener {
                val copied = copyTextToClipboard(getString(R.string.file_path), targetFolderPathInfo.rawPath)
                val message = if (copied) {
                    R.string.properties_path_copied
                } else {
                    R.string.error
                }
                android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        dialog.showThemed()
    }

    private data class ExpectedFolderPathInfo(
        val rawPath: String,
        val displayPath: String
    )

    private fun resolveExpectedFolderPathInfo(
        targetUri: android.net.Uri,
        targetName: String?
    ): ExpectedFolderPathInfo {
        val rawPath = resolveExpectedFolderPath(targetUri, targetName)
            ?: getString(R.string.unknown_value)
        return ExpectedFolderPathInfo(
            rawPath = rawPath,
            displayPath = formatFolderPathForUser(rawPath)
        )
    }

    private fun formatFolderPathForUser(rawPath: String): String {
        val unknown = getString(R.string.unknown_value)
        if (rawPath.isBlank() || rawPath == unknown) return unknown

        val normalized = rawPath.replace('\\', '/').trimEnd('/')
        val internalPrefixes = listOf("/storage/emulated/0", "/storage/self/primary")
        internalPrefixes.forEach { prefix ->
            if (normalized == prefix) {
                return getString(R.string.storage_internal_label)
            }
            if (normalized.startsWith("$prefix/")) {
                val suffix = normalized.removePrefix(prefix).trimStart('/')
                return if (suffix.isBlank()) {
                    getString(R.string.storage_internal_label)
                } else {
                    "${getString(R.string.storage_internal_label)}/$suffix"
                }
            }
        }

        if (normalized.startsWith("/storage/")) {
            val segments = normalized.removePrefix("/storage/").split('/', limit = 2)
            if (segments.isNotEmpty()) {
                val volumeId = segments[0]
                if (volumeId.isNotBlank() && volumeId != "emulated" && volumeId != "self") {
                    val rootLabel = getString(R.string.storage_external_label_format, volumeId)
                    val suffix = if (segments.size > 1) segments[1] else ""
                    return if (suffix.isBlank()) rootLabel else "$rootLabel/$suffix"
                }
            }
        }

        return rawPath
    }

    private fun resolveExpectedFolderPath(
        targetUri: android.net.Uri,
        targetName: String?
    ): String? {
        if (targetUri.scheme == "file") {
            return targetUri.path?.let { java.io.File(it).parent }
        }

        getRealPathFromURI(targetUri)?.let { absolutePath ->
            return java.io.File(absolutePath).parent
        }

        if (android.provider.DocumentsContract.isDocumentUri(this, targetUri)) {
            val authority = targetUri.authority
            val documentId = try {
                android.provider.DocumentsContract.getDocumentId(targetUri)
            } catch (_: Exception) {
                null
            }
            if (authority == "com.android.externalstorage.documents" && !documentId.isNullOrBlank()) {
                val parentDocumentId = documentId.substringBeforeLast('/', documentId)
                val volume = parentDocumentId.substringBefore(':', "")
                val relativePath = parentDocumentId.substringAfter(':', "").trim('/')
                if (volume.equals("primary", ignoreCase = true)) {
                    val root = android.os.Environment.getExternalStorageDirectory()?.absolutePath
                    if (!root.isNullOrBlank()) {
                        return if (relativePath.isBlank()) root else "$root/$relativePath"
                    }
                } else if (volume.isNotBlank()) {
                    return if (relativePath.isBlank()) "/storage/$volume" else "/storage/$volume/$relativePath"
                }
            }
        }

        if (!targetName.isNullOrBlank()) {
            val uriString = targetUri.toString()
            val marker = "/$targetName"
            if (uriString.contains(marker)) {
                return uriString.substringBeforeLast(marker)
            }
        }

        return null
    }

    private fun resolveInitialUriForOpenDocumentTree(targetUri: android.net.Uri): android.net.Uri? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return null

        if (android.provider.DocumentsContract.isTreeUri(targetUri)) {
            return targetUri
        }

        if (android.provider.DocumentsContract.isDocumentUri(this, targetUri)) {
            val authority = targetUri.authority ?: return targetUri
            val documentId = try {
                android.provider.DocumentsContract.getDocumentId(targetUri)
            } catch (_: Exception) {
                return targetUri
            }
            if (documentId.isBlank()) return targetUri

            val parentDocumentId = deriveParentDocumentIdForInitialTreeUri(authority, documentId)
            if (parentDocumentId.isNullOrBlank()) return targetUri

            // ACTION_OPEN_DOCUMENT_TREE behaves more consistently when initial URI is tree-form.
            return try {
                android.provider.DocumentsContract.buildTreeDocumentUri(authority, parentDocumentId)
            } catch (_: Exception) {
                targetUri
            }
        }

        val realPath = getRealPathFromURI(targetUri) ?: return null
        return buildExternalStorageTreeUriFromPath(realPath)
    }

    private fun deriveParentDocumentIdForInitialTreeUri(
        authority: String,
        documentId: String
    ): String? {
        if (documentId.contains('/')) {
            return documentId.substringBeforeLast('/').ifBlank { null }
        }

        if (authority == "com.android.externalstorage.documents") {
            val volume = documentId.substringBefore(':', "")
            if (volume.isBlank()) return null
            return "$volume:"
        }

        return null
    }

    private fun buildExternalStorageTreeUriFromPath(path: String): android.net.Uri? {
        val normalizedPath = path.replace('\\', '/')
        val parentPath = java.io.File(path).parent?.replace('\\', '/') ?: return null

        val primaryRoot = android.os.Environment.getExternalStorageDirectory()?.absolutePath
            ?.replace('\\', '/')
            ?.trimEnd('/')
            ?: return null

        if (parentPath.startsWith("$primaryRoot/") || parentPath == primaryRoot) {
            val relativeParent = parentPath.removePrefix(primaryRoot).trimStart('/')
            val documentId = if (relativeParent.isBlank()) "primary:" else "primary:$relativeParent"
            return android.provider.DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents",
                documentId
            )
        }

        if (!normalizedPath.startsWith("/storage/")) return null
        val pathSegments = parentPath.trim('/').split('/')
        if (pathSegments.size < 2 || pathSegments[0] != "storage") return null
        val volume = pathSegments[1]
        val relativeParent = pathSegments.drop(2).joinToString("/")
        val documentId = if (relativeParent.isBlank()) "$volume:" else "$volume:$relativeParent"

        return try {
            android.provider.DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents",
                documentId
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun showExternalFolderGrantRetryDialog(
        targetUri: android.net.Uri,
        targetName: String?
    ) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_external_folder_access, null)
        val messageTextView = dialogView.findViewById<android.widget.TextView>(R.id.externalFolderAccessMessageTextView)
        val pathLabelTextView = dialogView.findViewById<android.widget.TextView>(R.id.externalFolderAccessPathLabelTextView)
        val pathTextView = dialogView.findViewById<android.widget.TextView>(R.id.externalFolderAccessPathTextView)
        val dontShowAgainCheckBox = dialogView.findViewById<android.widget.CheckBox>(R.id.externalFolderAccessDontShowAgainCheckBox)

        val targetFolderPathInfo = resolveExpectedFolderPathInfo(targetUri, targetName)
        messageTextView.text = buildString {
            append(getString(R.string.external_folder_access_failed))
            append("\n\n")
            append(getString(R.string.external_folder_access_if_not_opened_hint))
        }
        pathLabelTextView.text = getString(R.string.external_folder_access_target_folder_label)
        pathTextView.text = targetFolderPathInfo.displayPath
        dontShowAgainCheckBox.visibility = android.view.View.GONE

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(R.string.external_folder_access_title)
            .setView(dialogView)
            .setPositiveButton(R.string.retry) { _, _ ->
                pendingExternalFolderTargetUri = targetUri
                pendingExternalFolderTargetName = targetName
                android.widget.Toast.makeText(
                    this,
                    getString(R.string.external_folder_access_select_folder_hint, targetFolderPathInfo.displayPath),
                    android.widget.Toast.LENGTH_LONG
                ).show()
                openExternalFolderTreeLauncher.launch(resolveInitialUriForOpenDocumentTree(targetUri))
            }
            .setNeutralButton(R.string.copy_path, null)
            .setNegativeButton(R.string.cancel) { _, _ ->
                showExternalFolderAccessCancelledToast()
            }
            .create()

        dialog.setOnShowListener {
            val copyButton = dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL)
            copyButton?.setOnClickListener {
                val copied = copyTextToClipboard(getString(R.string.file_path), targetFolderPathInfo.rawPath)
                val messageRes = if (copied) R.string.properties_path_copied else R.string.error
                android.widget.Toast.makeText(this, messageRes, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        dialog.showThemed()
    }

    private fun showExternalFolderAccessCancelledToast() {
        val shouldShowSettingsHint = !shouldShowExternalFolderAccessPrompt() && isFullStorageAccessUnavailableForExternalHint()
        val messageResId = if (shouldShowSettingsHint) {
            R.string.external_folder_access_cancelled_with_settings_hint
        } else {
            R.string.external_folder_access_cancelled
        }
        val duration = if (shouldShowSettingsHint) {
            android.widget.Toast.LENGTH_LONG
        } else {
            android.widget.Toast.LENGTH_SHORT
        }
        android.widget.Toast.makeText(
            this,
            messageResId,
            duration
        ).show()
    }

    private fun isFullStorageAccessUnavailableForExternalHint(): Boolean {
        return android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
            !canUseAdvancedAllFilesAccess()
    }

    private fun shouldShowExternalFolderAccessPrompt(): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        return prefs.getBoolean(StorageAccessPreferences.KEY_EXTERNAL_FOLDER_ACCESS_PROMPT_ENABLED, true)
    }

    private fun saveShouldShowExternalFolderAccessPrompt(shouldShow: Boolean) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        prefs.edit().putBoolean(StorageAccessPreferences.KEY_EXTERNAL_FOLDER_ACCESS_PROMPT_ENABLED, shouldShow).apply()
    }

    private fun applyTreeFolderContinuation(
        treeUri: android.net.Uri,
        targetUri: android.net.Uri,
        targetName: String?,
        onCompleted: ((Boolean) -> Unit)? = null
    ) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                scanMediaItemsFromTree(treeUri, targetUri, targetName)
            }

            if (result.items.size <= 1 || result.targetIndex !in result.items.indices) {
                onCompleted?.invoke(false)
                return@launch
            }

            mediaItems = ViewerMediaList.fromItems(result.items)
            mediaViewerAdapter.submitList(mediaItems) {
                binding.viewPager.setCurrentItem(result.targetIndex, false)
                currentPosition = result.targetIndex
                previousPosition = currentPosition
                mediaViewerAdapter.setActivePosition(currentPosition)
                updateFileName(currentPosition)
                applyRememberedBrightnessIfEnabledForVideo(currentPosition)
                onCompleted?.invoke(true)
            }
        }
    }

    private data class TreeScanResult(
        val items: List<MediaItem>,
        val targetIndex: Int
    )

    private fun scanMediaItemsFromTree(
        treeUri: android.net.Uri,
        targetUri: android.net.Uri,
        targetName: String?
    ): TreeScanResult {
        val parentDocumentId = runCatching {
            android.provider.DocumentsContract.getTreeDocumentId(treeUri)
        }.getOrNull() ?: return TreeScanResult(emptyList(), -1)
        val childrenUri = runCatching {
            android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        }.getOrNull() ?: return TreeScanResult(emptyList(), -1)

        // Query the children in one round trip instead of wrapping every child in a
        // DocumentFile (which issues a separate provider call per file).
        val projection = arrayOf(
            android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
            android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            android.provider.DocumentsContract.Document.COLUMN_SIZE
        )

        val collected = ArrayList<MediaItem>()
        try {
            contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idColumn = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameColumn = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeColumn = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE)
                val modifiedColumn = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val sizeColumn = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_SIZE)
                if (idColumn < 0) return@use

                while (cursor.moveToNext()) {
                    val documentId = cursor.getString(idColumn) ?: continue
                    val displayName = if (nameColumn >= 0) cursor.getString(nameColumn) else null
                    val mimeType = if (mimeColumn >= 0) cursor.getString(mimeColumn) else null
                    if (mimeType == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) continue
                    if (!isLikelyMediaDocument(displayName, mimeType)) continue

                    val documentUri = android.provider.DocumentsContract
                        .buildDocumentUriUsingTree(treeUri, documentId)
                    val resolvedName = displayName ?: getString(R.string.unknown_value)
                    val resolvedMime = mimeType?.takeIf { it.isNotBlank() }
                        ?: MediaMimeTypes.fromPath(resolvedName)
                    collected.add(
                        MediaItem(
                            id = MediaItem.NO_MEDIASTORE_ID,
                            name = resolvedName,
                            path = documentUri.toString(),
                            dateModified = if (modifiedColumn >= 0) {
                                cursor.getLong(modifiedColumn).coerceAtLeast(0L)
                            } else 0L,
                            size = if (sizeColumn >= 0) cursor.getLong(sizeColumn).coerceAtLeast(0L) else 0L,
                            mimeType = resolvedMime,
                            width = 0,
                            height = 0
                        )
                    )
                }
            }
        } catch (_: Exception) {
            return TreeScanResult(emptyList(), -1)
        }

        if (collected.isEmpty()) return TreeScanResult(emptyList(), -1)

        val items = collected.sortedByDescending { it.dateModified }

        val targetPath = targetUri.toString()
        val targetIndexByUri = items.indexOfFirst { it.path == targetPath }
        if (targetIndexByUri >= 0) {
            return TreeScanResult(items, targetIndexByUri)
        }

        val normalizedTargetName = targetName?.trim()?.lowercase()
        if (!normalizedTargetName.isNullOrBlank()) {
            val targetIndexByName = items.indexOfFirst { it.name.trim().lowercase() == normalizedTargetName }
            if (targetIndexByName >= 0) {
                return TreeScanResult(items, targetIndexByName)
            }
        }

        return TreeScanResult(items, -1)
    }

    private fun isLikelyMediaDocument(displayName: String?, mimeType: String?): Boolean {
        if (mimeType != null && (mimeType.startsWith("image/") || mimeType.startsWith("video/"))) return true

        val extension = displayName?.substringAfterLast('.', missingDelimiterValue = "")?.lowercase()
        return extension in setOf(
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif",
            "mp4", "avi", "mov", "mkv", "3gp", "webm", "m4v", "flv"
        )
    }
    
    private fun scanParentFolder(filePath: String) {
        val parentPath = java.io.File(filePath).parent
        parentPath?.let { path ->
            // Show loading indicator
            showLoadingIndicator()
            
            lifecycleScope.launch {
                try {
                    var allItems = mediaScanner.scanMediaInFolder(
                        folderPath = path,
                        includeDeferredMetadata = false,
                        includeVideoDuration = false,
                        mergeFileSystemFallback = false
                    )
                    var currentIndex = findMediaItemIndexByPath(allItems, filePath)

                    // Fallback only when target file is not found in lightweight MediaStore results.
                    if (currentIndex < 0) {
                        allItems = mediaScanner.scanMediaInFolder(
                            folderPath = path,
                            includeDeferredMetadata = false,
                            includeVideoDuration = false,
                            mergeFileSystemFallback = true
                        )
                        currentIndex = findMediaItemIndexByPath(allItems, filePath)
                    }

                    if (allItems.isNotEmpty() && currentIndex >= 0) {
                        mediaItems = ViewerMediaList.fromItems(allItems)
                        mediaViewerAdapter.submitList(mediaItems) {
                            binding.viewPager.setCurrentItem(currentIndex, false)
                            currentPosition = currentIndex
                            previousPosition = currentPosition
                            mediaViewerAdapter.setActivePosition(currentPosition)
                            updateFileName(currentIndex)
                            applyRememberedBrightnessIfEnabledForVideo(currentPosition)
                            // Hide loading indicator after content is ready
                            hideLoadingIndicator()
                        }
                    } else {
                        // Fallback to single file if folder scan returns no items
                        hideLoadingIndicator()
                        handleSingleMediaFile(filePath)
                    }
                } catch (e: Exception) {
                    // Fallback to single file if folder scan fails
                    hideLoadingIndicator()
                    handleSingleMediaFile(filePath)
                }
            }
        } ?: run {
            // Fallback to single file if no parent path
            handleSingleMediaFile(filePath)
        }
    }

    // Runs on the main thread: canonicalizes only the items with the target's file name.
    private fun findMediaItemIndexByPath(items: List<MediaItem>, targetPath: String): Int =
        MediaPathMatcher.indexOfPath(items, targetPath)

    private fun markViewerFullyDrawn() {
        if (hasReportedFullyDrawn || isFinishing || isDestroyed) return
        hasReportedFullyDrawn = true
        if (BuildConfig.DEBUG) android.util.Log.i("IndexPerf", "viewerReadyAt=${android.os.SystemClock.elapsedRealtime()}")
        runCatching { reportFullyDrawn() }
    }
    
    private fun showLoadingIndicator() {
        binding.loadingContainer.visibility = View.VISIBLE
        binding.viewPager.visibility = View.GONE
        // Also hide UI overlays during loading
        binding.topOverlay.visibility = View.GONE
        binding.bottomOverlay.visibility = View.GONE
    }
    
    private fun hideLoadingIndicator() {
        binding.loadingContainer.visibility = View.GONE
        binding.viewPager.visibility = View.VISIBLE
    }
    
    private fun getRealPathFromURI(uri: android.net.Uri): String? {
        return MediaUriPathResolver.resolveRealPath(uri) {
            val projection = arrayOf(android.provider.MediaStore.MediaColumns.DATA)
            contentResolver.query(uri, projection, null, null, null)
        }
    }

    private fun canScanParentFolderForExternalIntent(): Boolean {
        val sdkInt = android.os.Build.VERSION.SDK_INT
        return if (sdkInt >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val hasImagePermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_MEDIA_IMAGES
            ) == PackageManager.PERMISSION_GRANTED
            val hasVideoPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_MEDIA_VIDEO
            ) == PackageManager.PERMISSION_GRANTED
            (hasImagePermission && hasVideoPermission) || canUseAdvancedAllFilesAccess()
        } else if (sdkInt >= android.os.Build.VERSION_CODES.R) {
            val hasReadStoragePermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            hasReadStoragePermission || canUseAdvancedAllFilesAccess()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun canUseAdvancedAllFilesAccess(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return false
        return android.os.Environment.isExternalStorageManager()
    }

    private fun canAccessPathDirectly(path: String): Boolean {
        if (path.isBlank()) return false
        return try {
            val file = java.io.File(path)
            file.exists() && file.canRead()
        } catch (_: Exception) {
            false
        }
    }
    
    private fun getFileNameFromUri(uri: android.net.Uri): String? {
        val cursor = contentResolver.query(uri, null, null, null, null)
        return cursor?.use {
            if (it.moveToFirst()) {
                val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) it.getString(nameIndex) else null
            } else null
        }
    }
    
    private fun updateFileName(position: Int) {
        if (position < mediaItems.size) {
            val item = mediaItems[position]
            binding.fileNameTextView.text = item.name

            // Apply filename max lines setting
            applyFilenameMaxLinesSetting()

            // Reset zoom level display when switching media
            updateZoomLevelDisplay(1f)
            isZoomed = false
            setViewPagerSwipingEnabled(true)

            // Mirror filename + meta into the V3 info sheet (Phase 3).
            bindInfoSheet(item, position)
        }

        updateMediaTypeDependentUi(position)
    }

    private fun bindInfoSheet(item: MediaItem, position: Int) {
        binding.sheetFileName.text = item.name

        binding.sheetFileDate.text = if (item.dateModified > 0L) {
            android.text.format.DateUtils.formatDateTime(
                this,
                item.dateModified,
                android.text.format.DateUtils.FORMAT_SHOW_DATE or
                    android.text.format.DateUtils.FORMAT_SHOW_TIME or
                    android.text.format.DateUtils.FORMAT_SHOW_YEAR or
                    android.text.format.DateUtils.FORMAT_ABBREV_MONTH
            )
        } else {
            ""
        }
        binding.sheetFileDate.visibility =
            if (binding.sheetFileDate.text.isNullOrEmpty()) View.GONE else View.VISIBLE

        if (mediaItems.size > 1) {
            binding.sheetPositionChip.text =
                getString(R.string.viewer_position_format, position + 1, mediaItems.size)
            binding.sheetPositionChip.visibility = View.VISIBLE
        } else {
            binding.sheetPositionChip.visibility = View.GONE
        }

        rebuildExifChips(item)
        applyInfoSheetMinimizedState()
    }

    private fun rebuildExifChips(item: MediaItem) {
        val container = binding.sheetExifChips
        container.removeAllViews()

        val labels = mutableListOf<String>()
        if (item.width > 0 && item.height > 0) {
            labels.add("${item.width}×${item.height}")
        }
        if (item.size > 0L) {
            labels.add(android.text.format.Formatter.formatShortFileSize(this, item.size))
        }
        if (item.isVideo && item.duration > 0L) {
            labels.add(item.getFormattedDuration())
        }

        if (labels.isEmpty()) {
            binding.sheetExifChipsScroll.visibility = View.GONE
            return
        }

        val density = resources.displayMetrics.density
        val padH = (10 * density).toInt()
        val padV = (5 * density).toInt()
        val gap = (6 * density).toInt()
        val onSurface = resolveThemeColor(android.R.attr.textColorPrimary)

        labels.forEachIndexed { i, label ->
            val chip = android.widget.TextView(this).apply {
                text = label
                setBackgroundResource(R.drawable.bg_chip_pill)
                setPadding(padH, padV, padH, padV)
                setTextColor(onSurface)
                textSize = 11f
            }
            val lp = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (i < labels.size - 1) lp.marginEnd = gap
            container.addView(chip, lp)
        }
        binding.sheetExifChipsScroll.visibility = View.VISIBLE
    }

    private fun resolveThemeColor(attr: Int): Int {
        return ThemeColorResolver.resolveColor(this, attr)
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density + 0.5f).toInt()
    }

    private fun applyFilenameMaxLinesSetting() {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        val maxLines = prefs.getString("filename_max_lines", "1")?.toIntOrNull() ?: 1

        if (maxLines == 0) {
            // Unlimited lines
            binding.fileNameTextView.maxLines = Integer.MAX_VALUE
            binding.fileNameTextView.ellipsize = null
        } else {
            binding.fileNameTextView.maxLines = maxLines
            binding.fileNameTextView.ellipsize = android.text.TextUtils.TruncateAt.END
        }
    }
    
    private fun toggleUI() {
        if (isUIVisible) {
            hideUI()
        } else {
            showUI()
        }
    }
    
    private fun showUI() {
        isUIVisible = true
        binding.topOverlay.visibility = View.VISIBLE
        binding.bottomOverlay.visibility = View.VISIBLE
        updateMediaTypeDependentUi(currentPosition)
        
        // Initialize zoom level display
        updateZoomLevelDisplay(1f)
        
        // Show system UI temporarily with proper insets handling
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val controller = window.insetsController
            controller?.show(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )
        }
    }
    
    private fun hideUI() {
        isUIVisible = false
        binding.topOverlay.visibility = View.GONE
        binding.bottomOverlay.visibility = View.GONE
        binding.videoProgressBar.visibility = View.GONE
        binding.videoControls.visibility = View.GONE
        
        // Stop progress updates when UI is hidden
        stopProgressUpdate()
        
        // Hide system UI with proper insets handling
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val controller = window.insetsController
            controller?.hide(android.view.WindowInsets.Type.statusBars())
            // Keep navigation bars visible to prevent overlap with 3-button navigation
            controller?.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        }
    }
    
    private fun toggleAdvancedControls() {
        val isVisible = binding.advancedControls.visibility == View.VISIBLE
        if (!isVisible) {
            updateBrightnessSeekBar(getCurrentBrightness())
        }
        binding.advancedControls.visibility = if (isVisible) View.GONE else View.VISIBLE
    }
    
    private fun cycleZoom() {
        android.util.Log.d("MediaViewerActivity", "cycleZoom called for position: $currentPosition")
        val currentItem = mediaViewerAdapter.currentList.getOrNull(currentPosition) ?: return
        
        if (currentItem.isVideo) {
            // Prefer the visible ViewHolder at currentPosition
            android.util.Log.d("MediaViewerActivity", "Cycling zoom for video")
            val recyclerView = binding.viewPager.getChildAt(0) as? androidx.recyclerview.widget.RecyclerView
            val mediaViewHolder = recyclerView?.findViewHolderForAdapterPosition(currentPosition) as? MediaViewerAdapter.MediaViewHolder
            val visibleZoomable = mediaViewHolder?.getZoomablePlayerView()
            android.util.Log.d("MediaViewerActivity", "Visible holder: ${mediaViewHolder != null}, Zoomable: ${visibleZoomable != null}")
            if (visibleZoomable != null) {
                visibleZoomable.cycleZoom()
                android.util.Log.d("MediaViewerActivity", "Video zoom cycled on visible holder")
                return
            }

            android.util.Log.e("MediaViewerActivity", "Failed to find ZoomablePlayerView for current video")
            
        } else {
            // Handle photo zoom
            android.util.Log.d("MediaViewerActivity", "Cycling zoom for photo")
            val currentViewHolder = getCurrentPhotoHolder()
            val zoomImageView = currentViewHolder?.getZoomImageView()
            android.util.Log.d("MediaViewerActivity", "Photo holder: ${currentViewHolder != null}, ZoomImageView: ${zoomImageView != null}")
            zoomImageView?.cycleZoom()
        }
    }
    
    private fun getCurrentPhotoHolder(): MediaViewerAdapter.MediaViewHolder? {
        val recyclerView = binding.viewPager.getChildAt(0) as? androidx.recyclerview.widget.RecyclerView
        return recyclerView?.findViewHolderForAdapterPosition(currentPosition) as? MediaViewerAdapter.MediaViewHolder
    }
    
    private fun setViewPagerSwipingEnabled(enabled: Boolean) {
        binding.viewPager.isUserInputEnabled = enabled
    }
    
    private fun updateZoomLevelDisplay(zoomLevel: Float) {
        val displayText = if (zoomLevel == zoomLevel.toInt().toFloat()) {
            "${zoomLevel.toInt()}x"
        } else {
            String.format("%.1fx", zoomLevel)
        }
        binding.zoomLevelText.text = displayText
    }
    
    private fun beginSeek() {
        getCurrentVideoHolder()?.onSeekStarted()
        isUserSeeking = true
        // Stop rendering the old position during a remote drag. Commit one
        // network seek on release and preserve the user's previous pause state.
        val player = getCurrentSeekablePlayer()
        resumeAfterSeek = player?.playWhenReady == true && getCurrentMediaItem()?.isRemote == true
        if (resumeAfterSeek) player?.pause()
    }

    private fun finishSeek(progress: Int?) {
        if (!isUserSeeking) return
        isUserSeeking = false
        if (progress != null) seekToProgress(progress) else updateVideoProgress()
        if (resumeAfterSeek) getCurrentSeekablePlayer()?.play()
        resumeAfterSeek = false
    }

    private fun setupVideoControls() {
        // Play/Pause button
        binding.playPauseButton.setOnClickListener {
            toggleVideoPlayback()
        }
        
        binding.progressSeekBar.max = VIDEO_PROGRESS_MAX

        // SeekBar listener
        binding.progressSeekBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    updateSeekPreview(progress)
                }
            }
            
            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {
                beginSeek()
            }

            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {
                finishSeek(seekBar?.progress ?: binding.progressSeekBar.progress)
            }
        })

        // Android also calls onStopTrackingTouch after ACTION_CANCEL.
        binding.progressSeekBar.setOnTouchListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) finishSeek(null)
            false
        }

        binding.brightnessSeekBar.max = BRIGHTNESS_SEEK_BAR_MAX
        binding.brightnessSeekBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return

                val brightness = progressToBrightness(progress)
                setBrightness(brightness)
                showValueDisplay("Brightness", brightness * 100f)
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
        })
        updateBrightnessSeekBar(getCurrentBrightness())
        
        // Frame navigation buttons
        binding.frameBackButton.setOnClickListener {
            // Pause video before frame navigation
            val currentVideoHolder = getCurrentVideoHolder()
            currentVideoHolder?.exoPlayer?.let { player ->
                if (player.playWhenReady) {
                    player.pause()
                    binding.playPauseButton.setImageResource(R.drawable.ic_play)
                }
            }
            seekFrameBackward()
        }
        
        binding.frameForwardButton.setOnClickListener {
            // Pause video before frame navigation
            val currentVideoHolder = getCurrentVideoHolder()
            currentVideoHolder?.exoPlayer?.let { player ->
                if (player.playWhenReady) {
                    player.pause()
                    binding.playPauseButton.setImageResource(R.drawable.ic_play)
                }
            }
            seekFrameForward()
        }
        
        // Frame forward mode toggle switch
        binding.frameForwardModeSwitch.setOnCheckedChangeListener { _, isChecked ->
            isFrameForwardModeEnabled = isChecked
            
            // Pause video when frame mode is turned on
            if (isChecked) {
                val currentVideoHolder = getCurrentVideoHolder()
                currentVideoHolder?.exoPlayer?.let { player ->
                    if (player.playWhenReady) {
                        player.pause()
                        binding.playPauseButton.setImageResource(R.drawable.ic_play)
                    }
                }
            }
        }
        
        // Prevent single-tap triggers on video control areas to avoid accidental activation
        setupVideoControlTouchBlocking()
    }
    
    private fun setupVideoControlTouchBlocking() {
        // Let the whole progress row seek, including padding and time-label areas.
        binding.videoProgressBar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    beginSeek()
                    val progress = progressFromProgressRowTouchX(event.x)
                    binding.progressSeekBar.progress = progress
                    updateSeekPreview(progress)
                    true
                }

                android.view.MotionEvent.ACTION_MOVE -> {
                    val progress = progressFromProgressRowTouchX(event.x)
                    binding.progressSeekBar.progress = progress
                    updateSeekPreview(progress)
                    true
                }

                android.view.MotionEvent.ACTION_UP -> {
                    val progress = progressFromProgressRowTouchX(event.x)
                    binding.progressSeekBar.progress = progress
                    finishSeek(progress)
                    true
                }

                android.view.MotionEvent.ACTION_CANCEL -> {
                    finishSeek(null)
                    true
                }

                else -> true
            }
        }
        
        // Block touch events on video controls area to prevent accidental single-tap triggers  
        binding.videoControls.setOnTouchListener { _, _ ->
            // Consume the touch event to prevent it from reaching the video player
            true
        }
        
        // Block touch events on advanced controls area
        binding.advancedControls.setOnTouchListener { _, _ ->
            // Consume the touch event to prevent it from reaching the video player
            true
        }
        
        // Note: Individual buttons within these containers will still receive their click events
        // because they are processed before the parent container's touch listener
    }
    
    private fun toggleVideoPlayback() {
        val holder = getCurrentVideoHolder() ?: return
        holder.ensurePreparedIfNeeded()
        val player = holder.exoPlayer ?: return
        // During a network seek isPlaying is false even if playback is about to resume.
        player.playWhenReady = !player.playWhenReady
        binding.playPauseButton.setImageResource(
            if (player.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    private fun seekFrameBackward() {
        val currentVideoHolder = getCurrentVideoHolder()
        currentVideoHolder?.ensurePreparedIfNeeded()
        currentVideoHolder?.exoPlayer?.let { player ->
            // Use Media3's seekBack with custom increment (33ms for frame-by-frame)
            val frameDurationMs = 33L // ~30fps frame duration
            val newPosition = maxOf(0, player.currentPosition - frameDurationMs)
            player.seekTo(newPosition)
        }
    }
    
    private fun seekFrameForward() {
        val currentVideoHolder = getCurrentVideoHolder()
        currentVideoHolder?.ensurePreparedIfNeeded()
        currentVideoHolder?.exoPlayer?.let { player ->
            // Use Media3's seekForward with custom increment (33ms for frame-by-frame)
            val frameDurationMs = 33L // ~30fps frame duration
            val newPosition = minOf(player.duration, player.currentPosition + frameDurationMs)
            player.seekTo(newPosition)
        }
    }
    
    internal fun isCurrentVideo(holder: VideoViewHolder): Boolean =
        !isUserSeeking && getCurrentVideoHolder() === holder &&
            localAccess != null && localAccess == LocalMediaAccess.scope(this)

    private fun getCurrentVideoHolder(): VideoViewHolder? {
        // android.util.Log.d("MediaViewerActivity", "Getting current video holder for position: $currentPosition")

        // Prefer the visible ViewHolder at currentPosition
        val recyclerView = binding.viewPager.getChildAt(0) as? androidx.recyclerview.widget.RecyclerView
        val mediaViewHolder = recyclerView?.findViewHolderForAdapterPosition(currentPosition) as? MediaViewerAdapter.MediaViewHolder
        val visibleVideoHolder = mediaViewHolder?.videoViewHolder
        if (visibleVideoHolder != null) {
            // android.util.Log.d("MediaViewerActivity", "Using visible video holder")
            return visibleVideoHolder
        }
        return null
    }
    
    private fun startProgressUpdate() {
        stopProgressUpdate()
        progressUpdateRunnable = object : Runnable {
            override fun run() {
                updateVideoProgress()
                progressUpdateHandler.postDelayed(this, 250) // Update every 250ms
            }
        }
        progressUpdateHandler.post(progressUpdateRunnable!!)
    }
    
    private fun stopProgressUpdate() {
        progressUpdateRunnable?.let {
            progressUpdateHandler.removeCallbacks(it)
            progressUpdateRunnable = null
        }
    }
    
    private fun updateVideoProgress() {
        if (isUserSeeking) return
        
        val currentVideoHolder = getCurrentVideoHolder()
        currentVideoHolder?.exoPlayer?.let { player ->
            val currentPosition = player.currentPosition
            val duration = player.duration
            
            if (duration > 0) {
                updateVideoProgressUi(currentPosition, duration)
                
                // Update play/pause button icon
                binding.playPauseButton.setImageResource(
                    if (player.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play
                )
            } else {
                // Video is invalid or corrupted - reset to 0:00
                resetVideoProgress()
            }
        } ?: run {
            // No player available - reset to 0:00
            resetVideoProgress()
        }
    }

    private fun resetVideoProgress() {
        binding.progressSeekBar.progress = 0
        binding.currentTimeText.text = "0:00"
        binding.durationText.text = "0:00"
        binding.playPauseButton.setImageResource(R.drawable.ic_play)
    }

    private fun updateSeekPreview(progress: Int) {
        val duration = getCurrentSeekablePlayer()?.duration ?: return
        val seekPosition = progressToVideoPosition(progress, duration)
        // The thumb already tracks the gesture. Only the preview time changes.
        binding.currentTimeText.text = formatTime(seekPosition)
    }

    private fun seekToProgress(progress: Int): Boolean {
        val player = getCurrentSeekablePlayer() ?: return false
        val duration = player.duration
        val seekPosition = progressToVideoPosition(progress, duration)

        player.seekTo(seekPosition)
        updateVideoProgressUi(seekPosition, duration)
        return true
    }

    private fun getCurrentSeekablePlayer(): androidx.media3.exoplayer.ExoPlayer? {
        val currentVideoHolder = getCurrentVideoHolder() ?: return null
        currentVideoHolder.ensurePreparedIfNeeded()

        val player = currentVideoHolder.exoPlayer ?: return null
        return if (player.duration > 0) player else null
    }

    private fun updateVideoProgressUi(positionMs: Long, durationMs: Long) {
        binding.progressSeekBar.progress = videoPositionToProgress(positionMs, durationMs)
        binding.currentTimeText.text = formatTime(positionMs)
        binding.durationText.text = formatTime(durationMs)
    }

    private fun progressToVideoPosition(progress: Int, durationMs: Long): Long {
        if (durationMs <= 0) return 0L

        val normalized = progress.coerceIn(0, VIDEO_PROGRESS_MAX).toDouble() / VIDEO_PROGRESS_MAX
        return (normalized * durationMs).toLong().coerceIn(0L, durationMs)
    }

    private fun videoPositionToProgress(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0) return 0

        val normalized = positionMs.coerceIn(0L, durationMs).toDouble() / durationMs
        return (normalized * VIDEO_PROGRESS_MAX).toInt().coerceIn(0, VIDEO_PROGRESS_MAX)
    }

    private fun progressFromProgressRowTouchX(touchX: Float): Int {
        val seekBar = binding.progressSeekBar
        val seekBarLeft = seekBar.left.toFloat()
        val seekBarWidth = seekBar.width.toFloat().coerceAtLeast(1f)
        val normalized = ((touchX - seekBarLeft) / seekBarWidth).coerceIn(0f, 1f)
        return (normalized * VIDEO_PROGRESS_MAX).toInt().coerceIn(0, VIDEO_PROGRESS_MAX)
    }

    private fun formatTime(timeMs: Long): String {
        val seconds = (timeMs / 1000) % 60
        val minutes = (timeMs / (1000 * 60)) % 60
        val hours = timeMs / (1000 * 60 * 60)
        
        return if (hours > 0) {
            String.format("%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format("%d:%02d", minutes, seconds)
        }
    }
    
    private fun showRenameDialog() {
        if (currentPosition >= mediaItems.size) return
                
        val currentMediaItem = mediaItems[currentPosition]
        
        // Check if it's a content URI (can't rename)
        if (currentMediaItem.path.startsWith("content://")) {
            android.widget.Toast.makeText(this, "Cannot rename files opened from other apps", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        
        val remoteSource = MediaSourceRegistry.forPath(currentMediaItem.path)

        // Extract original name based on path type
        val originalName: String
        val fileExtension: String
        if (remoteSource != null) {
            originalName = currentMediaItem.nameWithoutExtension
            fileExtension = currentMediaItem.extension
        } else {
            val currentFile = java.io.File(currentMediaItem.path)
            originalName = currentFile.nameWithoutExtension
            fileExtension = currentFile.extension
        }
        
        // Inflate custom dialog layout
        val dialogView = layoutInflater.inflate(R.layout.dialog_rename_file, null)
        val editText = dialogView.findViewById<android.widget.EditText>(R.id.renameEditText)
        val dropdownButton = dialogView.findViewById<android.widget.ImageButton>(R.id.dropdownButton)
        val addPrefixButton = dialogView.findViewById<android.widget.Button>(R.id.addPrefixButton)
        val addSuffixButton = dialogView.findViewById<android.widget.Button>(R.id.addSuffixButton)
        
        // Set current filename
        editText.setText(originalName)
        editText.selectAll()
        
        // Get history data
        val prefixes = getRenamePrefixes()
        val suffixes = getRenameSuffixes()
        
        // Create dialog
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(R.string.rename_file)
            .setView(dialogView)
            .setPositiveButton(R.string.ok, null) // Set null to handle manually
            .setNegativeButton(R.string.cancel, null)
            .create()
        
        // Handle dropdown button click
        dropdownButton.setOnClickListener {
            showRenameOptionsMenu(editText, prefixes, suffixes, originalName)
        }
        
        // Handle quick prefix button
        addPrefixButton.setOnClickListener {
            showPrefixSuffixDialog(editText, originalName, isPrefix = true, prefixes)
        }
        
        // Handle quick suffix button
        addSuffixButton.setOnClickListener {
            showPrefixSuffixDialog(editText, originalName, isPrefix = false, suffixes)
        }
        
        // Show dialog
        dialog.showThemed()
        
        // Handle OK button manually to prevent auto-dismiss
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val newName = editText.text.toString().trim()
            if (newName.isNotEmpty() && newName != originalName) {
                analyzeRename(originalName, newName)
                if (remoteSource != null) {
                    performRemoteRename(remoteSource, currentMediaItem, newName, fileExtension)
                } else {
                    performRename(java.io.File(currentMediaItem.path), newName)
                }
                dialog.dismiss()
            } else {
                android.widget.Toast.makeText(this, "Please enter a different name", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        
        // Focus and show keyboard
        editText.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }
    
    private fun performRename(originalFile: java.io.File, newName: String) {
        lifecycleScope.launch {
            try {
                val sourcePosition = currentPosition
                val directionForAutoNavigate = lastSwipeDirection
                val fileExtension = originalFile.extension
                val newFileName = if (fileExtension.isNotEmpty()) "$newName.$fileExtension" else newName
                val newFile = java.io.File(originalFile.parent, newFileName)

                val renameResult = withContext(Dispatchers.IO) {
                    if (newFile.exists()) {
                        RenameOperationResult.ALREADY_EXISTS
                    } else {
                        if (originalFile.renameTo(newFile)) {
                            RenameOperationResult.SUCCESS
                        } else {
                            RenameOperationResult.FAILED
                        }
                    }
                }

                // Check if file with new name already exists
                if (renameResult == RenameOperationResult.ALREADY_EXISTS) {
                    android.widget.Toast.makeText(this@MediaViewerActivity, 
                        "File with name '$newFileName' already exists", 
                        android.widget.Toast.LENGTH_SHORT).show()
                    return@launch
                }
                
                val success = renameResult == RenameOperationResult.SUCCESS
                
                if (success) {
                    if (sourcePosition !in mediaItems.indices) {
                        android.widget.Toast.makeText(this@MediaViewerActivity, R.string.error, android.widget.Toast.LENGTH_SHORT).show()
                        return@launch
                    }

                    // Update media item
                    val updatedMediaItem = mediaItems[sourcePosition].copy(
                        name = newFileName,
                        path = newFile.absolutePath
                    )
                    
                    // Update the list in place without copying 50k entries or running DiffUtil
                    val previousPath = mediaItems.pathAt(sourcePosition)
                    mediaItems.setAt(sourcePosition, updatedMediaItem)
                    recordRenameResult(originalFile.absolutePath, updatedMediaItem)
                    replaceInSourceFolderCache(previousPath, updatedMediaItem)
                    mediaScanner.updateIndexedMediaItem(originalFile.absolutePath, updatedMediaItem)

                    val safeCurrentPosition = sourcePosition.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0))
                    val autoNavigateTarget = if (directionForAutoNavigate != 0 && mediaItems.size > 1) {
                        when (directionForAutoNavigate) {
                            1 -> if (safeCurrentPosition < mediaItems.size - 1) safeCurrentPosition + 1 else 0
                            -1 -> if (safeCurrentPosition > 0) safeCurrentPosition - 1 else mediaItems.size - 1
                            else -> safeCurrentPosition
                        }
                    } else {
                        null
                    }

                    mediaViewerAdapter.updateItemAt(sourcePosition, updatedMediaItem)
                    currentPosition = safeCurrentPosition
                    previousPosition = safeCurrentPosition
                    mediaViewerAdapter.setActivePosition(currentPosition)
                    updateFileName(currentPosition)

                    autoNavigateTarget?.let { target ->
                        if (target != currentPosition) {
                            binding.viewPager.setCurrentItem(target, true)
                        }
                    }

                    // Notify media scanner about the change
                    notifyMediaScanner(originalFile.absolutePath, newFile.absolutePath)
                    
                    android.widget.Toast.makeText(this@MediaViewerActivity,
                        "File renamed to '$newFileName'",
                        android.widget.Toast.LENGTH_SHORT).show()
                        
                } else {
                    android.widget.Toast.makeText(this@MediaViewerActivity, 
                        "Failed to rename file", 
                        android.widget.Toast.LENGTH_SHORT).show()
                }
                
            } catch (e: Exception) {
                android.util.Log.e("MediaViewerActivity", "Error renaming file: ${e.message}")
                android.widget.Toast.makeText(this@MediaViewerActivity, 
                    "Error renaming file: ${e.message}", 
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun performRemoteRename(
        source: MediaSource,
        originalItem: MediaItem,
        newName: String,
        extension: String
    ) {
        lifecycleScope.launch {
            try {
                val sourcePosition = currentPosition
                val directionForAutoNavigate = lastSwipeDirection
                val newFileName = if (extension.isNotEmpty()) "$newName.$extension" else newName

                val outcome = withContext(Dispatchers.IO) {
                    source.rename(this@MediaViewerActivity, originalItem.path, newName, extension)
                }

                when (outcome) {
                    is RenameOutcome.AlreadyExists -> {
                        android.widget.Toast.makeText(this@MediaViewerActivity,
                            "File with name '$newFileName' already exists",
                            android.widget.Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    is RenameOutcome.Failed -> {
                        android.widget.Toast.makeText(this@MediaViewerActivity,
                            "Failed to rename file",
                            android.widget.Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    is RenameOutcome.Success -> {
                        if (sourcePosition !in mediaItems.indices) {
                            android.widget.Toast.makeText(this@MediaViewerActivity, R.string.error, android.widget.Toast.LENGTH_SHORT).show()
                            return@launch
                        }

                        // Update media item
                        val updatedMediaItem = mediaItems[sourcePosition].copy(
                            name = newFileName,
                            path = outcome.newPath
                        )

                        // Update the list in place without copying 50k entries or running DiffUtil
                        val previousPath = mediaItems.pathAt(sourcePosition)
                        mediaItems.setAt(sourcePosition, updatedMediaItem)
                        recordRenameResult(originalItem.path, updatedMediaItem)
                        replaceInSourceFolderCache(previousPath, updatedMediaItem)

                        val safeCurrentPosition = sourcePosition.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0))
                        val autoNavigateTarget = if (directionForAutoNavigate != 0 && mediaItems.size > 1) {
                            when (directionForAutoNavigate) {
                                1 -> if (safeCurrentPosition < mediaItems.size - 1) safeCurrentPosition + 1 else 0
                                -1 -> if (safeCurrentPosition > 0) safeCurrentPosition - 1 else mediaItems.size - 1
                                else -> safeCurrentPosition
                            }
                        } else {
                            null
                        }

                        mediaViewerAdapter.updateItemAt(sourcePosition, updatedMediaItem)
                        currentPosition = safeCurrentPosition
                        previousPosition = safeCurrentPosition
                        mediaViewerAdapter.setActivePosition(currentPosition)
                        updateFileName(currentPosition)

                        autoNavigateTarget?.let { target ->
                            if (target != currentPosition) {
                                binding.viewPager.setCurrentItem(target, true)
                            }
                        }

                        android.widget.Toast.makeText(this@MediaViewerActivity,
                            "File renamed to '$newFileName'",
                            android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MediaViewerActivity", "Error renaming remote file: ${e.message}")
                android.widget.Toast.makeText(this@MediaViewerActivity,
                    "Error renaming file: ${e.message}",
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private data class DeleteOperationResult(
        val success: Boolean,
        val error: Exception? = null,
        val userActionIntentSender: android.content.IntentSender? = null,
        val userActionUri: android.net.Uri? = null,
        val userActionType: DeleteUserActionType? = null
    )

    private data class PendingDeleteUserAction(
        val item: MediaItem,
        val uri: android.net.Uri,
        val actionType: DeleteUserActionType
    )

    private enum class DeleteUserActionType {
        DELETE_URI,
        TRASH_URI
    }

    private enum class RenameOperationResult {
        SUCCESS,
        ALREADY_EXISTS,
        FAILED
    }
    
    private fun notifyMediaScanner(oldPath: String, newPath: String? = null) {
        // Remove old file from media scanner
        android.media.MediaScannerConnection.scanFile(
            this,
            arrayOf(oldPath),
            null
        ) { _, _ -> }

        val shouldAddNewPath = !newPath.isNullOrBlank() && newPath != oldPath
        if (shouldAddNewPath) {
            // Add new file to media scanner
            android.media.MediaScannerConnection.scanFile(
                this,
                arrayOf(newPath),
                null
            ) { _, _ -> }
        }
    }
    
    private fun getRenamePrefixes(): MutableList<String> {
        val prefs = getSharedPreferences(RENAME_HISTORY_PREFS, android.content.Context.MODE_PRIVATE)
        val anyVal = prefs.all[RENAME_PREFIXES_KEY]
        return when (anyVal) {
            is String -> anyVal.split('\n').filter { it.isNotBlank() }.toMutableList()
            is Set<*> -> {
                val list = anyVal.filterIsInstance<String>().toMutableList()
                // Migrate to ordered String storage (newest-first maintained by addToHistory)
                prefs.edit().putString(RENAME_PREFIXES_KEY, list.joinToString("\n")).apply()
                list
            }
            else -> mutableListOf()
        }
    }
    
    private fun getRenameSuffixes(): MutableList<String> {
        val prefs = getSharedPreferences(RENAME_HISTORY_PREFS, android.content.Context.MODE_PRIVATE)
        val anyVal = prefs.all[RENAME_SUFFIXES_KEY]
        return when (anyVal) {
            is String -> anyVal.split('\n').filter { it.isNotBlank() }.toMutableList()
            is Set<*> -> {
                val list = anyVal.filterIsInstance<String>().toMutableList()
                // Migrate to ordered String storage
                prefs.edit().putString(RENAME_SUFFIXES_KEY, list.joinToString("\n")).apply()
                list
            }
            else -> mutableListOf()
        }
    }
    
    private fun saveRenamePrefixes(prefixes: List<String>) {
        val prefs = getSharedPreferences(RENAME_HISTORY_PREFS, android.content.Context.MODE_PRIVATE)
        prefs.edit().putString(RENAME_PREFIXES_KEY, prefixes.joinToString("\n")).apply()
    }
    
    private fun saveRenameSuffixes(suffixes: List<String>) {
        val prefs = getSharedPreferences(RENAME_HISTORY_PREFS, android.content.Context.MODE_PRIVATE)
        prefs.edit().putString(RENAME_SUFFIXES_KEY, suffixes.joinToString("\n")).apply()
    }
    
    private fun addToHistory(item: String, isPrefix: Boolean) {
        if (item.isBlank()) return
        
        val (currentList, saveFunction) = if (isPrefix) {
            getRenamePrefixes() to ::saveRenamePrefixes
        } else {
            getRenameSuffixes() to ::saveRenameSuffixes
        }
        
        currentList.remove(item)
        currentList.add(0, item)
        
        val maxHistorySize = getMaxHistorySize()
        if (currentList.size > maxHistorySize) {
            currentList.removeAt(currentList.size - 1)
        }
        
        saveFunction(currentList)
    }
    
    private fun getMaxHistorySize(): Int {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        return prefs.getString("rename_history_count", "30")?.toIntOrNull() ?: 30
    }
    
    private fun getDefaultSortOption(): String {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        return prefs.getString("rename_default_sort", "time_desc") ?: "time_desc"
    }
    
    private fun analyzeRename(originalName: String, newName: String) {
        // Detect if it's a prefix addition
        if (newName.endsWith(originalName) && newName != originalName) {
            val prefix = newName.substring(0, newName.length - originalName.length)
            if (prefix.isNotBlank()) {
                addToHistory(prefix, isPrefix = true)
            }
        }
        // Detect if it's a suffix addition
        else if (newName.startsWith(originalName) && newName != originalName) {
            val suffix = newName.substring(originalName.length)
            if (suffix.isNotBlank()) {
                addToHistory(suffix, isPrefix = false)
            }
        }
    }
    
    private fun showRenameOptionsMenu(editText: android.widget.EditText, initialPrefixes: List<String>, initialSuffixes: List<String>, originalName: String) {
        val inflater = layoutInflater
        val dialogView = inflater.inflate(R.layout.dialog_quick_rename_options, null)
        val recyclerView = dialogView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.optionsRecyclerView)
        val sortKeySpinner = dialogView.findViewById<android.widget.Spinner>(R.id.sortKeySpinner)
        val orderAscButton = dialogView.findViewById<android.widget.ImageButton>(R.id.orderAscButton)
        val orderDescButton = dialogView.findViewById<android.widget.ImageButton>(R.id.orderDescButton)
        val closeButton = dialogView.findViewById<android.widget.Button>(R.id.closeButton)

        val sortKeyOptions = listOf(
            getString(R.string.rename_sort_key_time),
            getString(R.string.rename_sort_key_text),
            getString(R.string.rename_sort_key_text_ignore_alphanum)
        )
        // Use dropdown layout for better visibility in dialogs
        sortKeySpinner.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, sortKeyOptions).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        // Use default sort option from settings
        val defaultSort = getDefaultSortOption()
        val (defaultSortIndex, defaultIsDesc) = when (defaultSort) {
            "time_desc" -> 0 to true
            "time_asc" -> 0 to false
            "text_asc" -> 1 to false
            "text_desc" -> 1 to true
            "text_ignore_asc" -> 2 to false
            "text_ignore_desc" -> 2 to true
            else -> 0 to true
        }
        sortKeySpinner.setSelection(defaultSortIndex)
        var isDesc = defaultIsDesc
        fun updateOrderButtons() {
            // Highlight selected order; use alpha for simplicity
            if (isDesc) {
                orderDescButton.alpha = 1.0f
                orderAscButton.alpha = 0.5f
            } else {
                orderDescButton.alpha = 0.5f
                orderAscButton.alpha = 1.0f
            }
        }
        updateOrderButtons()

        // Backing data for RecyclerView
        data class RenameOption(val text: String, val action: ((String) -> String)?, val isPrefix: Boolean = false, val isSeparator: Boolean = false, val isHeader: Boolean = false)
        val optionsList = mutableListOf<RenameOption>()
        
        // Prepare holder for dialog so we can dismiss on item click
        var activeDialog: android.app.AlertDialog? = null
        
        // Create RecyclerView Adapter with swipe-to-delete support
        val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): androidx.recyclerview.widget.RecyclerView.ViewHolder {
                val view = inflater.inflate(R.layout.item_rename_option, parent, false)
                return object : androidx.recyclerview.widget.RecyclerView.ViewHolder(view) {}
            }
            
            override fun getItemCount(): Int = optionsList.size
            
            override fun onBindViewHolder(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder, position: Int) {
                val option = optionsList[position]
                val textView = holder.itemView.findViewById<android.widget.TextView>(R.id.optionText)
                textView.text = option.text
                
                // Get theme-appropriate colors
                val context = holder.itemView.context
                android.util.Log.d("RenameDialog", "Binding item $position: ${option.text}, isHeader=${option.isHeader}, isSeparator=${option.isSeparator}")
                
                // Reset any previous styling
                textView.background = null
                textView.alpha = 1.0f
                
                if (option.isHeader || option.isSeparator) {
                    // Use theme's secondary text color for headers and separators
                    val color = ThemeColorResolver.resolveColor(
                        context,
                        android.R.attr.textColorSecondary,
                        android.graphics.Color.GRAY,
                    )
                    textView.setTextColor(color)
                    textView.setTypeface(null, android.graphics.Typeface.BOLD)
                    holder.itemView.isClickable = false
                    holder.itemView.setOnClickListener(null)
                    holder.itemView.background = null
                    android.util.Log.d("RenameDialog", "Set header/separator color: $color")
                } else {
                    // Use theme's primary text color for regular items
                    val color = ThemeColorResolver.resolveColor(
                        context,
                        android.R.attr.textColorPrimary,
                        android.graphics.Color.BLACK,
                    )
                    textView.setTextColor(color)
                    textView.setTypeface(null, android.graphics.Typeface.NORMAL)
                    holder.itemView.isClickable = true
                    // Set selectable item background using TypedValue
                    val backgroundTypedValue = android.util.TypedValue()
                    context.theme.resolveAttribute(android.R.attr.selectableItemBackground, backgroundTypedValue, true)
                    holder.itemView.setBackgroundResource(backgroundTypedValue.resourceId)
                    holder.itemView.setOnClickListener {
                        option.action?.let { action ->
                            val newName = action.invoke(originalName)
                            editText.setText(newName)
                            editText.setSelection(newName.length)
                            activeDialog?.dismiss()
                        }
                    }
                    android.util.Log.d("RenameDialog", "Set regular item color: $color")
                }
            }
        }
        
        // Set up RecyclerView
        recyclerView.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        recyclerView.adapter = adapter

        fun buildList(sortKeyIndex: Int, orderIndex: Int) {
            optionsList.clear()

            // Always get fresh data from SharedPreferences
            val currentPrefixes = getRenamePrefixes()
            val currentSuffixes = getRenameSuffixes()

            fun sorted(list: List<String>): List<String> {
                return when (sortKeyIndex) {
                    0 -> { // Time
                        if (orderIndex == 0) list // Newest -> oldest (stored order)
                        else list.asReversed()    // Oldest -> newest
                    }
                    1 -> { // Text
                        val cmp = compareBy<String> { it.lowercase() }
                        val s = list.sortedWith(cmp)
                        if (orderIndex == 0) s.asReversed() else s
                    }
                    2 -> { // Text (ignore numbers)
                        val regex = "[A-Za-z0-9]".toRegex()
                        val cmp = compareBy<String> { it.replace(regex, "").lowercase() }
                        val s = list.sortedWith(cmp)
                        if (orderIndex == 0) s.asReversed() else s
                    }
                    else -> list
                }
            }

            val sortedPrefixes = sorted(currentPrefixes)
            val sortedSuffixes = sorted(currentSuffixes)

            if (sortedPrefixes.isNotEmpty()) {
                optionsList.add(RenameOption(getString(R.string.rename_options_header_prefixes), null, isHeader = true))
                sortedPrefixes.forEach { prefix ->
                    optionsList.add(RenameOption(prefix, { name -> prefix + name }, isPrefix = true))
                }
            }

            if (sortedSuffixes.isNotEmpty()) {
                if (optionsList.isNotEmpty()) {
                    optionsList.add(RenameOption("", null, isSeparator = true))
                }
                optionsList.add(RenameOption(getString(R.string.rename_options_header_suffixes), null, isHeader = true))
                sortedSuffixes.forEach { suffix ->
                    optionsList.add(RenameOption(suffix, { name -> name + suffix }, isPrefix = false))
                }
            }
        }

        fun refresh() {
            val orderIndex = if (isDesc) 0 else 1
            buildList(sortKeySpinner.selectedItemPosition, orderIndex)
            // This dialog list can be rebuilt rapidly (spinner init + swipe + dismiss callbacks).
            // A full refresh avoids stale range notifications and prevents RecyclerView inconsistency crashes.
            adapter.notifyDataSetChanged()
            recyclerView.invalidateItemDecorations()
        }
        
        // Set up swipe-to-delete functionality
        val itemTouchHelper = androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(0, androidx.recyclerview.widget.ItemTouchHelper.LEFT or androidx.recyclerview.widget.ItemTouchHelper.RIGHT) {
            override fun onMove(recyclerView: androidx.recyclerview.widget.RecyclerView, viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder, target: androidx.recyclerview.widget.RecyclerView.ViewHolder): Boolean {
                return false
            }
            
            override fun getSwipeDirs(recyclerView: androidx.recyclerview.widget.RecyclerView, viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder): Int {
                val position = viewHolder.bindingAdapterPosition
                if (position == androidx.recyclerview.widget.RecyclerView.NO_POSITION) return 0
                val option = optionsList.getOrNull(position)
                // Only allow swipe on actual rename options (not headers or separators)
                return if (option != null && !option.isHeader && !option.isSeparator && option.action != null) {
                    androidx.recyclerview.widget.ItemTouchHelper.LEFT or androidx.recyclerview.widget.ItemTouchHelper.RIGHT
                } else {
                    0
                }
            }
            
            override fun onSwiped(viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.bindingAdapterPosition
                if (position == androidx.recyclerview.widget.RecyclerView.NO_POSITION || position !in optionsList.indices) {
                    refresh()
                    return
                }
                val option = optionsList[position]
                var actionHandled = false
                
                // Show confirmation dialog
                val categoryLabel = if (option.isPrefix) {
                    getString(R.string.rename_option_category_prefix)
                } else {
                    getString(R.string.rename_option_category_suffix)
                }
                android.app.AlertDialog.Builder(this@MediaViewerActivity)
                    .setTitle(R.string.rename_option_delete_title)
                    .setMessage(getString(R.string.rename_option_delete_message, option.text, categoryLabel))
                    .setPositiveButton(R.string.delete) { _, _ ->
                        actionHandled = true
                        // Remove from the appropriate list
                        if (option.isPrefix) {
                            val currentPrefixes = getRenamePrefixes()
                            currentPrefixes.remove(option.text)
                            saveRenamePrefixes(currentPrefixes)
                        } else {
                            val currentSuffixes = getRenameSuffixes()
                            currentSuffixes.remove(option.text)
                            saveRenameSuffixes(currentSuffixes)
                        }
                        
                        // Refresh the list
                        refresh()
                    }
                    .setNegativeButton(R.string.cancel) { _, _ ->
                        actionHandled = true
                        // Restore the item by refreshing the entire list to ensure proper state
                        refresh()
                    }
                    .setOnDismissListener {
                        // Restore the item if dialog is dismissed without action
                        if (!actionHandled) {
                            refresh()
                        }
                    }
                    .showThemed()
            }
        })
        itemTouchHelper.attachToRecyclerView(recyclerView)

        // Initial population
        refresh()

        // Sorting listeners
        sortKeySpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                refresh()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        orderAscButton.setOnClickListener {
            isDesc = false
            updateOrderButtons()
            refresh()
        }
        orderDescButton.setOnClickListener {
            isDesc = true
            updateOrderButtons()
            refresh()
        }

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(R.string.quick_rename_options_title)
            .setView(dialogView)
            .create()

        closeButton.setOnClickListener { dialog.dismiss() }
        activeDialog = dialog
        dialog.showThemed()
    }
    
    private fun showPrefixSuffixDialog(editText: android.widget.EditText, originalName: String, isPrefix: Boolean, existingItems: List<String>) {
        val input = android.widget.EditText(this)
        input.hint = if (isPrefix) {
            getString(R.string.rename_add_prefix_hint)
        } else {
            getString(R.string.rename_add_suffix_hint)
        }
        
        val dialogTitle = if (isPrefix) {
            getString(R.string.rename_add_prefix_title)
        } else {
            getString(R.string.rename_add_suffix_title)
        }
        val previewText = android.widget.TextView(this)
        previewText.textSize = 14f
        previewText.setPadding(0, 16, 0, 0)
        
        // Create container layout
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(50, 40, 50, 40)
            addView(input)
            addView(previewText)
        }
        
        // Update preview as user types
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val preview = if (isPrefix) "${s}$originalName" else "$originalName$s"
                previewText.text = getString(R.string.rename_preview_format, preview)
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        
        android.app.AlertDialog.Builder(this)
            .setTitle(dialogTitle)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                val addition = input.text.toString().trim()
                if (addition.isNotEmpty()) {
                    val newName = if (isPrefix) "$addition$originalName" else "$originalName$addition"
                    editText.setText(newName)
                    editText.setSelection(newName.length)
                    
                    // Add to history
                    addToHistory(addition, isPrefix)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showThemed()
            
        input.requestFocus()
    }
    
    private fun getMediaDimensionsFromPath(path: String): Pair<Int, Int> {
        return try {
            val isVideo = path.contains("video", ignoreCase = true) || 
                         listOf("mp4", "avi", "mov", "mkv", "3gp", "webm").any { path.endsWith(it, ignoreCase = true) }
            
            if (isVideo) {
                getVideoDimensionsFromPath(path)
            } else {
                getImageDimensionsFromPath(path)
            }
        } catch (e: Exception) {
            Pair(0, 0)
        }
    }
    
    private fun getMediaDimensionsFromUri(uri: android.net.Uri): Pair<Int, Int> {
        return try {
            val mimeType = contentResolver.getType(uri) ?: ""
            val isVideo = mimeType.startsWith("video/")
            
            if (isVideo) {
                getVideoDimensionsFromUri(uri)
            } else {
                getImageDimensionsFromUri(uri)
            }
        } catch (e: Exception) {
            Pair(0, 0)
        }
    }
    
    private fun getImageDimensionsFromPath(path: String): Pair<Int, Int> {
        val options = BitmapFactory.Options()
        options.inJustDecodeBounds = true
        BitmapFactory.decodeFile(path, options)
        return Pair(options.outWidth, options.outHeight)
    }
    
    private fun getImageDimensionsFromUri(uri: android.net.Uri): Pair<Int, Int> {
        val options = BitmapFactory.Options()
        options.inJustDecodeBounds = true
        contentResolver.openInputStream(uri)?.use { inputStream ->
            BitmapFactory.decodeStream(inputStream, null, options)
        }
        return Pair(options.outWidth, options.outHeight)
    }
    
    private fun getVideoDimensionsFromPath(path: String): Pair<Int, Int> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            Pair(width, height)
        } finally {
            retriever.release()
        }
    }
    
    private fun getVideoDimensionsFromUri(uri: android.net.Uri): Pair<Int, Int> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            Pair(width, height)
        } finally {
            retriever.release()
        }
    }

    private fun applyRememberedBrightnessIfEnabledForVideo(position: Int) {
        if (position !in mediaItems.indices || !mediaItems[position].isVideo) return

        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        val shouldRemember = prefs.getBoolean(REMEMBER_VIDEO_BRIGHTNESS_KEY, false)
        if (!shouldRemember || !prefs.contains(SAVED_VIDEO_BRIGHTNESS_KEY)) return

        val rememberedBrightness = getSavedVideoBrightnessCompat(prefs) ?: return
        if (rememberedBrightness !in MIN_VIDEO_BRIGHTNESS..MAX_VIDEO_BRIGHTNESS) return

        setBrightness(rememberedBrightness, persistIfEnabled = false)
    }

    private fun saveRememberedBrightnessIfEnabled(brightness: Float) {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        if (!prefs.getBoolean(REMEMBER_VIDEO_BRIGHTNESS_KEY, false)) return

        val currentSaved = getSavedVideoBrightnessCompat(prefs) ?: -1f
        if (kotlin.math.abs(currentSaved - brightness) < 0.001f) return

        prefs.edit().putFloat(SAVED_VIDEO_BRIGHTNESS_KEY, brightness).apply()
    }

    private fun getSavedVideoBrightnessCompat(prefs: SharedPreferences): Float? {
        val rawValue = prefs.all[SAVED_VIDEO_BRIGHTNESS_KEY] ?: return null
        val normalizedValue = when (rawValue) {
            is Float -> rawValue
            is Double -> rawValue.toFloat()
            is Int -> rawValue.toFloat()
            is Long -> rawValue.toFloat()
            is String -> rawValue.toFloatOrNull()
            else -> null
        } ?: return null

        if (rawValue !is Float) {
            prefs.edit().putFloat(SAVED_VIDEO_BRIGHTNESS_KEY, normalizedValue).apply()
            android.util.Log.w(
                "MediaViewerActivity",
                "Migrated saved_video_brightness from ${rawValue::class.java.simpleName} to Float"
            )
        }

        return normalizedValue
    }

    private fun setBrightness(brightness: Float, persistIfEnabled: Boolean = true) {
        val clampedBrightness = brightness.coerceIn(MIN_VIDEO_BRIGHTNESS, MAX_VIDEO_BRIGHTNESS)
        val layoutParams = window.attributes
        layoutParams.screenBrightness = clampedBrightness
        window.attributes = layoutParams
        updateBrightnessSeekBar(clampedBrightness)

        if (persistIfEnabled) {
            saveRememberedBrightnessIfEnabled(clampedBrightness)
        }

        android.util.Log.d("MediaViewerActivity", "Brightness set to: $clampedBrightness")
    }

    private fun getCurrentBrightness(): Float {
        val windowBrightness = window.attributes.screenBrightness
        if (windowBrightness in MIN_VIDEO_BRIGHTNESS..MAX_VIDEO_BRIGHTNESS) {
            return windowBrightness
        }

        return try {
            val systemBrightness = android.provider.Settings.System.getInt(
                contentResolver,
                android.provider.Settings.System.SCREEN_BRIGHTNESS
            )
            (systemBrightness / 255f).coerceIn(MIN_VIDEO_BRIGHTNESS, MAX_VIDEO_BRIGHTNESS)
        } catch (_: Exception) {
            0.5f
        }
    }

    private fun updateBrightnessSeekBar(brightness: Float) {
        val progress = brightnessToProgress(brightness)
        if (binding.brightnessSeekBar.progress != progress) {
            binding.brightnessSeekBar.progress = progress
        }
    }

    private fun brightnessToProgress(brightness: Float): Int {
        val normalized = (brightness.coerceIn(MIN_VIDEO_BRIGHTNESS, MAX_VIDEO_BRIGHTNESS) - MIN_VIDEO_BRIGHTNESS) /
            (MAX_VIDEO_BRIGHTNESS - MIN_VIDEO_BRIGHTNESS)
        return (normalized * BRIGHTNESS_SEEK_BAR_MAX).toInt().coerceIn(0, BRIGHTNESS_SEEK_BAR_MAX)
    }

    private fun progressToBrightness(progress: Int): Float {
        val normalized = progress.coerceIn(0, BRIGHTNESS_SEEK_BAR_MAX).toFloat() / BRIGHTNESS_SEEK_BAR_MAX
        return MIN_VIDEO_BRIGHTNESS + normalized * (MAX_VIDEO_BRIGHTNESS - MIN_VIDEO_BRIGHTNESS)
    }

    private fun setVolume(volume: Float) {
        val audioManager = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val maxVolume = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        val targetVolume = (volume * maxVolume).toInt().coerceIn(0, maxVolume)

        audioManager.setStreamVolume(
            android.media.AudioManager.STREAM_MUSIC,
            targetVolume,
            0 // No UI flags to avoid conflict with our custom display
        )

        android.util.Log.d("MediaViewerActivity", "Volume set to: $volume ($targetVolume/$maxVolume)")
    }

    private var valueDisplayView: android.widget.TextView? = null
    private var valueDisplayHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var hideValueDisplayRunnable: Runnable? = null

    private fun showValueDisplay(type: String, value: Float) {
        if (type.isEmpty()) {
            // Hide display
            hideValueDisplay()
            return
        }

        // Create overlay if it doesn't exist
        if (valueDisplayView == null) {
            valueDisplayView = android.widget.TextView(this).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER
                )

                // Check if we're in dark mode for better fallback
                val isDarkMode = (resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES

                val fallbackBackground = if (isDarkMode) {
                    android.graphics.Color.parseColor("#424242")
                } else {
                    android.graphics.Color.parseColor("#F5F5F5")
                }
                val backgroundBase = ThemeColorResolver.resolveColor(
                    this@MediaViewerActivity,
                    com.google.android.material.R.attr.colorSurface,
                    fallbackBackground,
                )
                val backgroundColor = (backgroundBase and 0x00FFFFFF) or 0xE0000000.toInt()

                val fallbackText = if (isDarkMode) {
                    android.graphics.Color.WHITE
                } else {
                    android.graphics.Color.BLACK
                }
                val textColor = ThemeColorResolver.resolveColor(
                    this@MediaViewerActivity,
                    com.google.android.material.R.attr.colorOnSurface,
                    fallbackText,
                )

                // Create rounded background drawable with theme colors
                val backgroundDrawable = android.graphics.drawable.GradientDrawable().apply {
                    setColor(backgroundColor)
                    cornerRadius = 16f
                    // Add contrasting border
                    val borderColor = if (textColor == android.graphics.Color.WHITE) {
                        android.graphics.Color.parseColor("#40FFFFFF")
                    } else {
                        android.graphics.Color.parseColor("#40000000")
                    }
                    setStroke(2, borderColor)
                }

                background = backgroundDrawable
                setTextColor(textColor)
                textSize = 18f
                setPadding(32, 16, 32, 16)
                alpha = 0.95f
                elevation = 8f

                // Add shadow for better visibility
                val shadowColor = if (textColor == android.graphics.Color.WHITE) {
                    android.graphics.Color.parseColor("#80000000") // Dark shadow for light text
                } else {
                    android.graphics.Color.parseColor("#80FFFFFF") // Light shadow for dark text
                }
                setShadowLayer(4f, 0f, 2f, shadowColor)

                // Debug logging for theme colors
                android.util.Log.d("ValueDisplay",
                    "Colors - Background: ${String.format("#%08X", backgroundColor)}, " +
                    "Text: ${String.format("#%08X", textColor)}, " +
                    "Shadow: ${String.format("#%08X", shadowColor)}")
            }

            // Add to the root view
            val rootView = findViewById<android.widget.FrameLayout>(android.R.id.content)
            rootView.addView(valueDisplayView)
        }

        // Update display text
        val displayText = when (type) {
            "Zoom" -> "Zoom: ${String.format("%.1f", value)}x"
            "Brightness" -> "Brightness: ${value.toInt()}%"
            "Volume" -> "Volume: ${value.toInt()}%"
            else -> "$type: $value"
        }

        valueDisplayView?.text = displayText
        valueDisplayView?.visibility = android.view.View.VISIBLE

        // Auto-hide after 1.5 seconds
        hideValueDisplayRunnable?.let { valueDisplayHandler.removeCallbacks(it) }
        hideValueDisplayRunnable = Runnable { hideValueDisplay() }
        valueDisplayHandler.postDelayed(hideValueDisplayRunnable!!, 1500)
    }

    private fun hideValueDisplay() {
        valueDisplayView?.visibility = android.view.View.GONE
        hideValueDisplayRunnable?.let { valueDisplayHandler.removeCallbacks(it) }
    }

    private fun android.app.AlertDialog.Builder.showThemed(): android.app.AlertDialog {
        val dialog = create()
        dialog.showThemed()
        return dialog
    }

    private fun android.app.AlertDialog.showThemed() {
        show()
        ThemeHelper.applyRuntimeCustomColors(this)
    }

    private fun showMediaViewerMenu(anchorView: android.view.View) {
        val popup = androidx.appcompat.widget.PopupMenu(this, anchorView)
        popup.menuInflater.inflate(R.menu.media_viewer_menu, popup.menu)

        // Show reload option only for videos, QR code scan only for images
        val currentItem = if (currentPosition < mediaItems.size) mediaItems[currentPosition] else null
        val scanQrItem = popup.menu.findItem(R.id.action_scan_qr)
        scanQrItem?.isVisible = currentItem != null && !currentItem.isVideo
        val reloadItem = popup.menu.findItem(R.id.action_reload_video)
        reloadItem?.isVisible = currentItem?.isVideo == true
        val diagnosticsItem = popup.menu.findItem(R.id.action_copy_playback_diagnostics)
        diagnosticsItem?.isVisible = currentItem?.isVideo == true && PlaybackDiagnostics.isEnabled(this)

        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.action_scan_qr -> {
                    scanQrCodeForCurrentPhoto()
                    true
                }
                R.id.action_reload_video -> {
                    reloadCurrentVideo()
                    true
                }
                R.id.action_copy_playback_diagnostics -> {
                    val copied = PlaybackDiagnostics.copyRecentReportToClipboard(this)
                    val messageRes = if (copied) {
                        R.string.playback_diagnostics_copied
                    } else {
                        R.string.playback_diagnostics_empty
                    }
                    android.widget.Toast.makeText(this, messageRes, android.widget.Toast.LENGTH_SHORT).show()
                    true
                }
                R.id.action_settings -> {
                    val intent = android.content.Intent(this, SettingsActivity::class.java)
                    startActivity(intent)
                    true
                }
                else -> false
            }
        }

        popup.show()
    }

    private fun reloadCurrentVideo() {
        android.util.Log.d("MediaViewerActivity", "Reloading current video")

        val currentVideoHolder = getCurrentVideoHolder()
        if (currentVideoHolder != null) {
            currentVideoHolder.reloadVideo()
            android.widget.Toast.makeText(this, "Reloading video...", android.widget.Toast.LENGTH_SHORT).show()
        } else {
            android.util.Log.w("MediaViewerActivity", "No video holder found for reload")
            android.widget.Toast.makeText(this, "Cannot reload: video not loaded", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun scanQrCodeForCurrentPhoto() {
        val item = getCurrentMediaItem() ?: return
        if (item.isVideo) return
        if (qrScanJob?.isActive == true) return

        qrScanJob = lifecycleScope.launch {
            val results = try {
                QrCodeScanner.scanMediaItem(this@MediaViewerActivity, item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("MediaViewerActivity", "QR code scan failed", e)
                if (!isFinishing && !isDestroyed) {
                    android.widget.Toast.makeText(
                        this@MediaViewerActivity,
                        R.string.qr_code_scan_failed,
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
                return@launch
            }

            if (isFinishing || isDestroyed) return@launch

            if (results.isEmpty()) {
                android.widget.Toast.makeText(
                    this@MediaViewerActivity,
                    R.string.qr_code_not_found,
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            showQrCodeResultDialog(results)
        }
    }

    private fun showQrCodeResultDialog(results: List<String>) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_qr_code_result, null)
        val container = dialogView.findViewById<android.widget.LinearLayout>(R.id.qrResultsContainer)
        val isMultiple = results.size > 1

        results.forEachIndexed { index, payload ->
            val itemView = layoutInflater.inflate(R.layout.item_qr_code_result, container, false)
            val labelView = itemView.findViewById<android.widget.TextView>(R.id.qrItemLabel)
            val contentView = itemView.findViewById<android.widget.TextView>(R.id.qrItemContent)
            val actionsRow = itemView.findViewById<android.view.View>(R.id.qrItemActionsRow)
            val copyButton = itemView.findViewById<android.widget.Button>(R.id.qrItemCopyButton)
            val openLinkButton = itemView.findViewById<android.widget.Button>(R.id.qrItemOpenLinkButton)
            val divider = itemView.findViewById<android.view.View>(R.id.qrItemDivider)

            contentView.text = payload

            if (isMultiple) {
                labelView.text = getString(R.string.qr_code_item_label, index + 1)
                labelView.visibility = View.VISIBLE
                actionsRow.visibility = View.VISIBLE
                copyButton.setOnClickListener {
                    if (copyTextToClipboard(getString(R.string.qr_code_dialog_title), payload)) {
                        android.widget.Toast.makeText(
                            this,
                            R.string.qr_code_copied,
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                val url = QrCodeScanner.extractOpenableHttpUrl(payload)
                if (url != null) {
                    openLinkButton.visibility = View.VISIBLE
                    openLinkButton.setOnClickListener { openQrUrl(url) }
                }
                if (index < results.lastIndex) {
                    divider.visibility = View.VISIBLE
                }
            }

            container.addView(itemView)
        }

        val builder = android.app.AlertDialog.Builder(this)
            .setView(dialogView)

        if (!isMultiple) {
            val singlePayload = results.first()
            val singleUrl = QrCodeScanner.extractOpenableHttpUrl(singlePayload)
            builder
                .setTitle(R.string.qr_code_dialog_title)
                .setPositiveButton(R.string.copy) { _, _ ->
                    if (copyTextToClipboard(getString(R.string.qr_code_dialog_title), singlePayload)) {
                        android.widget.Toast.makeText(
                            this,
                            R.string.qr_code_copied,
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                .setNegativeButton(R.string.close, null)
            if (singleUrl != null) {
                builder.setNeutralButton(R.string.qr_code_open_link) { _, _ ->
                    openQrUrl(singleUrl)
                }
            }
        } else {
            builder
                .setTitle(getString(R.string.qr_codes_found_title, results.size))
                .setNeutralButton(R.string.qr_code_copy_all) { _, _ ->
                    val combined = results.joinToString("\n\n")
                    if (copyTextToClipboard(getString(R.string.qr_code_dialog_title), combined)) {
                        android.widget.Toast.makeText(
                            this,
                            R.string.qr_codes_copied_all,
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                .setPositiveButton(R.string.ok, null)
        }

        builder.showThemed()
    }

    private fun openQrUrl(url: String) {
        try {
            val intent = android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(url)
            )
            startActivity(intent)
        } catch (_: Exception) {
            android.widget.Toast.makeText(
                this,
                R.string.qr_code_open_link_failed,
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }
}
