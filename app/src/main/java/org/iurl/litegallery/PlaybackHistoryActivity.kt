package org.iurl.litegallery

import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.iurl.litegallery.PlaybackHistoryStore.Companion.PAGE_SIZE
import org.iurl.litegallery.databinding.ActivityPlaybackHistoryBinding
import org.iurl.litegallery.theme.ThemeVariant
import java.io.File

/** Holds only the visible page. No thumbnails, directory requests or implicit index refresh. */
class PlaybackHistoryActivity : AppCompatActivity() {
    private lateinit var binding: ActivityPlaybackHistoryBinding
    private val store by lazy { PlaybackHistoryActions.store(applicationContext) }
    private var offset = 0
    private var scope: LocalMediaAccess? = null
    private var query: Job? = null
    private var watch: Job? = null
    private var removal: AlertDialog? = null
    private var viewerKey: String? = null
    private val changes = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (scope != null) invalidatePage()
        }
    }
    private val preferences = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PLAYBACK_MODE) refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.applyTheme(this)
        ThemeHelper.applyPackTheme(this, ThemeVariant.NoActionBar)
        super.onCreate(savedInstanceState)
        ThemeHelper.captureCustomThemeGeneration(this)
        binding = ActivityPlaybackHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        binding.historyItems.layoutManager = LinearLayoutManager(this)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.clearHistory.setOnClickListener { PlaybackHistoryActions.confirmClear(this) }
        binding.refresh.setOnClickListener { refresh() }
        binding.previousPage.setOnClickListener { load(offset - PAGE_SIZE) }
        binding.nextPage.setOnClickListener { load(offset + PAGE_SIZE) }
        offset = savedInstanceState?.getInt(STATE_OFFSET) ?: 0
        LocalVolumeChanges.observe(this) { _, _, resumed -> if (resumed) invalidatePage() }
        ThemeHelper.applyRuntimeCustomColors(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_OFFSET, offset)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        releaseViewerKey()
        if (ThemeHelper.checkAndRecreateForCustomThemeChange(this)) return
        PreferenceManager.getDefaultSharedPreferences(this).registerOnSharedPreferenceChangeListener(preferences)
        refresh()
    }

    override fun onPause() {
        PreferenceManager.getDefaultSharedPreferences(this).unregisterOnSharedPreferenceChangeListener(preferences)
        stopWatching()
        status(R.string.loading)
        super.onPause()
    }

    override fun onDestroy() {
        releaseViewerKey()
        super.onDestroy()
    }

    private fun releaseViewerKey() {
        viewerKey?.let(FolderMediaRepository::invalidate)
        viewerKey = null
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && scope != null && scope != LocalMediaAccess.scope(this)) invalidatePage()
    }

    private fun stopWatching() {
        query?.cancel()
        watch?.cancel()
        if (scope != null) contentResolver.unregisterContentObserver(changes)
        scope = null
    }

    private fun invalidatePage() {
        stopWatching()
        status(R.string.playback_history_changed, retry = true)
    }

    private fun refresh() {
        stopWatching()
        val enabled = playbackMode(this) != PLAYBACK_OFF
        binding.clearHistory.isVisible = enabled
        if (!enabled) return status(R.string.playback_history_off)
        val access = LocalMediaAccess.scope(this)
        if (Build.VERSION.SDK_INT < 30 || (!access.fullLibrary && access != LocalMediaAccess.VIDEOS)) {
            return status(R.string.playback_history_unavailable, retry = true)
        }
        status(R.string.loading)
        scope = access
        try {
            contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, changes)
            contentResolver.registerContentObserver(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), true, changes)
        } catch (_: SecurityException) {
            stopWatching()
            return status(R.string.playback_history_unavailable, retry = true)
        }
        // Observe only the small history table, only while visible. The initial emission loads page one.
        watch = lifecycleScope.launch {
            try {
                MediaIndexDatabase.getInstance(applicationContext).invalidationTracker
                    .createFlow("playback_history").collect { load(offset) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status(R.string.playback_history_unavailable, retry = true)
            }
        }
    }

    private fun status(text: Int, retry: Boolean = false) {
        removal?.dismiss()
        removal = null
        binding.historyItems.isVisible = false
        binding.historyItems.adapter = null
        binding.pages.isVisible = false
        binding.statusPanel.isVisible = true
        binding.status.setText(text)
        binding.refresh.isVisible = retry
    }

    private fun request(action: suspend () -> Unit) {
        query?.cancel()
        status(R.string.loading)
        query = lifecycleScope.launch {
            try {
                PlaybackHistoryActions.awaitWrites()
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status(R.string.playback_history_unavailable, retry = true)
            }
        }
    }

    private fun current() = !isFinishing && !isDestroyed && scope == LocalMediaAccess.scope(this) &&
        playbackMode(this) != PLAYBACK_OFF

    private fun load(start: Int) = request {
        var target = start
        var page = store.page(target)
        // Deleting the last entry on a page goes back one page. Clearing everything goes to the start.
        if (target > 0 && page?.rows?.isEmpty() == true) {
            target -= PAGE_SIZE
            page = store.page(target)
        }
        if (!current() || page == null) return@request status(R.string.playback_history_unavailable, true)
        if (page.rows.isEmpty()) {
            offset = 0
            return@request status(R.string.playback_history_empty)
        }
        offset = target
        binding.historyItems.adapter = PlaybackHistoryAdapter(page.rows, ::open, ::confirmRemove)
        binding.historyItems.scrollToPosition(0)
        binding.historyItems.isVisible = true
        binding.statusPanel.isVisible = false
        binding.pages.isVisible = offset > 0 || page.hasNext
        binding.previousPage.isEnabled = offset > 0
        binding.nextPage.isEnabled = page.hasNext
        binding.pageNumber.text = getString(R.string.playback_history_page, offset / PAGE_SIZE + 1)
    }

    private fun confirmRemove(row: RecentVideo) {
        if (!current()) return invalidatePage()
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.playback_history_remove)
            .setMessage(getString(R.string.playback_history_remove_message, row.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.playback_history_remove) { _, _ ->
                PlaybackHistoryActions.remove(this, row.history.video)
            }.show()
        removal = dialog
        ThemeHelper.applyRuntimeCustomColors(dialog)
    }

    private fun open(row: RecentVideo) = request {
        val item = store.resolve(row, ::readable)
        if (item == null || !current()) return@request status(R.string.playback_history_missing, true)
        // A single-use virtual collection prevents a missing snapshot from scanning a real directory.
        val key = FolderMediaRepository.newSearchKey()
        viewerKey = key
        FolderMediaRepository.put(key, listOf(item))
        startActivity(Intent(this, MediaViewerActivity::class.java)
            .putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, key))
    }

    /** IO only. A stale path or recycled MediaStore ID must not open an unrelated file. */
    private fun readable(row: RecentVideo): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val key = row.history.video
        val videos = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = ContentUris.withAppendedId(videos, key.mediaStoreId)
        val projection = arrayOf(MediaColumns.DATA, MediaColumns.GENERATION_ADDED, MediaColumns.SIZE,
            MediaColumns.DATE_MODIFIED, MediaColumns.IS_PENDING, MediaColumns.IS_TRASHED)
        return contentResolver.query(uri, projection, null, null, null)?.use {
            it.moveToFirst() && it.getString(0) == row.path && it.getLong(1) == key.generationAdded &&
                it.getLong(2) == key.sizeBytes && it.getLong(3) * 1000L == key.dateModifiedMs &&
                it.getInt(4) == 0 && it.getInt(5) == 0 && File(row.path).let { file ->
                    file.isFile && file.canRead() && file.length() == key.sizeBytes
                }
        } == true
    }

    private companion object {
        const val STATE_OFFSET = "historyOffset"
    }
}
