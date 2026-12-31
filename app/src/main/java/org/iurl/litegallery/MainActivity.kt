package org.iurl.litegallery

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import org.iurl.litegallery.databinding.ActivityMainBinding
import org.iurl.litegallery.theme.ThemeColorResolver
import org.iurl.litegallery.theme.ThemeVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    
    private lateinit var binding: ActivityMainBinding
    private lateinit var folderAdapter: FolderAdapter
    private lateinit var headerAdapter: HomeOverviewAdapter
    private lateinit var folderConcatAdapter: ConcatAdapter
    private lateinit var mediaScanner: MediaScanner
    private var permissionsGrantedOnStart = false
    private var isLoadingFolders = false
    private var lastUserRefreshAtMs = 0L
    private var currentHomeSortOrder: String = HomeFolderSorter.DEFAULT_SORT_ORDER
    private val usesCustomOrder get() = currentHomeSortOrder == HomeFolderSorter.SORT_CUSTOM
    private var currentHomeFolders: List<MediaFolder> = emptyList()
    private var folderRules = HomeFolderRules.EMPTY
    private var preferenceJob: Job? = null
    private var folderActions: HomeFolderActions? = null
    private var mediaIndexSyncJob: Job? = null
    private var folderJob: Job? = null
    private var accessScope: LocalMediaAccess? = null
    private var recheckSelection = false
    private var homeTransformJob: Job? = null
    private var searchMenuItem: MenuItem? = null
    private var searchView: SearchView? = null
    private var suppressSearchEvents = false
    private var currentHomeSearchName = ""
    private var currentHomeFilters = SearchFilterState()
    private var homeDisplayGeneration = 0
    private var currentHomeIndexedMediaTotalCount = 0

    private var folderSearch = false
    private val filterChips by lazy(LazyThreadSafetyMode.NONE) {
        SearchFilterUi.inflateChips(
            this, binding.searchChipsStub, current = { currentHomeFilters },
            change = {
                currentHomeFilters = it
                updateHomeSearchChips()
            },
            clear = { clearHomeSearch(collapseSearchView = false) }
        )
    }
    private val scopeChip by lazy(LazyThreadSafetyMode.NONE) {
        SearchFilterUi.insertChip(filterChips.searchTypeChip) {
            folderSearch = !folderSearch
            updateHomeSearchChips()
            filterHomeFolders()
        }
    }
    private val moreFilters by lazy(LazyThreadSafetyMode.NONE) {
        SearchFilterUi.insertChip(filterChips.searchDateChip) {
            val folders = currentHomeFolders.filterNot { MediaSourceRegistry.isManaged(it.path) }
            SearchFilterUi.showDetails(this, currentHomeFilters.details, folders) {
                currentHomeFilters = currentHomeFilters.withDetails(it)
                updateHomeSearchChips()
            }
        }
    }
    private val submitChip by lazy(LazyThreadSafetyMode.NONE) {
        SearchFilterUi.insertChip(filterChips.searchTypeChip) {
            searchView?.let(::submitHomeSearchFromView)
        }.apply { setText(R.string.search) }
    }
    
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasStoragePermissions()) {
            permissionsGrantedOnStart = true
            loadMediaFolders()
        } else {
            showPermissionRequired()
        }
    }

    private val folderViewLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        collapseHomeSearchIfNeeded()
        val data = result.data
        val hasMediaChanged = result.resultCode == RESULT_OK &&
            data?.getBooleanExtra(MediaViewerActivity.RESULT_MEDIA_CHANGED, false) == true
        if (hasMediaChanged && hasStoragePermissions()) {
            loadMediaFolders()
        }
    }

    private val trashBinLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        collapseHomeSearchIfNeeded()
        val data = result.data
        val hasMediaChanged = result.resultCode == RESULT_OK &&
            data?.getBooleanExtra(MediaViewerActivity.RESULT_MEDIA_CHANGED, false) == true
        if (hasMediaChanged && hasStoragePermissions()) {
            loadMediaFolders(showBlockingLoading = false)
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        val startedAt = SystemClock.elapsedRealtime()
        // Apply theme pack before setting content view
        ThemeHelper.applyTheme(this)
        ThemeHelper.applyPackTheme(this, ThemeVariant.NoActionBar)

        super.onCreate(savedInstanceState)
        ThemeHelper.captureCustomThemeGeneration(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Handle window insets for navigation bar
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
        binding.root.setOnApplyWindowInsetsListener { view, insets ->
            val navigationInsets = insets.getInsets(android.view.WindowInsets.Type.navigationBars())
            val statusInsets = insets.getInsets(android.view.WindowInsets.Type.statusBars())
            // Apply padding to prevent navigation bar overlap
            view.setPadding(0, statusInsets.top, 0, navigationInsets.bottom)
            insets
        }

        setSupportActionBar(binding.toolbar)
        ThemeHelper.applyRuntimeCustomColors(this)
        
        // Track current pack so onResume can detect changes from Settings/Picker
        currentPackKey = ThemeHelper.getCurrentPack(this).key

        mediaScanner = MediaScanner(this)
        loadHomeSortOrderPreference()
        setupRecyclerView()
        binding.recyclerView.timeFirstThumbnail("coverMs", startedAt)
        setupSwipeRefresh()
        SearchFilterUi.bindClearButton(binding.homeClearFiltersStub) {
            clearHomeSearch(collapseSearchView = false)
        }
        
        LocalVolumeChanges.observe(this) { _, _, resumed ->
            clearHomeCache()
            if (resumed && hasStoragePermissions()) loadMediaFolders()
        }
        checkPermissionsAndLoad()
    }

    override fun onDestroy() {
        homeTransformJob?.cancel()
        mediaIndexSyncJob?.cancel()
        super.onDestroy()
    }
    
    private var currentPackKey: String? = null

    override fun onPause() {
        folderActions?.dismiss()
        recheckSelection = accessScope == LocalMediaAccess.LIMITED
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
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

        collapseHomeSearchIfNeeded()

        val homeSortOrderChanged = loadHomeSortOrderPreference()
        if (homeSortOrderChanged) updateHomeSortIndicator()

        // Check permissions again when returning from settings
        val scope = LocalMediaAccess.scope(this)
        if (accessScope != null && (scope != accessScope || recheckSelection)) {
            clearHomeCache()
        }
        recheckSelection = false
        if (scope == LocalMediaAccess.NONE) {
            // If permissions were granted on start but now failing, try once more after a delay
            if (permissionsGrantedOnStart) {
                android.util.Log.d("MainActivity", "Permissions were granted on start but failing now, retrying...")
                binding.root.postDelayed({
                    if (hasStoragePermissions()) {
                        loadMediaFolders()
                    } else {
                        showPermissionRequired()
                    }
                }, 100)
            } else {
                showPermissionRequired()
            }
        } else if (currentHomeFolders.isEmpty()) {
            loadMediaFolders()
            cleanupExpiredTrashInBackground()
        } else {
            if (homeSortOrderChanged) {
                // Settings import can switch the mode while the home screen is paused.
                if (usesCustomOrder) retryFolderRules() else {
                    folderRules = folderRules.copy(ranks = emptyMap())
                    applyHomeDisplayTransform(scrollToTop = false)
                }
            }
            synchronizeMediaIndexInBackground()
            cleanupExpiredTrashInBackground()
        }
    }
    
    private fun checkPermissionsAndLoad() {
        if (hasStoragePermissions()) {
            permissionsGrantedOnStart = true
            loadMediaFolders()
        } else {
            requestStoragePermissions()
        }
    }
    
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        searchMenuItem = menu.findItem(R.id.action_search)
        setupSearchMenuItem(searchMenuItem)
        return true
    }
    
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_manage_hidden -> {
                manageHiddenFolders()
                true
            }
            R.id.action_settings -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            }
            R.id.action_timeline -> {
                MediaCategories.month(this) { range -> openCategory(SearchFilterState(dateRange = range)) }
                true
            }
            R.id.action_album_library -> {
                folderViewLauncher.launch(AlbumLibraryActivity.createIntent(this, currentHomeIndexedMediaTotalCount))
                true
            }
            R.id.action_saved_searches -> {
                SavedSearchUi(this).browse { row, rule ->
                    folderViewLauncher.launch(GlobalSearchResultsActivity.savedIntent(
                        this, row.name, rule, currentHomeIndexedMediaTotalCount
                    ))
                }
                true
            }
            R.id.action_favorites -> {
                folderViewLauncher.launch(GlobalSearchResultsActivity.favoritesIntent(this))
                true
            }
            R.id.action_trash_bin -> {
                trashBinLauncher.launch(Intent(this, TrashBinActivity::class.java))
                true
            }
            R.id.action_refresh -> {
                refreshFromUserAction(fromSwipeRefresh = false)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
    
    private fun setupRecyclerView() {
        headerAdapter = HomeOverviewAdapter(
            onSortClick = ::showHomeSortDialog,
            onMediaClick = { type ->
                val submittedAt = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
                openGlobalSearchResultsIfReady(submittedAt, "", SearchFilterState(typeFilter = type))
            },
            onFoldersClick = ::openFolderSearch,
            onManageHidden = ::manageHiddenFolders,
            onLargeFiles = {
                MediaCategories.largeFiles(this) { range -> openCategory(SearchFilterState(sizeRangeBytes = range)) }
            }
        )
        updateHomeSortIndicator()

        folderAdapter = FolderAdapter(onFolderActions = ::showFolderActions) { folder ->
            val source = MediaSourceRegistry.forPath(folder.path)
            if (source == null && (folderRules.hiddenUnavailable || folder.path in folderRules.hidden)) {
                return@FolderAdapter
            }
            if (source != null) {
                startActivity(source.browseIntent(this))
            } else {
                val intent = Intent(this, FolderViewActivity::class.java).apply {
                    putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder.path)
                    putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, folder.name)
                }
                folderViewLauncher.launch(intent)
            }
        }

        folderConcatAdapter = ConcatAdapter(headerAdapter, folderAdapter)
        showFolderAdapter()
    }

    private fun actions() = folderActions ?: HomeFolderActions(
        this, binding.root, ::saveFolderEdit, ::retryFolderRules
    ).also { folderActions = it }

    private fun canEditFolders() = !isLoadingFolders && preferenceJob?.isActive != true &&
        accessScope != null && accessScope != LocalMediaAccess.NONE && accessScope == LocalMediaAccess.scope(this)

    private fun showFolderActions(folder: MediaFolder) {
        if (!canEditFolders() || folderRules.hiddenUnavailable || folder.path in folderRules.hidden ||
            folder.pinned != (folder.path in folderRules.pinned) || !HomeFolderPreferences.eligible(folder.path)
        ) return
        actions().show(folder)
    }

    private fun manageHiddenFolders() {
        if (!canEditFolders()) {
            val message = if (hasStoragePermissions()) R.string.folder_wait else R.string.permission_required
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            return
        }
        actions().manage(currentHomeFolders, folderRules)
    }

    private fun saveFolderEdit(edit: FolderEdit) {
        if (!canEditFolders()) return
        val path = when (edit) {
            is FolderEdit.Pin -> edit.path
            is FolderEdit.Hide -> edit.path
            FolderEdit.ResetHidden -> null
        }
        if (path != null && (folderRules.hiddenUnavailable ||
                currentHomeFolders.none { it.path == path && !it.indexing })) return
        if (edit == FolderEdit.ResetHidden && !folderRules.hiddenUnavailable) return
        val scope = accessScope
        val custom = usesCustomOrder
        preferenceJob = lifecycleScope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    HomeFolderPreferences.save(applicationContext, edit, custom)
                }
                if (scope != accessScope || scope != LocalMediaAccess.scope(this@MainActivity)) return@launch
                folderRules = updated
                applyHomeDisplayTransform(scrollToTop = edit is FolderEdit.Pin)
                if (edit is FolderEdit.Hide && edit.hidden && lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) {
                    actions().offerUndo(edit.path)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val message = if (edit is FolderEdit.Pin) R.string.folder_pin_save_failed else R.string.folder_hide_save_failed
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun retryFolderRules() {
        if (!canEditFolders()) return
        val scope = accessScope
        preferenceJob = lifecycleScope.launch {
            val updated = loadFolderRules()
            if (scope != accessScope || scope != LocalMediaAccess.scope(this@MainActivity)) return@launch
            folderRules = updated
            applyHomeDisplayTransform(scrollToTop = false)
            if (updated.hiddenUnavailable) {
                Toast.makeText(this@MainActivity, R.string.folder_hidden_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showFolderAdapter() {
        if (binding.recyclerView.adapter === folderConcatAdapter) return
        val gridManager = GridLayoutManager(this@MainActivity, GRID_SPAN_COUNT).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    return if (position < headerAdapter.itemCount) GRID_SPAN_COUNT else 1
                }
            }
        }

        binding.recyclerView.apply {
            adapter = folderConcatAdapter
            layoutManager = gridManager
        }
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.setOnRefreshListener {
            refreshFromUserAction(fromSwipeRefresh = true)
        }
        binding.swipeRefresh.setColorSchemeColors(
            ThemeColorResolver.resolveColor(this, com.google.android.material.R.attr.colorPrimary),
        )
    }

    private fun setupSearchMenuItem(item: MenuItem?) {
        val view = item?.actionView as? SearchView ?: return
        searchView = view
        view.queryHint = getString(R.string.search_hint_global_media)
        view.maxWidth = Int.MAX_VALUE
        view.setIconifiedByDefault(false)
        view.setSubmitButtonEnabled(false)
        view.imeOptions = EditorInfo.IME_ACTION_SEARCH
        view.findViewById<View>(androidx.appcompat.R.id.search_mag_icon)?.setOnClickListener {
            submitHomeSearchFromView(view)
        }
        view.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                if (suppressSearchEvents) return true
                submitHomeSearchFromView(view)
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                if (suppressSearchEvents) return true
                currentHomeSearchName = newText.orEmpty()
                updateHomeSearchChips()
                if (folderSearch) filterHomeFolders()
                return true
            }
        })
        view.setOnCloseListener {
            searchMenuItem?.collapseActionView()
            true
        }
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                binding.searchFilterRow.visibility = View.VISIBLE
                updateHomeSearchChips()
                focusHomeSearch(view)
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                binding.searchFilterRow.visibility = View.GONE
                clearHomeSearch(collapseSearchView = false)
                return true
            }
        })
    }

    private fun focusHomeSearch(view: SearchView) {
        view.post {
            if (searchView !== view || searchMenuItem?.isActionViewExpanded != true) return@post
            view.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(view.findFocus() ?: view, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun openFolderSearch() {
        val item = searchMenuItem ?: return
        val view = searchView ?: return
        if (!item.isActionViewExpanded) {
            folderSearch = true
            if (!item.expandActionView()) folderSearch = false
            return
        }
        if (!folderSearch) {
            // A file name or media filter should not hide folders on entry.
            clearHomeSearch(collapseSearchView = false)
            folderSearch = true
            updateHomeSearchChips()
        }
        focusHomeSearch(view)
    }

    private fun submitHomeSearchFromView(view: SearchView) {
        val trace = if (BuildConfig.PERF_TRACE && !folderSearch && hasAnyHomeSearchInput()) {
            GalleryTrace.start(GalleryTrace.BATCH, GalleryTrace.THUMB)
        } else 0
        val submittedAt = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
        currentHomeSearchName = view.query?.toString().orEmpty()
        if (folderSearch) {
            filterHomeFolders()
        } else if (openGlobalSearchResultsIfReady(submittedAt, currentHomeSearchName, currentHomeFilters, trace)) {
            // The results window takes focus. Avoid starting an IME transition in the
            // outgoing window as well. Returning here already collapses the search.
            return
        }
        view.clearFocus()
    }

    private fun clearHomeSearch(collapseSearchView: Boolean) {
        val restoreFolders = folderSearch
        if (binding.searchFilterRow.visibility != View.VISIBLE) folderSearch = false
        currentHomeSearchName = ""
        currentHomeFilters = SearchFilterState()

        suppressSearchEvents = true
        searchView?.setQuery("", false)
        searchView?.clearFocus()
        suppressSearchEvents = false

        updateHomeSearchChips()
        if (restoreFolders) filterHomeFolders()
        if (collapseSearchView) {
            searchMenuItem?.collapseActionView()
        }
    }

    private fun filterHomeFolders() {
        if (accessScope != null && currentHomeFolders.isNotEmpty()) {
            applyHomeDisplayTransform(scrollToTop = true)
        }
    }

    private fun updateHomeSearchChips() {
        searchView?.queryHint = getString(if (folderSearch) R.string.search_folders_hint else R.string.search_hint_global_media)
        if (binding.searchFilterRow.visibility != View.VISIBLE) return
        scopeChip.setText(if (folderSearch) R.string.search_scope_folders else R.string.global_search_title)
        submitChip.visibility = if (!folderSearch && hasAnyHomeSearchInput()) View.VISIBLE else View.GONE
        val mediaOnly = if (folderSearch) View.GONE else View.VISIBLE
        filterChips.searchTypeChip.visibility = mediaOnly
        filterChips.searchDateChip.visibility = mediaOnly
        filterChips.searchSizeChip.visibility = mediaOnly
        moreFilters.visibility = mediaOnly
        moreFilters.text = SearchFilterUi.moreLabel(this, currentHomeFilters.details)
        SearchFilterUi.updateChips(filterChips, currentHomeFilters, hasAnyHomeSearchInput())
    }

    private fun hasAnyHomeSearchInput(): Boolean =
        currentHomeSearchName.isNotBlank() ||
            currentHomeFilters.hasFilters

    private fun openCategory(filters: SearchFilterState) {
        if (hasStoragePermissions()) {
            folderViewLauncher.launch(GlobalSearchResultsActivity.categoryIntent(
                this, filters, currentHomeIndexedMediaTotalCount))
        } else android.widget.Toast.makeText(this, R.string.permission_required, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun openGlobalSearchResultsIfReady(
        submittedAt: Long,
        name: String,
        filters: SearchFilterState,
        trace: Int = 0
    ): Boolean {
        if (!HomeSearchQueryFactory.canSubmit(name, filters)) {
            android.widget.Toast.makeText(
                this,
                R.string.search_global_media_prompt_subtitle,
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return false
        }

        val intent = GlobalSearchResultsActivity.createIntent(
            context = this,
            nameQuery = name,
            filters = filters,
            indexedMediaTotalCount = currentHomeIndexedMediaTotalCount
        )
        if (BuildConfig.PERF_TRACE && trace != 0) intent.putExtra(GalleryTrace.EXTRA, trace)
        if (BuildConfig.DEBUG) intent.putExtra(GlobalSearchResultsActivity.DEBUG_HOME_START, submittedAt)
        folderViewLauncher.launch(intent)
        return true
    }

    private fun collapseHomeSearchIfNeeded() {
        val shouldCollapse = searchMenuItem?.isActionViewExpanded == true ||
            binding.searchFilterRow.visibility == View.VISIBLE ||
            hasAnyHomeSearchInput()
        if (!shouldCollapse) return
        val item = searchMenuItem
        if (item?.isActionViewExpanded == true) {
            item.collapseActionView()
        } else {
            binding.searchFilterRow.visibility = View.GONE
            clearHomeSearch(collapseSearchView = false)
        }
        restoreHomeSearchMenuIcon()
    }

    private fun restoreHomeSearchMenuIcon() {
        searchMenuItem?.isVisible = true
        binding.toolbar.post {
            searchMenuItem?.isVisible = true
            invalidateOptionsMenu()
        }
    }

    private fun refreshFromUserAction(fromSwipeRefresh: Boolean) {
        if (!hasStoragePermissions()) {
            if (fromSwipeRefresh) {
                binding.swipeRefresh.isRefreshing = false
            }
            showPermissionRequired()
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastUserRefreshAtMs < REFRESH_THROTTLE_MS) {
            if (fromSwipeRefresh) {
                binding.swipeRefresh.isRefreshing = false
            }
            return
        }
        lastUserRefreshAtMs = now

        val showBlockingLoading = !fromSwipeRefresh && currentHomeFolders.isEmpty()
        loadMediaFolders(showBlockingLoading = showBlockingLoading, fromSwipeRefresh = fromSwipeRefresh)
    }
    
    private fun hasStoragePermissions() = LocalMediaAccess.scope(this) != LocalMediaAccess.NONE
    
    private fun requestStoragePermissions() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            // Android 13+: request media-only permissions by default.
            val imagesPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            val videosPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            
            if (!imagesPermission || !videosPermission) {
                android.util.Log.d("MainActivity", "Requesting Android 13+ media permissions")
                requestRegularPermissions()
            } else {
                loadMediaFolders()
            }
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val hasReadStorage = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            if (!hasReadStorage) {
                requestRegularPermissions()
            } else {
                loadMediaFolders()
            }
        } else {
            requestRegularPermissions()
        }
    }
    
    private fun requestRegularPermissions() {
        val sdkInt = android.os.Build.VERSION.SDK_INT
        val permissions = when {
            sdkInt >= 34 -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            sdkInt >= android.os.Build.VERSION_CODES.TIRAMISU -> {
                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO
                )
            }
            sdkInt >= android.os.Build.VERSION_CODES.Q -> {
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            else -> {
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            }
        }
        
        permissionLauncher.launch(permissions)
    }
    
    private suspend fun loadFolderRules(custom: Boolean = usesCustomOrder): HomeFolderRules {
        return try {
            withContext(Dispatchers.IO) { HomeFolderPreferences.load(applicationContext, custom) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val prefs = PreferenceManager.getDefaultSharedPreferences(this)
            if (prefs.getBoolean(HOME_HAS_HIDDEN, false) || folderRules.hidden.isNotEmpty() || folderRules.hiddenUnavailable) {
                // Keep local folders out of both previews and final results until recovery.
                HomeFolderRules(hiddenUnavailable = true)
            } else {
                val message = if (custom) R.string.folder_order_read_failed else R.string.folder_pin_read_failed
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                folderRules
            }
        }
    }

    private fun loadMediaFolders(
        showBlockingLoading: Boolean = true,
        fromSwipeRefresh: Boolean = false
    ) {
        if (isLoadingFolders) {
            if (fromSwipeRefresh) {
                binding.swipeRefresh.isRefreshing = false
            }
            return
        }

        if (showBlockingLoading) {
            binding.progressBar.visibility = View.VISIBLE
            binding.emptyView.visibility = View.GONE
            binding.recyclerView.visibility = View.GONE
        } else if (fromSwipeRefresh) {
            binding.swipeRefresh.isRefreshing = true
        }

        folderActions?.dismiss()
        isLoadingFolders = true
        accessScope = LocalMediaAccess.scope(this)
        folderJob = lifecycleScope.launch {
            try {
                preferenceJob?.join()
                // One read, in parallel with the existing scan. Both publications await it.
                val custom = usesCustomOrder
                val rules = if (custom || HomeFolderPreferences.needsRead(this@MainActivity)) {
                    async { loadFolderRules(custom) }
                } else null
                // A previous preview cannot identify the current partial selection.
                val allowPreview = currentHomeFolders.isEmpty() && accessScope?.fullLibrary == true
                val (sourceEntries, firstScan) = withContext(Dispatchers.IO) {
                    val entries = MediaSourceRegistry.all().mapNotNull { it.homeEntry(this@MainActivity) }
                    // Only a new library should start indexing ahead of the first UI traversal.
                    // An early cached result can compete with the first shortcut tap for a frame.
                    val folders = if (allowPreview && !MediaIndexDatabase.hasDatabaseFile(this@MainActivity)) {
                        scanWithHomePreviews(entries, rules)
                    } else null
                    entries to folders
                }
                val scannedFolders = when {
                    firstScan != null -> firstScan
                    allowPreview -> scanWithHomePreviews(sourceEntries, rules)
                    else -> mediaScanner.scanMediaFolders()
                }
                val loaded = rules?.await() ?: HomeFolderRules.EMPTY
                folderRules = when {
                    !custom && usesCustomOrder -> loadFolderRules()
                    custom && !usesCustomOrder -> loaded.copy(ranks = emptyMap())
                    else -> loaded
                }
                if (!hasStoragePermissions() || accessScope != LocalMediaAccess.scope(this@MainActivity)) {
                    clearHomeCache()
                    showPermissionRequired()
                    return@launch
                }
                currentHomeFolders = scannedFolders + sourceEntries
                val overviewStats = buildOverviewStats(scannedFolders)
                currentHomeIndexedMediaTotalCount = overviewStats.totalItems

                headerAdapter.submitStats(overviewStats)
                applyHomeDisplayTransform(scrollToTop = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.progressBar.visibility = View.GONE
                showHomeEmptyState(noResultsFromSearch = false)
                binding.recyclerView.visibility = View.GONE
            } finally {
                if (coroutineContext[Job] == folderJob) {
                    isLoadingFolders = false
                    binding.swipeRefresh.isRefreshing = false
                }
            }
        }
    }

    private suspend fun scanWithHomePreviews(
        sourceEntries: List<MediaFolder>,
        rules: Deferred<HomeFolderRules>?
    ) = coroutineScope {
        val preview = launch(Dispatchers.Main.immediate) {
            val previewRules = rules?.await() ?: HomeFolderRules.EMPTY
            mediaScanner.folderPreviews.collect { folders ->
                if (folders.isEmpty() || accessScope != LocalMediaAccess.scope(this@MainActivity)) return@collect
                folderRules = previewRules
                currentHomeFolders = folders + sourceEntries
                headerAdapter.submitStats(null)
                applyHomeDisplayTransform(scrollToTop = false)
            }
        }
        try {
            mediaScanner.scanMediaFolders()
        } finally {
            preview.cancel()
        }
    }

    private fun clearHomeCache() {
        folderActions?.dismiss()
        folderRules = HomeFolderRules.EMPTY
        headerAdapter.submitFolderNotice(0)
        homeTransformJob?.cancel()
        mediaIndexSyncJob?.cancel()
        folderJob?.cancel()
        isLoadingFolders = false
        binding.recyclerView.visibility = View.GONE
        accessScope = null
        currentHomeFolders = emptyList()
        currentHomeIndexedMediaTotalCount = 0
        folderAdapter.submitList(null)
        headerAdapter.submitStats(null)
        FolderMediaRepository.clear()
        MediaMetadataCache.clear()
    }
    
    private fun showPermissionRequired() {
        binding.swipeRefresh.isRefreshing = false
        binding.progressBar.visibility = View.GONE
        binding.emptyView.apply {
            visibility = View.VISIBLE
            setOnClickListener {
                requestStoragePermissions()
            }
        }
        binding.homeEmptyTitleTextView.setText(R.string.permission_required)
        binding.homeEmptySubtitleTextView.setText(R.string.grant_permission)
        binding.homeClearFiltersStub.visibility = View.GONE
        binding.recyclerView.visibility = View.GONE
    }

    private fun cleanupExpiredTrashInBackground() {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                TrashBinStore.cleanupExpiredTrash(this@MainActivity)
            }

            if (result.removedScannerPaths.isNotEmpty()) {
                result.removedScannerPaths.forEach { oldPath ->
                    android.media.MediaScannerConnection.scanFile(
                        this@MainActivity,
                        arrayOf(oldPath),
                        null
                    ) { _, _ -> }
                }
            }
        }
    }

    private fun synchronizeMediaIndexInBackground() {
        if (!::mediaScanner.isInitialized || isLoadingFolders) return
        if (mediaIndexSyncJob?.isActive == true) return

        mediaIndexSyncJob = lifecycleScope.launch {
            runCatching { mediaScanner.synchronizeMediaIndexIfNeeded() }
        }
    }

    private fun arrangeHomeFolders() {
        val source = currentHomeFolders
        fun ready() = canEditFolders() && !folderRules.hiddenUnavailable && source === currentHomeFolders &&
            searchMenuItem?.isActionViewExpanded != true && binding.searchFilterRow.visibility != View.VISIBLE
        if (!ready()) {
            Toast.makeText(this, R.string.folder_order_wait, Toast.LENGTH_SHORT).show()
            return
        }
        actions().arrange(source, currentHomeSortOrder, ::ready) { draft ->
            val scope = accessScope
            preferenceJob = lifecycleScope.launch {
                val updated = try {
                    withContext(Dispatchers.IO) { HomeFolderPreferences.saveOrder(applicationContext, draft) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, R.string.folder_order_save_failed, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (accessScope != scope || scope != LocalMediaAccess.scope(this@MainActivity)) return@launch
                folderRules = updated
                selectHomeSortOrder(HomeFolderSorter.SORT_CUSTOM)
            }
        }
    }

    private fun selectHomeSortOrder(order: String) {
        currentHomeSortOrder = order
        if (!usesCustomOrder && folderRules.ranks.isNotEmpty()) folderRules = folderRules.copy(ranks = emptyMap())
        persistHomeSortOrder()
        updateHomeSortIndicator()
        applyHomeDisplayTransform(scrollToTop = true)
    }

    private fun showHomeSortDialog() {
        if (preferenceJob?.isActive == true) {
            Toast.makeText(this, R.string.folder_wait, Toast.LENGTH_SHORT).show()
            return
        }
        val sortOptions = arrayOf(
            getString(R.string.sort_by_date_desc),
            getString(R.string.sort_by_date_asc),
            getString(R.string.sort_by_name_asc),
            getString(R.string.sort_by_name_desc),
            getString(R.string.sort_by_size_desc),
            getString(R.string.sort_by_size_asc),
            getString(R.string.folder_order_custom)
        )
        val sortValues = arrayOf(
            HomeFolderSorter.SORT_DATE_DESC,
            HomeFolderSorter.SORT_DATE_ASC,
            HomeFolderSorter.SORT_NAME_ASC,
            HomeFolderSorter.SORT_NAME_DESC,
            HomeFolderSorter.SORT_SIZE_DESC,
            HomeFolderSorter.SORT_SIZE_ASC,
            HomeFolderSorter.SORT_CUSTOM
        )
        val currentIndex = sortValues.indexOf(currentHomeSortOrder).takeIf { it >= 0 } ?: 0

        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.sort)
            .setSingleChoiceItems(sortOptions, currentIndex) { dialog, which ->
                dialog.dismiss()
                val selected = sortValues[which]
                if (selected == HomeFolderSorter.SORT_CUSTOM) arrangeHomeFolders()
                else selectHomeSortOrder(selected)
            }
            .setNegativeButton(R.string.cancel, null)
            .showThemed()
    }

    private fun android.app.AlertDialog.Builder.showThemed(): android.app.AlertDialog {
        val dialog = create()
        dialog.show()
        ThemeHelper.applyRuntimeCustomColors(dialog)
        return dialog
    }

    private fun applyHomeDisplayTransform(scrollToTop: Boolean) {
        homeTransformJob?.cancel()
        val generation = ++homeDisplayGeneration

        val sourceFolders = currentHomeFolders
        val rules = folderRules
        val name = if (folderSearch) NameMatcher.normalizePattern(currentHomeSearchName) else ""
        val query = if (name.isEmpty()) null else FolderSearchQuery(name, NameMatcher.compile(name))
        val sortOrder = currentHomeSortOrder
        binding.progressBar.visibility = View.GONE
        showFolderAdapter()

        if (sourceFolders.size > HOME_BACKGROUND_THRESHOLD) {
            homeTransformJob = lifecycleScope.launch {
                val folders = withContext(Dispatchers.Default) {
                    buildHomeDisplayFolders(sourceFolders, sortOrder, query, rules)
                }
                if (generation != homeDisplayGeneration) return@launch
                renderHomeFolders(folders, scrollToTop)
            }
        } else {
            renderHomeFolders(buildHomeDisplayFolders(sourceFolders, sortOrder, query, rules), scrollToTop)
        }
    }

    private data class HomeDisplay(val folders: List<MediaFolder>, val notice: Int)

    private fun buildHomeDisplayFolders(
        sourceFolders: List<MediaFolder>,
        sortOrder: String,
        query: FolderSearchQuery?,
        rules: HomeFolderRules
    ): HomeDisplay {
        val visible = rules.visible(sourceFolders)
        val notice = when {
            rules.hiddenUnavailable -> R.string.folder_hidden_unavailable
            visible.size < sourceFolders.size && visible.all { MediaSourceRegistry.isManaged(it.path) } ->
                R.string.folder_all_hidden
            else -> 0
        }
        val filtered = HomeFolderFilter.apply(visible, query)
        return HomeDisplay(HomeFolderSorter.sort(filtered, sortOrder, rules.pinned, rules.ranks), notice)
    }

    private fun renderHomeFolders(display: HomeDisplay, scrollToTop: Boolean = false) {
        showFolderAdapter()
        binding.progressBar.visibility = View.GONE
        headerAdapter.submitFolderNotice(display.notice)
        val folders = display.folders
        if (folders.isEmpty() && display.notice == 0) {
            if (folderSearch && isLoadingFolders && currentHomeFolders.any { it.indexing }) {
                folderAdapter.submitList(null)
                return
            }
            folderAdapter.submitList(null)
            showHomeEmptyState(noResultsFromSearch = folderSearch && currentHomeSearchName.isNotBlank())
            binding.recyclerView.visibility = View.GONE
            return
        }

        binding.emptyView.visibility = View.GONE
        binding.recyclerView.visibility = View.VISIBLE
        folderAdapter.submitList(folders) {
            if (scrollToTop) binding.recyclerView.scrollToPosition(0)
        }
    }

    private fun showHomeEmptyState(noResultsFromSearch: Boolean) {
        binding.emptyView.setOnClickListener(null)
        binding.homeEmptyTitleTextView.setText(
            if (noResultsFromSearch) R.string.search_no_folders else R.string.no_media_folders
        )
        binding.homeEmptySubtitleTextView.setText(
            if (noResultsFromSearch) R.string.search_clear_filters else R.string.tap_to_scan_media
        )
        binding.homeClearFiltersStub.visibility = if (noResultsFromSearch) View.VISIBLE else View.GONE
        binding.emptyView.visibility = View.VISIBLE
    }

    private fun loadHomeSortOrderPreference(): Boolean {
        val previousSortOrder = currentHomeSortOrder
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        currentHomeSortOrder = HomeFolderSorter.parseSortOrder(
            prefs.getString(PREF_HOME_FOLDER_SORT_ORDER, HomeFolderSorter.DEFAULT_SORT_ORDER)
        )
        return currentHomeSortOrder != previousSortOrder
    }

    private fun persistHomeSortOrder() {
        PreferenceManager.getDefaultSharedPreferences(this)
            .edit()
            .putString(PREF_HOME_FOLDER_SORT_ORDER, currentHomeSortOrder)
            .apply()
    }

    private fun updateHomeSortIndicator() {
        val label = homeSortOrderLabel()
        headerAdapter.submitSortIndicator(
            label = label,
            contentDescription = getString(R.string.folder_sort_content_description, label)
        )
    }

    private fun homeSortOrderLabel(sortOrder: String = currentHomeSortOrder): String {
        return when (sortOrder) {
            HomeFolderSorter.SORT_CUSTOM -> getString(R.string.folder_order_custom)
            HomeFolderSorter.SORT_DATE_DESC -> getString(R.string.folder_sort_chip_date_desc)
            HomeFolderSorter.SORT_DATE_ASC -> getString(R.string.folder_sort_chip_date_asc)
            HomeFolderSorter.SORT_NAME_ASC -> getString(R.string.folder_sort_chip_name_asc)
            HomeFolderSorter.SORT_NAME_DESC -> getString(R.string.folder_sort_chip_name_desc)
            HomeFolderSorter.SORT_SIZE_DESC -> getString(R.string.folder_sort_chip_size_desc)
            HomeFolderSorter.SORT_SIZE_ASC -> getString(R.string.folder_sort_chip_size_asc)
            else -> getString(R.string.folder_sort_chip_date_desc)
        }
    }

    private fun buildOverviewStats(scannedFolders: List<MediaFolder>): OverviewStats {
        var photos = 0
        var videos = 0
        var size = 0L
        for (folder in scannedFolders) {
            photos += folder.imageCount
            videos += folder.videoCount
            size += folder.totalSizeBytes
        }
        return OverviewStats(
            totalItems = photos + videos,
            totalPhotos = if (accessScope == LocalMediaAccess.VIDEOS) null else photos,
            totalVideos = if (accessScope == LocalMediaAccess.IMAGES) null else videos,
            totalFolders = scannedFolders.size,
            totalSizeBytes = size
        )
    }

    companion object {
        private const val REFRESH_THROTTLE_MS = 1_200L
        private const val HOME_BACKGROUND_THRESHOLD = 500
        private const val GRID_SPAN_COUNT = 2
        private const val PREF_HOME_FOLDER_SORT_ORDER = "home_folder_sort_order"
    }

}
