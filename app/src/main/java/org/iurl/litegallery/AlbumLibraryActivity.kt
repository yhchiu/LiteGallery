package org.iurl.litegallery

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.iurl.litegallery.databinding.ActivityAlbumLibraryBinding
import org.iurl.litegallery.databinding.ItemSmartAlbumBinding
import org.iurl.litegallery.theme.ThemeVariant

/** Only the foreground library watches shortcut changes. No counts, thumbnails or media queries. */
class AlbumLibraryActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAlbumLibraryBinding
    private val searches = SavedSearchUi(this)
    private val manual by lazy { AlbumDialogs(this) }
    private val adapter = AlbumAdapter { album, direct ->
        if (!album.manual) searches.preview(album.id, album.revision, direct, ::open)
        else manual.get(album.id, album.revision) { row ->
            if (!direct) manual.manage(row)
            else if (!opening) {
                opening = true
                results.launch(GlobalSearchResultsActivity.albumIntent(this, row))
            }
        }
    }
    private var offset = 0
    private var watch: Job? = null
    private var opening = false
    private var mediaChanged = false

    private val results = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        opening = false
        if (result.resultCode == RESULT_OK &&
            result.data?.getBooleanExtra(MediaViewerActivity.RESULT_MEDIA_CHANGED, false) == true) {
            reportChange()
        }
    }

    private fun reportChange() {
        mediaChanged = true
        setResult(RESULT_OK, Intent().putExtra(MediaViewerActivity.RESULT_MEDIA_CHANGED, true))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.applyTheme(this)
        ThemeHelper.applyPackTheme(this, ThemeVariant.NoActionBar)
        super.onCreate(savedInstanceState)
        ThemeHelper.captureCustomThemeGeneration(this)
        binding = ActivityAlbumLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        offset = savedInstanceState?.getInt(STATE_OFFSET) ?: 0
        if (savedInstanceState?.getBoolean(STATE_CHANGED) == true) reportChange()
        binding.toolbar.setNavigationOnClickListener { finish() }
        if (AlbumFeatures.LARGE_FILE_ENTRY) {
            binding.toolbar.menu.add(R.string.large_files).setOnMenuItemClickListener {
                MediaCategories.largeFiles(this) { category(SearchFilterState(sizeRangeBytes = it)) }
                true
            }
        }
        binding.toolbar.menu.add(R.string.modified_timeline).setOnMenuItemClickListener {
            MediaCategories.month(this) { category(SearchFilterState(dateRange = it)) }
            true
        }
        binding.addAlbum.isVisible = manual.canCreate || AlbumFeatures.SMART_SHORTCUTS
        binding.addAlbum.setOnClickListener { manual.newAlbum { searches.browse(::open) } }
        binding.previousPage.setOnClickListener { load(offset - PAGE_SIZE) }
        binding.nextPage.setOnClickListener { load(offset + PAGE_SIZE) }
        binding.albumItems.layoutManager = LinearLayoutManager(this)
        binding.albumItems.adapter = adapter
        ThemeHelper.applyRuntimeCustomColors(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_OFFSET, offset)
        outState.putBoolean(STATE_CHANGED, mediaChanged)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (!ThemeHelper.checkAndRecreateForCustomThemeChange(this)) load(offset)
    }

    override fun onPause() {
        watch?.cancel()
        watch = null
        super.onPause()
    }

    private fun category(filters: SearchFilterState) {
        if (opening || LocalMediaAccess.scope(this) == LocalMediaAccess.NONE) return
        opening = true
        results.launch(GlobalSearchResultsActivity.categoryIntent(this, filters, total()))
    }

    private fun total() = if (!mediaChanged && LocalMediaAccess.scope(this).fullLibrary) {
        intent.getIntExtra(EXTRA_TOTAL, 0)
    } else 0

    private fun open(row: SavedSearch, rule: SavedSearchDefinition) {
        if (opening) return
        opening = true
        results.launch(GlobalSearchResultsActivity.savedIntent(this, row.name, rule, total()))
    }

    private fun load(start: Int) {
        watch?.cancel()
        var moved = offset != start
        offset = start
        if (moved || adapter.itemCount == 0) status(R.string.loading)
        watch = lifecycleScope.launch {
            try {
                val dao = MediaIndexDatabase.getInstance(applicationContext).albumDao()
                val current = coroutineContext[Job]
                dao.library(PAGE_SIZE + 1, start).collectLatest { rows ->
                    if (rows.isEmpty()) {
                        if (start > 0) load(start - PAGE_SIZE) else status(R.string.album_library_empty)
                        return@collectLatest
                    }
                    val page = withContext(Dispatchers.Default) {
                        rows.take(PAGE_SIZE).map { row ->
                            val summary = if (row.manual) getString(R.string.manual_album)
                            else SavedSearchCodec.decode(row.definitionVersion ?: -1, row.definitionJson.orEmpty())
                                ?.let { savedSearchSummary(it, separator = " · ") }
                                ?: getString(R.string.saved_search_invalid)
                            AlbumRow(row.id, row.updatedAt, row.name, summary, row.manual)
                        }
                    }
                    val hasNext = rows.size > PAGE_SIZE
                    adapter.submitList(page) {
                        if (current?.isActive != true) return@submitList
                        binding.statusPanel.isVisible = false
                        binding.albumItems.isVisible = true
                        binding.pages.isVisible = start > 0 || hasNext
                        binding.previousPage.isEnabled = start > 0
                        binding.nextPage.isEnabled = hasNext
                        binding.pageNumber.text = getString(R.string.playback_history_page, start / PAGE_SIZE + 1)
                        if (moved) {
                            binding.albumItems.scrollToPosition(0)
                            moved = false
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                status(R.string.album_library_error)
            }
        }
    }

    private fun status(message: Int) {
        binding.albumItems.isVisible = false
        binding.pages.isVisible = false
        binding.statusPanel.isVisible = true
        binding.status.setText(message)
        binding.statusAction.isVisible = message != R.string.loading
        if (message == R.string.album_library_empty) {
            adapter.submitList(null)
            binding.statusAction.isVisible = binding.addAlbum.isVisible
            if (AlbumFeatures.SMART_SHORTCUTS) {
                binding.statusAction.setText(R.string.album_library_add)
                binding.statusAction.setOnClickListener { searches.browse(::open) }
            } else {
                binding.statusAction.setText(R.string.manual_album_create)
                binding.statusAction.setOnClickListener { binding.addAlbum.performClick() }
            }
        } else {
            binding.statusAction.setText(R.string.refresh)
            binding.statusAction.setOnClickListener { load(offset) }
        }
    }

    companion object {
        private const val PAGE_SIZE = 32
        private const val EXTRA_TOTAL = "album_library_total"
        private const val STATE_OFFSET = "album_library_offset"
        private const val STATE_CHANGED = "album_library_changed"

        internal fun createIntent(context: Context, total: Int) =
            Intent(context, AlbumLibraryActivity::class.java).putExtra(EXTRA_TOTAL, total)
    }
}

private data class AlbumRow(val id: Long, val revision: Long, val name: String, val summary: String, val manual: Boolean)

private class AlbumAdapter(private val onClick: (AlbumRow, Boolean) -> Unit) :
    ListAdapter<AlbumRow, AlbumAdapter.Holder>(object : DiffUtil.ItemCallback<AlbumRow>() {
        override fun areItemsTheSame(old: AlbumRow, new: AlbumRow) = old.id == new.id && old.manual == new.manual
        override fun areContentsTheSame(old: AlbumRow, new: AlbumRow) = old == new
    }) {
    init {
        stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
    }

    class Holder(val binding: ItemSmartAlbumBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemSmartAlbumBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position)
        with(holder.binding) {
            albumKind.setImageResource(if (row.manual) R.drawable.ic_folder else R.drawable.ic_search)
            albumName.text = row.name
            albumSummary.text = row.summary
            albumOptions.isVisible = !row.manual || AlbumFeatures.MANUAL_EDITS
            albumOptions.contentDescription = root.context.getString(R.string.album_library_options, row.name)
            albumOptions.setOnClickListener { onClick(row, false) }
            root.setOnClickListener { onClick(row, true) }
        }
    }
}
