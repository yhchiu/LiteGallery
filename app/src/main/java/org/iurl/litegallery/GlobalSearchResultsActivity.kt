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
import com.bumptech.glide.Glide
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
    private lateinit var grid: MediaGridPresenter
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
    private var displayedStats = FolderDisplayStats.EMPTY
    private var canOpenPartialResults = false
    private var hasCompletedSearch = false
    private var lastSwipeRefreshAtMs = 0L
    private var loadJob: Job? = null
    private var transformJob: Job? = null
    private val filterChips by lazy(LazyThreadSafetyMode.NONE) {
        SearchFilterUi.inflateChips(
            this, binding.searchChipsStub, current = { currentSearchFilters },
            change = {
                currentSearchFilters = it
                submitGlobalSearch(scrollToTop = true)
            },
            clear = { clearGlobalSearch() }
        )
    }
    private val moreFilters by lazy(LazyThreadSafetyMode.NONE) {
        SearchFilterUi.insertChip(filterChips.searchDateChip) {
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
    private var collectionResults: FavoriteResults? = null
    private var manualAlbumId: Long? = null
    private val eyebrow get() = when {
        manualAlbumId != null -> R.string.manual_album
        collectionResults != null -> R.string.favorites_eyebrow
        else -> R.string.global_search_eyebrow
    }
    private var viewerRecovery: ViewerSearchRecovery? = null
    private var displayGeneration = 0
    private val metadataRequests by lazy(LazyThreadSafetyMode.NONE) {
        MediaMetadataRequests(lifecycleScope, mediaScanner::getCachedMediaByPaths) { item, position ->
            binding.recyclerView.adapter?.notifyMetadataLoaded(item, position)
        }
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
        if (collectionResults != null) loadSearchResults(null, showBlockingLoading = true)
        else appliedSearchQuery?.let { loadSearchResults(it, showBlockingLoading = false) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val creatingAt = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
        ThemeHelper.applyTheme(this)
        ThemeHelper.applyPackTheme(this, ThemeVariant.NoActionBar)

        super.onCreate(savedInstanceState)
        ThemeHelper.captureCustomThemeGeneration(this)
        if (BuildConfig.DEBUG && savedInstanceState != null) intent.removeExtra(DEBUG_HOME_START)
        if (BuildConfig.PERF_TRACE && savedInstanceState != null) intent.removeExtra(GalleryTrace.EXTRA)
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
        (savedInstanceState?.getString("sort") ?: intent.getStringExtra(EXTRA_SAVED_SORT))
            ?.let { currentSortOrder = parseSortOrderPreference(it) }
        (savedInstanceState?.getString("group") ?: intent.getStringExtra(EXTRA_SAVED_GROUP))
            ?.let { currentGroupBy = FolderGroupBy.fromPreference(it) }

        manualAlbumId = intent.getLongExtra(EXTRA_ALBUM_ID, 0).takeIf { it > 0 }
        val initial = when {
            manualAlbumId != null || intent.getBooleanExtra(EXTRA_FAVORITES, false) -> {
                val collection = FavoriteResults(applicationContext, manualAlbumId)
                collectionResults = collection
                val scope = LocalMediaAccess.scope(this)
                accessScope = scope
                if (scope.mustRefresh || savedInstanceState?.getBoolean("awaiting_trash") == true) null else {
                    val startedAt = SystemClock.elapsedRealtime()
                    val pages = collectionPages(collection).buffer(1).produceIn(lifecycleScope)
                    InitialSearch(null, scope, startedAt, pages)
                }
            }
            savedInstanceState == null -> startInitialSearch()
            else -> null
        }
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
        if (collectionResults == null) {
            SearchFilterUi.bindClearButton(binding.folderClearFiltersStub) { clearGlobalSearch() }
        } else {
            binding.folderClearFiltersStub.setOnInflateListener { _, view ->
                org.iurl.litegallery.theme.CustomThemeApplier.applyInflatedView(view)
                (view as android.widget.TextView).setText(R.string.retry)
                view.setOnClickListener { loadSearchResults(null, true, true) }
            }
        }
        grid.setupFastScroller()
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
            if (resumed && (collectionResults != null || appliedSearchQuery != null)) {
                loadSearchResults(appliedSearchQuery, true, true)
            }
        }
        if (collectionResults != null && grid.trashBusy) {
            // Do not recover a previous process's journal while Android still owns the request.
            initial?.pages?.cancel()
            binding.progressBar.visibility = View.VISIBLE
        } else if (collectionResults != null) {
            loadSearchResults(null, true, true, initial)
        } else if (hasAnySearchInput()) {
            submitGlobalSearch(scrollToTop = true, initial = initial)
            // The initial query always opens the editor. Give its controls space on the first layout.
            showSearchFilters()
        } else {
            showSearchPrompt()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (grid.trashBusy) outState.putBoolean("awaiting_trash", true)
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
        grid.release()
        unfilteredMediaItems = emptyList()
        mediaItems = emptyList()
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
        if (grid.trashBusy && !volumesChanged && previous == scope && !scope.mustRefresh) return
        val collection = collectionResults
        if (collection != null) {
            if (volumesChanged || previous != null && previous != scope) {
                volumesChanged = false
                MediaMetadataCache.clear()
                clearDisplayedItems()
                loadSearchResults(null, true, true)
            } else if (previous != null && hasCompletedSearch && !isLoadingMediaItems) {
                val generation = displayGeneration
                resumeCheck?.cancel()
                resumeCheck = lifecycleScope.launch {
                    try {
                        if (!collection.stillCurrent() && generation == displayGeneration) {
                            loadSearchResults(null, true)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (generation == displayGeneration) showSearchError()
                    }
                }
            }
            return
        }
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && collectionResults != null && accessScope != LocalMediaAccess.scope(this)) {
            accessScope = LocalMediaAccess.scope(this)
            MediaMetadataCache.clear()
            clearDisplayedItems()
            loadSearchResults(null, true, true)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.global_search_menu, menu)
        grid.addSelectionEntry(menu)
        sortMenuItem = menu.findItem(R.id.action_sort)
        searchMenuItem = menu.findItem(R.id.action_search)
        if (collectionResults != null) {
            searchMenuItem?.isVisible = false
            updateSortIndicator()
            return true
        }
        menu.add(Menu.NONE, R.id.action_save_search, Menu.NONE, R.string.save_search)
            .setOnMenuItemClickListener {
                SavedSearchUi(this).save(currentSearchName, currentSearchFilters, appliedSearchKey,
                    currentSortOrder, currentGroupBy, suggestedName = intent.getStringExtra(EXTRA_SAVED_TITLE))
                true
            }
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
        binding.folderEyebrowTextView.setText(eyebrow)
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
            onDetailedMetadataNeeded = { row, position -> metadataRequests.request(row, position) }
        )
        groupedMediaAdapter = GroupedMediaAdapter(
            onMediaClick = { skeleton, mediaIndex -> openMediaViewer(skeleton, mediaIndex) },
            onDetailedMetadataNeeded = { row, position -> metadataRequests.request(row, position) }
        )

        grid = MediaGridPresenter(
            binding, Glide.with(this), mediaAdapter, groupedMediaAdapter,
            initiallyGrouped = false,
            prefetch = { metadataRequests.prefetch(it, currentViewMode, displayedStats.takeUnless { isLoadingMediaItems }) }
        )
        if (collectionResults != null) {
            val reload = { loadSearchResults(null, true) }
            if (manualAlbumId != null) grid.enableFavorites(this, manual = true)
            else grid.enableFavorites(this, collectionCurrent = { collectionResults?.unchanged() == true }, collectionChanged = reload)
            grid.enableSelection(this, ::openMediaViewer, ::selectionScope, reload, ::afterBatchTrash, manualAlbumId)
        } else {
            grid.enableFavorites(this)
            grid.enableSelection(this, ::openMediaViewer, ::selectionScope, afterTrash = ::afterBatchTrash)
        }
        grid.updateLayoutManager(currentViewMode)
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
            if (collectionResults != null) {
                loadSearchResults(null, showBlockingLoading = false)
            } else if (query == null) {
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
                showSearchFilters()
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

    private fun buildQuery(): MediaSearchQuery? =
        HomeSearchQueryFactory.buildGlobalMediaQuery(
            normalizedName = NameMatcher.normalizePattern(currentSearchName),
            typeFilter = currentSearchFilters.typeFilter,
            dateRange = currentSearchFilters.dateRange,
            sizeRangeBytes = currentSearchFilters.sizeRangeBytes,
            details = currentSearchFilters.details
        )

    private class InitialSearch(
        val query: MediaSearchQuery?,
        val scope: LocalMediaAccess,
        val startedAt: Long,
        val pages: ReceiveChannel<SearchPage>
    )

    private fun collectionPages(collection: FavoriteResults) =
        collection.pages().prepareSearchPages(currentSortOrder, currentGroupBy, folderDisplayLabels()) {
            mediaScanner.publishedRevision
        }

    private fun searchPages(query: MediaSearchQuery, run: Long) =
        mediaScanner.searchIndexedMediaStreamed(query, currentSortOrder, run)
            .prepareSearchPages(currentSortOrder, currentGroupBy, folderDisplayLabels()) {
                mediaScanner.publishedRevision
            }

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
        val pages = searchPages(query, run)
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
        val title = if (manualAlbumId != null) intent.getStringExtra(EXTRA_ALBUM_NAME)
            else if (collectionResults != null) getString(R.string.favorites_title)
            else appliedSearchTitle.ifBlank { getString(R.string.global_search_title) }
        binding.folderTitleTextView.text = title
    }

    private fun showSearchFilters() {
        if (binding.searchFilterRow.visibility == View.VISIBLE) return
        binding.searchFilterRow.visibility = View.VISIBLE
        updateSearchFilterChips()
    }

    private fun updateSearchFilterChips() {
        if (binding.searchFilterRow.visibility != View.VISIBLE) return
        moreFilters.text = SearchFilterUi.moreLabel(this, currentSearchFilters.details)
        SearchFilterUi.updateChips(filterChips, currentSearchFilters, hasAnySearchInput())
    }

    private fun hasAnySearchInput(): Boolean =
        currentSearchName.isNotBlank() || currentSearchFilters.hasFilters

    private fun afterBatchTrash(changed: Boolean) {
        if (changed) setResult(RESULT_OK, Intent().putExtra(MediaViewerActivity.RESULT_MEDIA_CHANGED, true))
        if (LocalMediaAccess.scope(this) != accessScope || accessScope?.mustRefresh != false) return
        indexedMediaTotalCount = 0
        if (collectionResults != null || appliedSearchQuery != null) {
            loadSearchResults(appliedSearchQuery, showBlockingLoading = true, afterTrash = true)
        }
    }

    private fun loadSearchResults(
        query: MediaSearchQuery?,
        showBlockingLoading: Boolean,
        scrollToTop: Boolean = false,
        initial: InitialSearch? = null,
        afterTrash: Boolean = false
    ) {
        resumeCheck?.cancel()
        val generation = ++displayGeneration
        // If the grant changed during inflation, discard the private page before any bind.
        val prepared = initial?.takeIf { it.scope == LocalMediaAccess.scope(this) }
        if (prepared == null) initial?.pages?.cancel() else accessScope = prepared.scope
        val collection = collectionResults?.let {
            if (prepared != null) it else FavoriteResults(applicationContext, manualAlbumId).also { source -> collectionResults = source }
        }
        val anchor = if ((collection != null || afterTrash) && !scrollToTop) FavoriteAnchor.capture(binding.recyclerView, grid) else null
        val startedAt = prepared?.startedAt ?: SystemClock.elapsedRealtime()
        val trace = if (BuildConfig.PERF_TRACE) intent.getIntExtra(GalleryTrace.EXTRA, 0) else 0
        if (trace != 0) intent.removeExtra(GalleryTrace.EXTRA)
        var firstTrace = trace
        // One monotonic timestamp also identifies the run. Never reuse it on edits or retries.
        val homeStart = if (BuildConfig.DEBUG) intent.getLongExtra(DEBUG_HOME_START, 0L) else 0L
        if (BuildConfig.DEBUG && homeStart > 0L) {
            intent.removeExtra(DEBUG_HOME_START)
            android.util.Log.i("SearchPerf", "run=$homeStart queryMs=${startedAt - homeStart}")
        }
        FolderMediaRepository.invalidate(snapshotKey)
        snapshotKey = when {
            collection == null -> FolderMediaRepository.newSearchKey()
            manualAlbumId != null -> FolderMediaRepository.newManualAlbumKey()
            else -> FolderMediaRepository.newFavoritesKey()
        }
        viewerRecovery = null
        loadJob?.cancel()
        transformJob?.cancel()
        metadataRequests.clear()
        isLoadingMediaItems = true
        canOpenPartialResults = false
        hasCompletedSearch = false
        grid.deferFastScrollerUntilFinalLoad = true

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
            try {
                val events = prepared?.pages?.consumeAsFlow()
                    ?: collection?.let(::collectionPages)
                    ?: searchPages(checkNotNull(query), homeStart)
                events
                    .collect { page ->
                        if (collection != null) {
                            if (generation != displayGeneration) return@collect
                            check(collection.unchanged())
                            if (page.event is LoadEvent.FirstScreen) {
                                check(accessScope == LocalMediaAccess.scope(this@GlobalSearchResultsActivity))
                            }
                        }
                        when (val event = page.event) {
                            is LoadEvent.FirstScreen -> {
                                if (generation != displayGeneration) return@collect
                                indexing.cancel()
                                binding.folderEyebrowTextView.setText(eyebrow)
                                if (BuildConfig.PERF_TRACE && (BuildConfig.DEBUG || firstTrace != 0) && event.items.isNotEmpty()) {
                                    binding.recyclerView.timeFirstThumbnail("searchThumbMs", startedAt, homeStart, firstTrace)
                                }
                                if (anchor != null) return@collect
                                unfilteredMediaItems = emptyList()
                                mediaItems = emptyList()
                                submitLoadingSkeletons(event.items, scrollToTop)
                                canOpenPartialResults = true
                                if (BuildConfig.PERF_TRACE && firstTrace != 0) {
                                    GalleryTrace.finish(GalleryTrace.BATCH, firstTrace)
                                    firstTrace = 0
                                }
                                if (BuildConfig.DEBUG) {
                                    val at = SystemClock.elapsedRealtime()
                                    val home = if (homeStart > 0L) " run=$homeStart homeFirstMs=${at - homeStart}" else ""
                                    android.util.Log.i(if (collection != null) "FavoritePerf" else "SearchPerf",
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
                                // Favorites are read in primary-key order. Keep just the clickable
                                // preview in the adapter until the final sorted list is ready.
                                if (collection == null && event.deltaItems.isNotEmpty()) {
                                    mediaAdapter.appendSkeletons(event.deltaItems)
                                    binding.progressBar.visibility = View.GONE
                                    binding.emptyView.visibility = View.GONE
                                    binding.recyclerView.visibility = View.VISIBLE
                                }

                                if (event.isFinal) {
                                    val snapshot = checkNotNull(page.snapshot)
                                    val loadedSkeletons = snapshot.items
                                    loadedRevision = snapshot.revision
                                    val readMs = SystemClock.elapsedRealtime() - startedAt
                                    val displayResult = buildDisplayResultForCurrentState(snapshot)
                                    if (collection != null) check(collection.stillCurrent())
                                    if (generation != displayGeneration) return@collect
                                    grid.deferFastScrollerUntilFinalLoad = false
                                    unfilteredMediaItems = loadedSkeletons
                                    mediaItems = displayResult.sortedMediaItems
                                    cacheCurrentSearchMedia()
                                    // Skip a second submission if the flat adapter already contains every row in order.
                                    if (anchor == null && !displayResult.isGrouped && mediaItems === loadedSkeletons &&
                                        mediaAdapter.itemCount == mediaItems.size) {
                                        bindSearchStats(displayResult.stats)
                                        grid.commitSections(displayResult.fastScrollSections)
                                    } else {
                                        submitDisplayResult(displayResult, scrollToTop = false, bypassDiff = true)
                                        anchor?.restore(binding.recyclerView, grid)
                                    }
                                    bindContentVisibility()
                                    if (BuildConfig.DEBUG) android.util.Log.i(if (collection != null) "FavoritePerf" else "SearchPerf",
                                        "readMs=$readMs readyMs=${SystemClock.elapsedRealtime() - startedAt} rows=${mediaItems.size} run=$homeStart")
                                    hasCompletedSearch = true
                                    isLoadingMediaItems = false
                                    binding.swipeRefresh.isRefreshing = false
                                    binding.progressBar.visibility = View.GONE
                                    binding.recyclerView.post {
                                        if (generation != displayGeneration) return@post
                                        grid.syncFastScroller()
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
                    binding.folderEyebrowTextView.setText(eyebrow)
                }
                if (generation == displayGeneration && !isLoadingMediaItems) {
                    binding.progressBar.visibility = View.GONE
                    binding.swipeRefresh.isRefreshing = false
                }
            }
        }
    }

    private suspend fun buildDisplayResultForCurrentState(snapshot: SearchSnapshot): FolderDisplayResult {
        while (true) {
            val sortOrderSnapshot = currentSortOrder
            val groupBySnapshot = currentGroupBy
            val result = snapshot.displayFor(sortOrderSnapshot, groupBySnapshot)
            if (sortOrderSnapshot == currentSortOrder && groupBySnapshot == currentGroupBy) {
                return result
            }
        }
    }

    private fun applyDisplayTransform(scrollToTop: Boolean, bypassDiff: Boolean = false) {
        transformJob?.cancel()
        if (isLoadingMediaItems) return
        if (unfilteredMediaItems.isEmpty()) {
            if (collectionResults != null) return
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
        grid.resetSections()
        bindSearchStats(result.stats)
        grid.submit(result, scrollToTop, bypassDiff)
    }

    private fun submitLoadingSkeletons(items: List<MediaItemSkeleton>, scrollToTop: Boolean) {
        grid.showFlat()
        grid.resetSections()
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
        binding.folderEyebrowTextView.setText(eyebrow)
        grid.resetSections()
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
        displayedStats = stats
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
        binding.folderClearFiltersStub.visibility = View.GONE
        binding.emptyView.visibility = View.VISIBLE
        binding.recyclerView.visibility = View.GONE
        binding.progressBar.visibility = View.GONE
    }

    private fun showSearchEmptyState() {
        applyPromptEmptyLayout()
        binding.folderEmptyTextView.setText(when {
            manualAlbumId != null && AlbumFeatures.MANUAL_EDITS -> R.string.manual_album_empty
            manualAlbumId != null -> R.string.manual_album_read_only_empty
            collectionResults != null -> R.string.favorites_empty
            else -> R.string.search_no_media
        })
        binding.folderClearFiltersStub.visibility = if (collectionResults != null) View.GONE else View.VISIBLE
        binding.emptyView.visibility = View.VISIBLE
        binding.progressBar.visibility = View.GONE
    }

    private fun showSearchError() {
        clearDisplayedItems()
        applyPromptEmptyLayout()
        binding.folderEmptyTextView.setText(collectionResults?.error ?: R.string.search_global_media_error)
        binding.folderClearFiltersStub.visibility = View.VISIBLE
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
            dayZone = MediaCategories.monthZone(currentSearchFilters),
            unknownDate = getString(R.string.group_unknown_date),
            unknownSize = getString(R.string.group_unknown_size),
            imageType = getString(R.string.group_type_image),
            videoType = getString(R.string.group_type_video),
            otherType = getString(R.string.group_type_other),
            formatSize = { bytes -> Formatter.formatShortFileSize(appContext, bytes) }
        )
    }

    private fun selectionScope(): SelectionScope? {
        val access = accessScope ?: return null
        if (!hasCompletedSearch || isLoadingMediaItems || transformJob?.isActive == true ||
            resumeCheck?.isActive == true || mediaItems.size != displayedStats.itemCount ||
            loadedRevision != mediaScanner.publishedRevision || collectionResults?.unchanged() == false
        ) return null
        if (collectionResults == null &&
            appliedSearchKey != SearchQueryKey(NameMatcher.normalizePattern(currentSearchName), currentSearchFilters)
        ) return null
        return SelectionScope(mediaItems, displayedStats, displayGeneration, access, loadedRevision,
            favoriteRevision = collectionResults?.takeIf { manualAlbumId == null }?.let {
                MediaIndexDatabase.getInstance(this).favoriteRevision.get()
            },
            albumId = manualAlbumId,
            albumRevision = manualAlbumId?.let { MediaIndexDatabase.getInstance(this).albumRevision.get() })
    }

    private fun openMediaViewer(skeleton: MediaItemSkeleton, position: Int) {
        if (accessScope != LocalMediaAccess.scope(this)) return
        if (collectionResults?.unchanged() == false) {
            loadSearchResults(null, true)
            return
        }
        if (isLoadingMediaItems) {
            if (!canOpenPartialResults) return
            val load = loadJob?.takeIf { it.isActive } ?: return
            val recovery = if (collectionResults != null) null else ViewerSearchRecovery(appliedSearchQuery ?: return, currentSortOrder,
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
            if (collectionResults != null) putExtra(MediaViewerActivity.EXTRA_FAVORITE_SCOPE, accessScope?.name)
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
        grid.updateLayoutManager(currentViewMode)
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

    private fun updateSortIndicator() {
        val label = sortOrderLabel(currentSortOrder)
        val description = getString(R.string.folder_sort_content_description, label)
        binding.sortStatusChip.text = label
        binding.sortStatusChip.contentDescription = description
        sortMenuItem?.title = description
    }

    private fun updateGroupIndicator() {
        val label = groupByLabel(currentGroupBy)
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
                    loadSearchResults(appliedSearchQuery, showBlockingLoading = true, scrollToTop = true)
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
        private const val EXTRA_ALBUM_ID = "extra_album_id"
        private const val EXTRA_ALBUM_NAME = "extra_album_name"
        internal fun albumIntent(context: Context, album: VirtualAlbum) =
            Intent(context, GlobalSearchResultsActivity::class.java)
                .putExtra(EXTRA_ALBUM_ID, album.id).putExtra(EXTRA_ALBUM_NAME, album.name)

        private const val EXTRA_FAVORITES = "extra_favorites"
        internal fun favoritesIntent(context: Context) =
            Intent(context, GlobalSearchResultsActivity::class.java).putExtra(EXTRA_FAVORITES, true)

        private const val EXTRA_NAME_QUERY = "extra_name_query"
        private const val EXTRA_FILTERS = "extra_filters"
        private const val EXTRA_INDEXED_MEDIA_TOTAL_COUNT = "extra_indexed_media_total_count"
        private const val SWIPE_REFRESH_THROTTLE_MS = 1_200L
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
        ): Intent = createIntent(
            context, nameQuery, SearchFilterState(typeFilter, dateRange, sizeRangeBytes, details),
            indexedMediaTotalCount
        )

        private const val EXTRA_SAVED_SORT = "saved_sort"
        private const val EXTRA_SAVED_GROUP = "saved_group"
        private const val EXTRA_SAVED_TITLE = "saved_title"

        internal fun categoryIntent(context: Context, filters: SearchFilterState, total: Int): Intent =
            createIntent(context, "", filters, total)
                .putExtra(EXTRA_SAVED_SORT, "date_desc")
                .putExtra(EXTRA_SAVED_GROUP, if (filters.dateRange != null) "date" else "none")

        internal fun savedIntent(
            context: Context, title: String, rule: SavedSearchDefinition, total: Int
        ): Intent = createIntent(context, rule.nameQuery, rule.filters, total)
            .putExtra(EXTRA_SAVED_SORT, rule.sort)
            .putExtra(EXTRA_SAVED_GROUP, rule.group.preferenceValue)
            .putExtra(EXTRA_SAVED_TITLE, title)

        internal fun createIntent(
            context: Context,
            nameQuery: String,
            filters: SearchFilterState,
            indexedMediaTotalCount: Int
        ): Intent {
            return Intent(context, GlobalSearchResultsActivity::class.java).apply {
                putExtra(EXTRA_NAME_QUERY, nameQuery)
                if (filters.hasFilters) putExtra(EXTRA_FILTERS, filters.save())
                putExtra(EXTRA_INDEXED_MEDIA_TOTAL_COUNT, indexedMediaTotalCount)
            }
        }
    }
}
