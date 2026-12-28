package org.iurl.litegallery

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.text.format.Formatter
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.iurl.litegallery.databinding.ActivityFolderViewBinding
import org.iurl.litegallery.theme.GradientHelper
import org.iurl.litegallery.theme.ThemeColorResolver
import org.iurl.litegallery.theme.ThemeVariant
import java.io.File
import kotlin.math.roundToInt

class GlobalSearchResultsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFolderViewBinding
    private lateinit var mediaAdapter: MediaAdapter
    private lateinit var groupedMediaAdapter: GroupedMediaAdapter
    private lateinit var mediaScanner: MediaScanner

    private var unfilteredMediaItems: List<MediaItemSkeleton> = emptyList()
    private var mediaItems: List<MediaItemSkeleton> = emptyList()
    private var currentViewMode: MediaAdapter.ViewMode = MediaAdapter.ViewMode.GRID
    private var currentSortOrder: String = "date_desc"
    private var currentGroupBy: FolderGroupBy = FolderGroupBy.NONE
    private var currentSearchName = ""
    private var appliedSearchTitle = ""
    private var indexedMediaTotalCount = 0
    private var currentSearchFilters = SearchFilterState()
    private var appliedSearchQuery: MediaSearchQuery? = null
    private var appliedSearchKey: SearchQueryKey? = null
    private var currentPackKey: String? = null
    private var sortMenuItem: MenuItem? = null
    private var searchMenuItem: MenuItem? = null
    private var searchView: SearchView? = null
    private var suppressSearchEvents = false
    private var expandSearchWithoutFocus = false
    private var isLoadingMediaItems = false
    private var canOpenPartialResults = false
    private var hasCompletedSearch = false
    private var lastSwipeRefreshAtMs = 0L
    private var loadJob: Job? = null
    private var transformJob: Job? = null
    private val moreFilters by lazy(LazyThreadSafetyMode.NONE) {
        SearchFilterUi.insertChip(binding.searchDateChip) {
            lifecycleScope.launch {
                val folders = try {
                    mediaScanner.getCachedMediaFolders()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                SearchFilterUi.showDetails(this@GlobalSearchResultsActivity, currentSearchFilters.details, folders) {
                    currentSearchFilters = currentSearchFilters.withDetails(it)
                    submitGlobalSearch(scrollToTop = true)
                }
            }
        }
    }
    private var resumeCheck: Job? = null
    private var loadedRevision = -1L
    private var volumesChanged = false
    private var accessScope: LocalMediaAccess? = null
    private var snapshotKey = FolderMediaRepository.newSearchKey()
    private var viewerRecovery: ViewerSearchRecovery? = null
    private var displayGeneration = 0
    private var fastScrollSections: List<FastScrollSection> = emptyList()
    private var lockedFastScrollRange = 0
    private var swipeRefreshEnabledBeforeFastScroll = true
    private var deferFastScrollerUntilFinalLoad = false
    private val metadataRequests by lazy(LazyThreadSafetyMode.NONE) {
        MediaMetadataRequests(lifecycleScope, mediaScanner::getCachedMediaByPaths, ::notifyMetadataLoaded)
    }

    private val mediaViewerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewerRecovery = null
        val data = result.data
        val hasMediaChanged = result.resultCode == RESULT_OK &&
            data?.getBooleanExtra(MediaViewerActivity.RESULT_MEDIA_CHANGED, false) == true
        if (!hasMediaChanged) return@registerForActivityResult

        FolderMediaRepository.invalidate(snapshotKey)
        setResult(
            RESULT_OK,
            Intent().apply {
                putExtra(MediaViewerActivity.RESULT_MEDIA_CHANGED, true)
            }
        )
        appliedSearchQuery?.let { loadSearchResults(it, showBlockingLoading = false) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val creatingAt = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
        ThemeHelper.applyTheme(this)
        ThemeHelper.applyPackTheme(this, ThemeVariant.NoActionBar)

        super.onCreate(savedInstanceState)
        ThemeHelper.captureCustomThemeGeneration(this)
        if (BuildConfig.DEBUG && savedInstanceState != null) intent.removeExtra(DEBUG_HOME_START)
        currentSearchName = savedInstanceState?.getString(EXTRA_NAME_QUERY)
            ?: intent.getStringExtra(EXTRA_NAME_QUERY).orEmpty()
        appliedSearchTitle = currentSearchName.trim()
        indexedMediaTotalCount = intent.getIntExtra(EXTRA_INDEXED_MEDIA_TOTAL_COUNT, 0)
        currentSearchFilters = SearchFilterState.restore(
            savedInstanceState?.getBundle(EXTRA_FILTERS) ?: intent.getBundleExtra(EXTRA_FILTERS)
        )
        currentPackKey = ThemeHelper.getCurrentPack(this).key

        mediaScanner = MediaScanner(this)
        loadViewModePreference()
        loadSortOrderPreference()
        loadGroupByPreference()
        savedInstanceState?.getString("sort")?.let { currentSortOrder = parseSortOrderPreference(it) }
        savedInstanceState?.getString("group")?.let { currentGroupBy = FolderGroupBy.fromPreference(it) }

        val initial = if (savedInstanceState == null) startInitialSearch() else null
        binding = ActivityFolderViewBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val inflatedAt = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finish()
            }
        })

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
        binding.root.setOnApplyWindowInsetsListener { view, insets ->
            val navigationInsets = insets.getInsets(android.view.WindowInsets.Type.navigationBars())
            val statusInsets = insets.getInsets(android.view.WindowInsets.Type.statusBars())
            view.setPadding(0, statusInsets.top, 0, navigationInsets.bottom)
            insets
        }

        setupToolbar()
        setupRecyclerView()
        setupSwipeRefresh()
        setupSearchFilters()
        setupFastScroller()
        ThemeHelper.applyRuntimeCustomColors(this)
        applyFolderHeroGradientAccent()
        binding.root.post { applyFolderHeroGradientAccent() }

        if (BuildConfig.DEBUG && savedInstanceState == null) {
            val homeStart = intent.getLongExtra(DEBUG_HOME_START, 0L)
            if (homeStart > 0) android.util.Log.i("SearchPerf",
                "run=$homeStart createMs=${creatingAt - homeStart} contentMs=${inflatedAt - homeStart} " +
                    "setupMs=${SystemClock.elapsedRealtime() - homeStart}")
        }
        LocalVolumeChanges.observe(this) { _, _, resumed ->
            resumeCheck?.cancel()
            clearDisplayedItems()
            indexedMediaTotalCount = 0
            volumesChanged = !resumed
            if (resumed) appliedSearchQuery?.let { loadSearchResults(it, true, true) }
        }
        if (hasAnySearchInput()) {
            submitGlobalSearch(scrollToTop = true, initial = initial)
        } else {
            showSearchPrompt()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("sort", currentSortOrder)
        outState.putString("group", currentGroupBy.preferenceValue)
        outState.putString(EXTRA_NAME_QUERY, currentSearchName)
        outState.putBundle(EXTRA_FILTERS, currentSearchFilters.save())
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (!isFinishing && !isChangingConfigurations) viewerRecovery?.ownerDestroyed()
        loadJob?.cancel()
        transformJob?.cancel()
        FolderMediaRepository.invalidate(snapshotKey)
        metadataRequests.clear()
        // Framework callbacks may still hold the stopped view hierarchy after destruction.
        binding.recyclerView.adapter = null
        mediaAdapter.releaseItems()
        groupedMediaAdapter.releaseItems()
        unfilteredMediaItems = emptyList()
        mediaItems = emptyList()
        fastScrollSections = emptyList()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        ThemeHelper.applyTheme(this)
        val newPackKey = ThemeHelper.getCurrentPack(this).key
        if (currentPackKey != null && currentPackKey != newPackKey) {
            recreate()
            return
        }
        currentPackKey = newPackKey
        if (ThemeHelper.checkAndRecreateForCustomThemeChange(this)) return
        applyFolderHeroGradientAccent()
        // The search itself waits for synchronization. Do not also start it on
        // first resume, especially for a selected-only grant with no reusable watermark.
        val previous = accessScope
        val scope = LocalMediaAccess.scope(this)
        accessScope = scope
        if (scope == LocalMediaAccess.NONE) {
            clearDisplayedItems()
            MediaMetadataCache.clear()
            finish()
            return
        }
        if (volumesChanged || previous != null && (scope != previous || scope.mustRefresh)) {
            volumesChanged = false
            val query = appliedSearchQuery
            indexedMediaTotalCount = 0
            MediaMetadataCache.clear()
            clearDisplayedItems()
            query?.let { loadSearchResults(it, showBlockingLoading = true, scrollToTop = true) }
        } else if (previous != null && !isLoadingMediaItems && appliedSearchQuery != null) {
            val version = displayGeneration
            resumeCheck?.cancel()
            resumeCheck = lifecycleScope.launch {
                try {
                    mediaScanner.synchronizeMediaIndexIfNeeded()
                    if (version == displayGeneration && loadedRevision != mediaScanner.publishedRevision) {
                        indexedMediaTotalCount = 0
                        appliedSearchQuery?.let { loadSearchResults(it, showBlockingLoading = false) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (version == displayGeneration) {
                        showSearchError()
                    }
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.global_search_menu, menu)
        sortMenuItem = menu.findItem(R.id.action_sort)
        searchMenuItem = menu.findItem(R.id.action_search)
        setupSearchMenuItem(searchMenuItem)
        updateSortIndicator()
        if (hasAnySearchInput()) {
            // Expansion clears the editor synchronously. Restore it in the same turn.
            // A posted write can discard a new submit after Android recreates the grid.
            suppressSearchEvents = true
            try {
                expandSearchWithoutFocus = true
                searchMenuItem?.expandActionView()
                searchView?.setQuery(currentSearchName, false)
                searchView?.clearFocus()
            } finally {
                suppressSearchEvents = false
            }
            updateSearchFilterChips()
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            R.id.action_view_mode -> {
                toggleViewMode()
                true
            }
            R.id.action_sort -> {
                showSortDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = ""
        }
        binding.folderEyebrowTextView.setText(R.string.global_search_eyebrow)
        bindSearchTitle()
        binding.folderHeroDivider.visibility = View.GONE
        binding.folderStatsTextView.visibility = View.GONE
        binding.groupStatusChip.setOnClickListener { showGroupDialog() }
        binding.sortStatusChip.setOnClickListener { showSortDialog() }
        updateGroupIndicator()
        updateSortIndicator()
    }

    private fun Int.withAlpha(alpha: Int): Int =
        (this and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun applyFolderHeroGradientAccent() {
        val gradient = GradientHelper.createForCurrentPack(this, binding.heroContainer.radius) ?: return
        val onGradient = ThemeColorResolver.resolveColor(
            this,
            com.google.android.material.R.attr.colorOnPrimary,
            Color.WHITE,
        )

        binding.folderHeroInnerLayout.background = gradient
        binding.folderHeroInnerLayout.setTag(R.id.tag_custom_theme_skip_subtree, true)
        binding.heroContainer.strokeWidth = 0
        binding.heroContainer.setCardBackgroundColor(Color.TRANSPARENT)
        binding.folderHeroDivider.setBackgroundColor(onGradient.withAlpha(0x33))
        binding.folderEyebrowTextView.setTextColor(onGradient)
        binding.folderTitleTextView.setTextColor(onGradient)
        binding.folderStatsTextView.setTextColor(onGradient)
    }

    private fun setupRecyclerView() {
        mediaAdapter = MediaAdapter(
            onMediaClick = { skeleton, position -> openMediaViewer(skeleton, position) },
            sourceBadgeLabelProvider = { skeleton -> sourceFolderLabel(skeleton) },
            sourceBadgeContentDescriptionProvider = { skeleton ->
                sourceFolderLabel(skeleton)?.let { getString(R.string.search_result_folder_content_description, it) }
            },
            onDetailedMetadataNeeded = { metadataRequests.request(it) }
        )
        groupedMediaAdapter = GroupedMediaAdapter(
            onMediaClick = { skeleton, mediaIndex -> openMediaViewer(skeleton, mediaIndex) },
            onDetailedMetadataNeeded = { metadataRequests.request(it) }
        )

        binding.recyclerView.apply {
            setHasFixedSize(true)
            setItemViewCacheSize(20)
            addOnScrollListener(createThumbnailPreloader())
            adapter = mediaAdapter
        }
        updateLayoutManager()
    }

    // Same request and the size the list really shows (read from a laid-out item): a preload
    // at any other size is decoded, and for network files downloaded, for nothing.
    private fun createThumbnailPreloader(): RecyclerViewPreloader<MediaItemSkeleton> =
        MediaThumbnails.preloader(Glide.with(this), binding.recyclerView) { position ->
            when (binding.recyclerView.adapter) {
                mediaAdapter -> mediaAdapter.currentList.getOrNull(position)
                groupedMediaAdapter -> (groupedMediaAdapter.currentList.getOrNull(position) as? FolderDisplayItem.Media)?.skeleton
                else -> null
            }
        }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.setOnRefreshListener {
            val now = SystemClock.elapsedRealtime()
            if (now - lastSwipeRefreshAtMs < SWIPE_REFRESH_THROTTLE_MS) {
                binding.swipeRefresh.isRefreshing = false
                return@setOnRefreshListener
            }
            lastSwipeRefreshAtMs = now
            val query = appliedSearchQuery
            if (query == null) {
                binding.swipeRefresh.isRefreshing = false
                showSearchPrompt()
            } else {
                loadSearchResults(query, showBlockingLoading = false)
            }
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
        suppressSearchEvents = true
        view.setQuery(currentSearchName, false)
        suppressSearchEvents = false
        view.findViewById<View>(androidx.appcompat.R.id.search_mag_icon)?.setOnClickListener {
            submitGlobalSearchFromView(view)
        }
        view.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                if (suppressSearchEvents) return true
                submitGlobalSearchFromView(view)
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                if (suppressSearchEvents) return true
                currentSearchName = newText.orEmpty()
                if (currentSearchName.isEmpty()) {
                    submitGlobalSearch(scrollToTop = true)
                    return true
                }
                updateSearchFilterChips()
                return true
            }
        })
        view.setOnCloseListener {
            if (view.query?.isNotEmpty() == true) {
                view.setQuery("", false)
            } else {
                finish()
            }
            true
        }
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                binding.searchFilterRow.visibility = View.VISIBLE
                updateSearchFilterChips()
                val shouldFocusSearch = !expandSearchWithoutFocus
                expandSearchWithoutFocus = false
                if (!shouldFocusSearch) {
                    view.clearFocus()
                }
                view.post {
                    if (searchView !== view || !item.isActionViewExpanded) return@post
                    if (shouldFocusSearch) {
                        view.requestFocus()
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        imm?.showSoftInput(view.findFocus() ?: view, InputMethodManager.SHOW_IMPLICIT)
                    } else {
                        view.clearFocus()
                        hideSearchKeyboard(view)
                    }
                }
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                finish()
                return false
            }
        })
    }

    private fun submitGlobalSearchFromView(view: SearchView) {
        currentSearchName = view.query?.toString().orEmpty()
        submitGlobalSearch(scrollToTop = true)
        view.clearFocus()
    }

    private fun hideSearchKeyboard(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun setupSearchFilters() {
        binding.searchTypeChip.setOnClickListener {
            val nextType = when (currentSearchFilters.typeFilter) {
                MediaTypeFilter.ALL -> MediaTypeFilter.IMAGES
                MediaTypeFilter.IMAGES -> MediaTypeFilter.VIDEOS
                MediaTypeFilter.VIDEOS -> MediaTypeFilter.ALL
            }
            currentSearchFilters = currentSearchFilters.withType(nextType)
            updateSearchFilterChips()
            submitGlobalSearch(scrollToTop = true)
        }
        binding.searchDateChip.setOnClickListener {
            SearchFilterUi.showDateRangeDialog(this, currentSearchFilters.dateRange) { range ->
                currentSearchFilters = currentSearchFilters.copy(dateRange = range)
                submitGlobalSearch(scrollToTop = true)
            }
        }
        binding.searchSizeChip.setOnClickListener {
            SearchFilterUi.showSizeRangeDialog(this, currentSearchFilters.sizeRangeBytes) { range ->
                currentSearchFilters = currentSearchFilters.copy(sizeRangeBytes = range)
                submitGlobalSearch(scrollToTop = true)
            }
        }
        binding.searchClearChip.setOnClickListener {
            clearGlobalSearch()
        }
        binding.folderClearFiltersButton.setOnClickListener {
            clearGlobalSearch()
        }
        updateSearchFilterChips()
    }

    private fun buildQuery(): MediaSearchQuery? =
        HomeSearchQueryFactory.buildGlobalMediaQuery(
            normalizedName = NameMatcher.normalizePattern(currentSearchName),
            typeFilter = currentSearchFilters.typeFilter,
            dateRange = currentSearchFilters.dateRange,
            sizeRangeBytes = currentSearchFilters.sizeRangeBytes,
            details = currentSearchFilters.details
        )

    private class InitialSearch(
        val query: MediaSearchQuery,
        val scope: LocalMediaAccess,
        val startedAt: Long,
        val pages: ReceiveChannel<LoadEvent>
    )

    // Only after an explicit launch. Run the same verified query while inflating the screen.
    // Bound read-ahead while the main thread lays out the first frame. Waiting for each
    // batch to be consumed stalled the rest of the query on large albums.
    private fun startInitialSearch(): InitialSearch? {
        if (!hasAnySearchInput()) return null
        val query = buildQuery() ?: return null
        val scope = LocalMediaAccess.scope(this)
        if (scope.mustRefresh) return null
        val run = if (BuildConfig.DEBUG) intent.getLongExtra(DEBUG_HOME_START, 0L) else 0L
        val startedAt = SystemClock.elapsedRealtime()
        val pages = mediaScanner.searchIndexedMediaStreamed(query, currentSortOrder, run)
            .buffer(INITIAL_BUFFER_PAGES).produceIn(lifecycleScope)
        return InitialSearch(query, scope, startedAt, pages)
    }

    private fun submitGlobalSearch(scrollToTop: Boolean, initial: InitialSearch? = null) {
        val query = initial?.query ?: buildQuery()
        if (query == null) {
            updateSearchFilterChips()
            appliedSearchQuery = null
            appliedSearchKey = null
            appliedSearchTitle = ""
            bindSearchTitle()
            clearDisplayedItems()
            showSearchPrompt()
            return
        }

        val key = SearchQueryKey(query.normalizedNameQuery, currentSearchFilters)
        if (key == appliedSearchKey && (isLoadingMediaItems || hasCompletedSearch)) return
        appliedSearchQuery = query
        appliedSearchKey = key
        appliedSearchTitle = currentSearchName.trim()
        bindSearchTitle()
        updateSearchFilterChips()
        loadSearchResults(query, showBlockingLoading = true, scrollToTop = scrollToTop, initial = initial)
    }

    private fun clearGlobalSearch() {
        currentSearchName = ""
        currentSearchFilters = SearchFilterState()
        suppressSearchEvents = true
        searchView?.setQuery("", false)
        searchView?.clearFocus()
        suppressSearchEvents = false
        submitGlobalSearch(scrollToTop = true)
    }

    private fun bindSearchTitle() {
        val title = appliedSearchTitle.ifBlank { getString(R.string.global_search_title) }
        binding.folderTitleTextView.text = title
    }

    private fun updateSearchFilterChips() {
        if (binding.searchFilterRow.visibility == View.VISIBLE) {
            moreFilters.text = SearchFilterUi.moreLabel(this, currentSearchFilters.details)
        }
        binding.searchTypeChip.text = when (currentSearchFilters.typeFilter) {
            MediaTypeFilter.ALL -> getString(R.string.search_chip_type_all)
            MediaTypeFilter.IMAGES -> getString(R.string.search_chip_type_images)
            MediaTypeFilter.VIDEOS -> getString(R.string.search_chip_type_videos)
        }
        binding.searchDateChip.text = SearchFilterUi.formatDateRange(this, currentSearchFilters.dateRange)
        binding.searchSizeChip.text = SearchFilterUi.formatSizeRange(this, currentSearchFilters.sizeRangeBytes)
        binding.searchClearChip.visibility = if (hasAnySearchInput()) View.VISIBLE else View.GONE
    }

    private fun hasAnySearchInput(): Boolean =
        currentSearchName.isNotBlank() || currentSearchFilters != SearchFilterState()

    private fun loadSearchResults(
        query: MediaSearchQuery,
        showBlockingLoading: Boolean,
        scrollToTop: Boolean = false,
        initial: InitialSearch? = null
    ) {
        resumeCheck?.cancel()
        val generation = ++displayGeneration
        // If the grant changed during inflation, discard the private page before any bind.
        val prepared = initial?.takeIf { it.scope == LocalMediaAccess.scope(this) }
        if (prepared == null) initial?.pages?.cancel() else accessScope = prepared.scope
        val startedAt = prepared?.startedAt ?: SystemClock.elapsedRealtime()
        // One monotonic timestamp also identifies the run. Never reuse it on edits or retries.
        val homeStart = if (BuildConfig.DEBUG) intent.getLongExtra(DEBUG_HOME_START, 0L) else 0L
        if (BuildConfig.DEBUG && homeStart > 0L) {
            intent.removeExtra(DEBUG_HOME_START)
            android.util.Log.i("SearchPerf", "run=$homeStart queryMs=${startedAt - homeStart}")
        }
        FolderMediaRepository.invalidate(snapshotKey)
        snapshotKey = FolderMediaRepository.newSearchKey()
        viewerRecovery = null
        loadJob?.cancel()
        transformJob?.cancel()
        metadataRequests.clear()
        isLoadingMediaItems = true
        canOpenPartialResults = false
        hasCompletedSearch = false
        deferFastScrollerUntilFinalLoad = true

        if (showBlockingLoading) {
            binding.progressBar.visibility = View.VISIBLE
            binding.emptyView.visibility = View.GONE
            binding.recyclerView.visibility = View.GONE
        } else {
            binding.swipeRefresh.isRefreshing = true
        }

        loadJob = lifecycleScope.launch {
            val indexing = launch {
                mediaScanner.folderPreviews.collect { folders ->
                    if (folders.isNotEmpty() && generation == displayGeneration) {
                        binding.folderEyebrowTextView.setText(R.string.search_indexing)
                    }
                }
            }
            val loadedSkeletons = ArrayList<MediaItemSkeleton>()
            try {
                val events = prepared?.pages?.consumeAsFlow()
                    ?: mediaScanner.searchIndexedMediaStreamed(query, currentSortOrder, homeStart)
                events
                    .collect { event ->
                        when (event) {
                            is LoadEvent.FirstScreen -> {
                                if (generation != displayGeneration) return@collect
                                indexing.cancel()
                                binding.folderEyebrowTextView.setText(R.string.global_search_eyebrow)
                                if (BuildConfig.DEBUG && event.items.isNotEmpty()) {
                                    binding.recyclerView.timeFirstThumbnail("searchThumbMs", startedAt, homeStart)
                                }
                                loadedSkeletons.clear()
                                loadedSkeletons.addAll(event.items)
                                unfilteredMediaItems = emptyList()
                                mediaItems = emptyList()
                                submitLoadingSkeletons(event.items, scrollToTop)
                                canOpenPartialResults = true
                                if (BuildConfig.DEBUG) {
                                    val at = SystemClock.elapsedRealtime()
                                    val home = if (homeStart > 0L) " run=$homeStart homeFirstMs=${at - homeStart}" else ""
                                    android.util.Log.i("SearchPerf",
                                        "firstMs=${at - startedAt} firstRows=${event.items.size}$home")
                                }
                                binding.progressBar.visibility = if (event.items.isEmpty()) View.VISIBLE else View.GONE
                                if (event.items.isNotEmpty()) {
                                    binding.emptyView.visibility = View.GONE
                                    binding.recyclerView.visibility = View.VISIBLE
                                }
                            }
                            is LoadEvent.Progress -> {
                                if (generation != displayGeneration) return@collect
                                if (event.deltaItems.isNotEmpty()) {
                                    loadedSkeletons.addAll(event.deltaItems)
                                    mediaAdapter.appendSkeletons(event.deltaItems)
                                    binding.progressBar.visibility = View.GONE
                                    binding.emptyView.visibility = View.GONE
                                    binding.recyclerView.visibility = View.VISIBLE
                                }

                                if (event.isFinal) {
                                    loadedRevision = mediaScanner.publishedRevision
                                    val readMs = SystemClock.elapsedRealtime() - startedAt
                                    val displayResult = buildDisplayResultForCurrentState(loadedSkeletons)
                                    if (generation != displayGeneration) return@collect
                                    deferFastScrollerUntilFinalLoad = false
                                    unfilteredMediaItems = loadedSkeletons
                                    mediaItems = displayResult.sortedMediaItems
                                    cacheCurrentSearchMedia()
                                    // The flat adapter already contains every delta in this order.
                                    if (!displayResult.isGrouped && mediaItems === loadedSkeletons) {
                                        bindSearchStats(displayResult.stats)
                                        applyFastScrollSectionsAfterCommit(displayResult.fastScrollSections)
                                    } else {
                                        submitDisplayResult(displayResult, scrollToTop = false, bypassDiff = true)
                                    }
                                    bindContentVisibility()
                                    if (BuildConfig.DEBUG) android.util.Log.i("SearchPerf",
                                        "readMs=$readMs readyMs=${SystemClock.elapsedRealtime() - startedAt} rows=${mediaItems.size} run=$homeStart")
                                    hasCompletedSearch = true
                                    isLoadingMediaItems = false
                                    binding.swipeRefresh.isRefreshing = false
                                    binding.progressBar.visibility = View.GONE
                                    binding.recyclerView.post {
                                        if (generation != displayGeneration) return@post
                                        syncFastScrollerFromRecyclerView(showForScroll = false)
                                        if (BuildConfig.DEBUG && homeStart > 0L) {
                                            val stage = if (mediaItems.isEmpty()) "emptyBoundMs" else "scrollSyncedMs"
                                            android.util.Log.i("SearchPerf",
                                                "run=$homeStart $stage=${SystemClock.elapsedRealtime() - homeStart}")
                                        }
                                    }
                                }
                            }
                            is LoadEvent.Failed -> {
                                if (generation != displayGeneration) return@collect
                                showSearchError()
                            }
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == displayGeneration) {
                    showSearchError()
                }
            } finally {
                indexing.cancel()
                if (generation == displayGeneration) {
                    binding.folderEyebrowTextView.setText(R.string.global_search_eyebrow)
                }
                if (generation == displayGeneration && !isLoadingMediaItems) {
                    binding.progressBar.visibility = View.GONE
                    binding.swipeRefresh.isRefreshing = false
                }
            }
        }
    }

    private suspend fun buildDisplayResultForCurrentState(items: List<MediaItemSkeleton>): FolderDisplayResult {
        while (true) {
            val sortOrderSnapshot = currentSortOrder
            val groupBySnapshot = currentGroupBy
            val labels = folderDisplayLabels()
            val result = withContext(Dispatchers.Default) {
                FolderDisplayBuilder.build(
                    items = items,
                    sortOrder = sortOrderSnapshot,
                    groupBy = groupBySnapshot,
                    labels = labels,
                    ensureActive = { coroutineContext.ensureActive() }
                )
            }
            if (sortOrderSnapshot == currentSortOrder && groupBySnapshot == currentGroupBy) {
                return result
            }
        }
    }

    private fun applyDisplayTransform(scrollToTop: Boolean, bypassDiff: Boolean = false) {
        transformJob?.cancel()
        if (isLoadingMediaItems) return
        if (unfilteredMediaItems.isEmpty()) {
            mediaItems = emptyList()
            clearDisplayedItems()
            if (appliedSearchQuery == null) {
                showSearchPrompt()
            } else {
                showSearchEmptyState()
            }
            return
        }

        val generation = ++displayGeneration
        val sourceItems = unfilteredMediaItems
        val sortOrderSnapshot = currentSortOrder
        val groupBySnapshot = currentGroupBy
        val labels = folderDisplayLabels()

        transformJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                FolderDisplayBuilder.build(
                    items = sourceItems,
                    sortOrder = sortOrderSnapshot,
                    groupBy = groupBySnapshot,
                    labels = labels,
                    ensureActive = { coroutineContext.ensureActive() }
                )
            }
            if (generation != displayGeneration) return@launch
            mediaItems = result.sortedMediaItems
            cacheCurrentSearchMedia()
            submitDisplayResult(result, scrollToTop, bypassDiff)
            bindContentVisibility()
        }
    }

    private fun submitDisplayResult(
        result: FolderDisplayResult,
        scrollToTop: Boolean = false,
        bypassDiff: Boolean = false
    ) {
        disableFastScrollerForListMutation()
        bindSearchStats(result.stats)
        if (result.isGrouped) {
            if (binding.recyclerView.adapter != groupedMediaAdapter) {
                binding.recyclerView.adapter = groupedMediaAdapter
                mediaAdapter.submitList(emptyList())
            }
            groupedMediaAdapter.viewMode = currentViewMode
            groupedMediaAdapter.submitList(result.displayItems, bypassDiff = bypassDiff) {
                if (scrollToTop) binding.recyclerView.scrollToPosition(0)
                applyFastScrollSectionsAfterCommit(result.fastScrollSections)
            }
        } else {
            if (binding.recyclerView.adapter != mediaAdapter) {
                binding.recyclerView.adapter = mediaAdapter
            }
            mediaAdapter.viewMode = currentViewMode
            mediaAdapter.submitList(result.sortedMediaItems, bypassDiff = bypassDiff) {
                if (scrollToTop) binding.recyclerView.scrollToPosition(0)
                applyFastScrollSectionsAfterCommit(result.fastScrollSections)
            }
        }
    }

    private fun submitLoadingSkeletons(items: List<MediaItemSkeleton>, scrollToTop: Boolean) {
        if (binding.recyclerView.adapter != mediaAdapter) {
            binding.recyclerView.adapter = mediaAdapter
            groupedMediaAdapter.submitList(emptyList())
        }
        mediaAdapter.viewMode = currentViewMode
        disableFastScrollerForListMutation()
        bindSearchStats(FolderDisplayStats.EMPTY)
        mediaAdapter.submitList(items, bypassDiff = true)
        if (scrollToTop) binding.recyclerView.scrollToPosition(0)
    }

    private fun clearDisplayedItems() {
        viewerRecovery = null
        ++displayGeneration
        metadataRequests.clear()
        loadJob?.cancel()
        transformJob?.cancel()
        unfilteredMediaItems = emptyList()
        mediaItems = emptyList()
        binding.folderEyebrowTextView.setText(R.string.global_search_eyebrow)
        disableFastScrollerForListMutation()
        bindSearchStats(FolderDisplayStats.EMPTY)
        mediaAdapter.submitList(emptyList(), bypassDiff = true)
        groupedMediaAdapter.submitList(emptyList(), bypassDiff = true)
        binding.recyclerView.visibility = View.GONE
        binding.progressBar.visibility = View.GONE
        isLoadingMediaItems = false
        binding.swipeRefresh.isRefreshing = false
        hasCompletedSearch = false
        FolderMediaRepository.invalidate(snapshotKey)
    }

    private fun bindSearchStats(stats: FolderDisplayStats) {
        if (stats.itemCount == 0) {
            binding.folderHeroDivider.visibility = View.GONE
            binding.folderStatsTextView.visibility = View.GONE
            return
        }
        val countText = if (indexedMediaTotalCount > 0) {
            getString(R.string.search_count_format, stats.itemCount, indexedMediaTotalCount)
        } else {
            getString(R.string.items_count, stats.itemCount)
        }
        val parts = mutableListOf(countText)
        if (stats.totalSizeBytes > 0L) {
            parts.add(Formatter.formatShortFileSize(this, stats.totalSizeBytes))
        }
        if (stats.videoCount > 0) {
            parts.add(getString(R.string.folder_stat_videos_format, stats.videoCount))
        }
        binding.folderStatsTextView.text = parts.joinToString(" · ")
        binding.folderHeroDivider.visibility = View.VISIBLE
        binding.folderStatsTextView.visibility = View.VISIBLE
    }

    private fun bindContentVisibility() {
        if (mediaItems.isEmpty()) {
            showSearchEmptyState()
            binding.recyclerView.visibility = View.GONE
        } else {
            binding.emptyView.visibility = View.GONE
            binding.recyclerView.visibility = View.VISIBLE
        }
    }

    private fun showSearchPrompt() {
        applyPromptEmptyLayout()
        binding.folderEmptyTextView.setText(R.string.search_global_media_prompt_subtitle)
        binding.folderClearFiltersButton.visibility = View.GONE
        binding.emptyView.visibility = View.VISIBLE
        binding.recyclerView.visibility = View.GONE
        binding.progressBar.visibility = View.GONE
    }

    private fun showSearchEmptyState() {
        applyPromptEmptyLayout()
        binding.folderEmptyTextView.setText(R.string.search_no_media)
        binding.folderClearFiltersButton.visibility = View.VISIBLE
        binding.emptyView.visibility = View.VISIBLE
        binding.progressBar.visibility = View.GONE
    }

    private fun showSearchError() {
        clearDisplayedItems()
        applyPromptEmptyLayout()
        binding.folderEmptyTextView.setText(R.string.search_global_media_error)
        binding.folderClearFiltersButton.visibility = View.VISIBLE
        binding.emptyView.visibility = View.VISIBLE
        binding.recyclerView.visibility = View.GONE
        binding.progressBar.visibility = View.GONE
    }

    private fun applyPromptEmptyLayout() {
        val params = binding.emptyView.layoutParams as? CoordinatorLayout.LayoutParams ?: return
        params.width = ViewGroup.LayoutParams.MATCH_PARENT
        params.height = ViewGroup.LayoutParams.WRAP_CONTENT
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.topMargin = SEARCH_PROMPT_TOP_MARGIN_DP.dpToPx()
        binding.emptyView.layoutParams = params
        val horizontalPadding = SEARCH_PROMPT_HORIZONTAL_PADDING_DP.dpToPx()
        val verticalPadding = SEARCH_PROMPT_VERTICAL_PADDING_DP.dpToPx()
        binding.emptyView.setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
    }

    private fun folderDisplayLabels(): FolderDisplayLabels {
        val appContext = applicationContext
        return FolderDisplayLabels(
            unknownDate = getString(R.string.group_unknown_date),
            unknownSize = getString(R.string.group_unknown_size),
            imageType = getString(R.string.group_type_image),
            videoType = getString(R.string.group_type_video),
            otherType = getString(R.string.group_type_other),
            formatSize = { bytes -> Formatter.formatShortFileSize(appContext, bytes) }
        )
    }

    private fun setupFastScroller() {
        binding.recyclerView.isVerticalScrollBarEnabled = false
        binding.fastScrollerView.setSections(emptyList())
        binding.fastScrollerView.setEnabledForContent(false)
        binding.fastScrollerView.setDragListener(object : FolderFastScrollerView.DragListener {
            override fun onDragStarted(): Boolean {
                if (binding.swipeRefresh.isRefreshing) return false
                val scrollRange = binding.recyclerView.computeVerticalScrollRange()
                val scrollExtent = binding.recyclerView.computeVerticalScrollExtent()
                val scrollableRange = scrollRange - scrollExtent
                if (scrollableRange <= 0) return false
                lockedFastScrollRange = scrollableRange
                swipeRefreshEnabledBeforeFastScroll = binding.swipeRefresh.isEnabled
                binding.swipeRefresh.isEnabled = false
                return true
            }

            override fun onDragMoved(fraction: Float) {
                val scrollableRange = lockedFastScrollRange
                if (scrollableRange <= 0) return
                val desiredOffset = (fraction * scrollableRange).roundToInt()
                val delta = desiredOffset - binding.recyclerView.computeVerticalScrollOffset()
                if (delta != 0) {
                    scrollRecyclerViewForFastDrag(fraction, delta)
                }
                syncFastScrollerFromRecyclerView(showForScroll = false)
            }

            override fun onDragStopped() {
                lockedFastScrollRange = 0
                binding.swipeRefresh.isEnabled = swipeRefreshEnabledBeforeFastScroll
            }
        })

        binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                syncFastScrollerFromRecyclerView(showForScroll = dy != 0)
                prefetchMetadataRange()
            }
        })
    }

    private fun scrollRecyclerViewForFastDrag(fraction: Float, delta: Int) {
        val recyclerView = binding.recyclerView
        val jumpThreshold = recyclerView.height * FAST_SCROLL_JUMP_VIEWPORT_MULTIPLIER
        if (kotlin.math.abs(delta) <= jumpThreshold) {
            recyclerView.scrollBy(0, delta)
            return
        }

        val itemCount = recyclerView.adapter?.itemCount ?: 0
        if (itemCount <= 0) return
        val targetPosition = (fraction * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)
        (recyclerView.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(targetPosition, 0)
    }

    private fun syncFastScrollerFromRecyclerView(showForScroll: Boolean) {
        val recyclerView = binding.recyclerView
        val scrollOffset = recyclerView.computeVerticalScrollOffset()
        val scrollRange = recyclerView.computeVerticalScrollRange()
        val scrollExtent = recyclerView.computeVerticalScrollExtent()
        val canScroll = recyclerView.visibility == View.VISIBLE &&
            displayedItemCount > 0 &&
            scrollRange > scrollExtent &&
            !deferFastScrollerUntilFinalLoad

        binding.fastScrollerView.setScrollMetrics(scrollOffset, scrollRange, scrollExtent)
        binding.fastScrollerView.setEnabledForContent(canScroll)
        updateFastScrollerSectionTitle()
        if (canScroll && showForScroll) {
            binding.fastScrollerView.show()
            binding.fastScrollerView.hideDelayed()
        }
    }

    private fun updateFastScrollerSectionTitle() {
        val firstVisiblePosition =
            (binding.recyclerView.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition()
                ?: RecyclerView.NO_POSITION
        val title = FastScrollSectionIndex.titleForPosition(fastScrollSections, firstVisiblePosition)
        binding.fastScrollerView.setCurrentSectionTitle(title)
    }

    private fun disableFastScrollerForListMutation() {
        fastScrollSections = emptyList()
        binding.fastScrollerView.setSections(emptyList())
        binding.fastScrollerView.setCurrentSectionTitle(null)
        binding.fastScrollerView.setEnabledForContent(false)
    }

    private fun applyFastScrollSectionsAfterCommit(sections: List<FastScrollSection>) {
        fastScrollSections = sections
        binding.fastScrollerView.setSections(sections)
        updateFastScrollerSectionTitle()
        binding.recyclerView.post {
            syncFastScrollerFromRecyclerView(showForScroll = false)
        }
    }

    private fun updateLayoutManager() {
        binding.recyclerView.layoutManager = when (currentViewMode) {
            MediaAdapter.ViewMode.GRID -> GridLayoutManager(this, 3).apply {
                spanSizeLookup = MediaGridSpanLookup(spanCount) {
                    (binding.recyclerView.adapter as? GroupedMediaAdapter)?.currentList
                }
            }
            MediaAdapter.ViewMode.LIST, MediaAdapter.ViewMode.DETAILED -> LinearLayoutManager(this)
        }
        mediaAdapter.viewMode = currentViewMode
        groupedMediaAdapter.viewMode = currentViewMode
        binding.recyclerView.post {
            syncFastScrollerFromRecyclerView(showForScroll = false)
        }
    }

    private val displayedItemCount: Int
        get() {
            if (!::mediaAdapter.isInitialized || !::groupedMediaAdapter.isInitialized) return 0
            return when (binding.recyclerView.adapter) {
                groupedMediaAdapter -> groupedMediaAdapter.itemCount
                mediaAdapter -> mediaAdapter.itemCount
                else -> 0
            }
        }

    private fun openMediaViewer(skeleton: MediaItemSkeleton, position: Int) {
        if (accessScope != LocalMediaAccess.scope(this)) return
        if (isLoadingMediaItems) {
            if (!canOpenPartialResults) return
            val load = loadJob?.takeIf { it.isActive } ?: return
            val recovery = ViewerSearchRecovery(appliedSearchQuery ?: return, currentSortOrder,
                accessScope ?: return, mediaScanner.publishedRevision)
            viewerRecovery = recovery
            FolderMediaRepository.handOffWhileLoading(snapshotKey, skeleton, load, recovery)
        } else {
            if (mediaItems.getOrNull(position)?.path != skeleton.path) return
            FolderMediaRepository.handOffToViewer(snapshotKey, mediaItems, currentSortOrder, currentGroupBy)
        }
        val intent = Intent(this, MediaViewerActivity::class.java).apply {
            putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, skeleton.path)
            putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, snapshotKey)
            putExtra(MediaViewerActivity.EXTRA_CURRENT_POSITION, position)
        }
        mediaViewerLauncher.launch(intent)
    }

    private fun cacheCurrentSearchMedia() {
        if (mediaItems.isEmpty()) {
            FolderMediaRepository.invalidate(snapshotKey)
            return
        }
        FolderMediaRepository.putSkeleton(
            folderPath = snapshotKey,
            items = mediaItems,
            isComplete = true,
            sortOrder = currentSortOrder,
            groupBy = currentGroupBy
        )
    }

    private fun notifyMetadataLoaded(item: MediaItem) {
        // Called for every item the metadata prefetch loads while scrolling: O(1) lookups.
        if (binding.recyclerView.adapter == groupedMediaAdapter) {
            val adapterPos = groupedMediaAdapter.positionOf(item.path, item.id)
            if (adapterPos >= 0) {
                groupedMediaAdapter.notifyItemChanged(adapterPos, MediaAdapter.PAYLOAD_META_LOADED)
            }
        } else {
            val adapterPos = mediaAdapter.positionOf(item.path, item.id)
            if (adapterPos >= 0) {
                mediaAdapter.notifyItemChanged(adapterPos, MediaAdapter.PAYLOAD_META_LOADED)
            }
        }
    }

    private fun prefetchMetadataRange() {
        val lm = binding.recyclerView.layoutManager as? LinearLayoutManager ?: return
        val first = lm.findFirstVisibleItemPosition()
        val last = lm.findLastVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION || last == RecyclerView.NO_POSITION) return

        val from = (first - 20).coerceAtLeast(0)
        val to = (last + 50).coerceAtMost(displayedItemCount - 1)
        val isGrouped = binding.recyclerView.adapter == groupedMediaAdapter
        for (i in from..to) {
            val skeleton = if (isGrouped) {
                val item = groupedMediaAdapter.getItem(i)
                if (item is FolderDisplayItem.Media) item.skeleton else null
            } else {
                mediaAdapter.getItem(i)
            }
            if (skeleton != null && MediaMetadataPolicy.needsPrefetch(skeleton, currentViewMode)) {
                metadataRequests.request(skeleton)
            }
        }
    }

    private fun loadViewModePreference() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        currentViewMode = parseViewModePreference(prefs.getString(PREF_DEFAULT_VIEW_MODE, "grid"))
    }

    private fun loadSortOrderPreference() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        currentSortOrder = parseSortOrderPreference(prefs.getString(PREF_DEFAULT_SORT_ORDER, "date_desc"))
    }

    private fun loadGroupByPreference() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        currentGroupBy = FolderGroupBy.fromPreference(
            prefs.getString(PREF_DEFAULT_GROUP_BY, FolderGroupBy.NONE.preferenceValue)
        )
    }

    private fun toggleViewMode() {
        currentViewMode = when (currentViewMode) {
            MediaAdapter.ViewMode.GRID -> MediaAdapter.ViewMode.LIST
            MediaAdapter.ViewMode.LIST -> MediaAdapter.ViewMode.DETAILED
            MediaAdapter.ViewMode.DETAILED -> MediaAdapter.ViewMode.GRID
        }
        updateLayoutManager()
        val modeName = when (currentViewMode) {
            MediaAdapter.ViewMode.GRID -> getString(R.string.thumbnail_view)
            MediaAdapter.ViewMode.LIST -> getString(R.string.list_view)
            MediaAdapter.ViewMode.DETAILED -> getString(R.string.detailed_view)
        }
        android.widget.Toast.makeText(this, modeName, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun parseViewModePreference(viewModeValue: String?): MediaAdapter.ViewMode {
        return when (viewModeValue) {
            "list" -> MediaAdapter.ViewMode.LIST
            "detailed" -> MediaAdapter.ViewMode.DETAILED
            else -> MediaAdapter.ViewMode.GRID
        }
    }

    private fun parseSortOrderPreference(sortOrderValue: String?): String {
        return when (sortOrderValue) {
            "date_desc", "date_asc", "name_asc", "name_desc", "size_desc", "size_asc" -> sortOrderValue
            else -> "date_desc"
        }
    }

    private fun sortOrderLabel(sortOrder: String = currentSortOrder): String {
        return when (sortOrder) {
            "date_desc" -> getString(R.string.folder_sort_chip_date_desc)
            "date_asc" -> getString(R.string.folder_sort_chip_date_asc)
            "name_asc" -> getString(R.string.folder_sort_chip_name_asc)
            "name_desc" -> getString(R.string.folder_sort_chip_name_desc)
            "size_desc" -> getString(R.string.folder_sort_chip_size_desc)
            "size_asc" -> getString(R.string.folder_sort_chip_size_asc)
            else -> getString(R.string.folder_sort_chip_date_desc)
        }
    }

    private fun updateSortIndicator() {
        val label = sortOrderLabel()
        val description = getString(R.string.folder_sort_content_description, label)
        binding.sortStatusChip.text = label
        binding.sortStatusChip.contentDescription = description
        sortMenuItem?.title = description
    }

    private fun groupByLabel(groupBy: FolderGroupBy = currentGroupBy): String {
        return when (groupBy) {
            FolderGroupBy.NONE -> getString(R.string.group_none)
            FolderGroupBy.DATE -> getString(R.string.group_date)
            FolderGroupBy.NAME -> getString(R.string.group_name)
            FolderGroupBy.SIZE -> getString(R.string.group_size)
            FolderGroupBy.TYPE -> getString(R.string.group_type)
        }
    }

    private fun updateGroupIndicator() {
        val label = groupByLabel()
        binding.groupStatusChip.text = getString(R.string.folder_group_chip_format, label)
        binding.groupStatusChip.contentDescription = getString(R.string.folder_group_content_description, label)
    }

    private fun showSortDialog() {
        val sortOptions = arrayOf(
            getString(R.string.sort_by_date_desc),
            getString(R.string.sort_by_date_asc),
            getString(R.string.sort_by_name_asc),
            getString(R.string.sort_by_name_desc),
            getString(R.string.sort_by_size_desc),
            getString(R.string.sort_by_size_asc)
        )
        val sortValues = arrayOf("date_desc", "date_asc", "name_asc", "name_desc", "size_desc", "size_asc")
        val currentIndex = sortValues.indexOf(currentSortOrder).takeIf { it >= 0 } ?: 0
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.sort)
            .setSingleChoiceItems(sortOptions, currentIndex) { dialog, which ->
                currentSortOrder = parseSortOrderPreference(sortValues[which])
                updateSortIndicator()
                if (isLoadingMediaItems) {
                    appliedSearchQuery?.let { loadSearchResults(it, showBlockingLoading = true, scrollToTop = true) }
                } else {
                    applyDisplayTransform(scrollToTop = true, bypassDiff = true)
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .showThemed()
    }

    private fun showGroupDialog() {
        val groupValues = arrayOf(
            FolderGroupBy.DATE,
            FolderGroupBy.NAME,
            FolderGroupBy.SIZE,
            FolderGroupBy.TYPE,
            FolderGroupBy.NONE
        )
        val groupOptions = groupValues.map { groupByLabel(it) }.toTypedArray()
        val currentIndex = groupValues.indexOf(currentGroupBy).takeIf { it >= 0 } ?: 0
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.group_by)
            .setSingleChoiceItems(groupOptions, currentIndex) { dialog, which ->
                currentGroupBy = groupValues[which]
                updateGroupIndicator()
                applyDisplayTransform(scrollToTop = true, bypassDiff = true)
                dialog.dismiss()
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

    private fun sourceFolderLabel(skeleton: MediaItemSkeleton): String? {
        if (skeleton.path.startsWith("content://")) return null
        return File(skeleton.path).parentFile?.name?.takeIf { it.isNotBlank() }
    }

    private fun Int.dpToPx(): Int = (this * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val INITIAL_BUFFER_PAGES = 4
        internal const val DEBUG_HOME_START = "debug_home_query_start"
        private const val EXTRA_NAME_QUERY = "extra_name_query"
        private const val EXTRA_FILTERS = "extra_filters"
        private const val EXTRA_INDEXED_MEDIA_TOTAL_COUNT = "extra_indexed_media_total_count"
        private const val SWIPE_REFRESH_THROTTLE_MS = 1_200L
        private const val FAST_SCROLL_JUMP_VIEWPORT_MULTIPLIER = 2
        private const val SEARCH_PROMPT_TOP_MARGIN_DP = 32
        private const val SEARCH_PROMPT_HORIZONTAL_PADDING_DP = 24
        private const val SEARCH_PROMPT_VERTICAL_PADDING_DP = 16
        private const val PREF_DEFAULT_SORT_ORDER = "default_sort_order"
        private const val PREF_DEFAULT_VIEW_MODE = "default_view_mode"
        private const val PREF_DEFAULT_GROUP_BY = "default_group_by"

        fun createIntent(
            context: Context,
            nameQuery: String,
            typeFilter: MediaTypeFilter,
            dateRange: TimeRange?,
            sizeRangeBytes: LongRange?,
            indexedMediaTotalCount: Int,
            details: SearchDetails = SearchDetails()
        ): Intent {
            return Intent(context, GlobalSearchResultsActivity::class.java).apply {
                putExtra(EXTRA_NAME_QUERY, nameQuery)
                putExtra(EXTRA_FILTERS, SearchFilterState(typeFilter, dateRange, sizeRangeBytes, details).save())
                putExtra(EXTRA_INDEXED_MEDIA_TOTAL_COUNT, indexedMediaTotalCount)
            }
        }
    }
}
