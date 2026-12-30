package org.iurl.litegallery

import android.os.Build
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.iurl.litegallery.databinding.ActivityMediaViewerBinding

// Reads after Back or rotation must see a tap even when the Room write is still pending.
internal object FavoriteEdits {
    val writer = Mutex()
    suspend fun awaitIdle() = writer.withLock { }
}

/** One settled page at a time. No collection, polling, or reads for hidden controls. */
internal class ViewerFavorites(
    private val owner: MediaViewerActivity,
    private val binding: ActivityMediaViewerBinding,
    private val current: () -> MediaItem?,
    private val committed: (MediaItemSkeleton, Boolean) -> Unit
) {
    private val repository by lazy { FavoriteRepository.create(owner.applicationContext) }
    private var lookup: Job? = null
    private var retry = false
    private var page: MediaItemSkeleton? = null
    private var menu: MenuItem? = null
    private var undo: Snackbar? = null
    private var edit: Edit? = null

    private class Edit(val target: FavoriteRepository.Selection) {
        var saved = target.selected
        var desired = saved
        var writing = false
    }

    init {
        binding.favoriteButton.setOnClickListener { toggle() }
    }

    fun menuItem(item: MenuItem?) {
        menu = item
        if (item != null) bind(current())
    }

    fun clear() {
        if (page == null && menu == null && binding.favoriteButton.visibility == View.GONE) return
        lookup?.cancel()
        lookup = null
        page = null
        retry = false
        edit = null
        undo?.dismiss()
        undo = null
        render()
    }

    fun bind(item: MediaItem?) {
        if (owner.intent.action == android.content.Intent.ACTION_VIEW || item == null ||
            item.isRemote || item.id <= 0 || !item.path.startsWith('/') ||
            item.size <= 0 || item.dateModified <= 0 || Build.VERSION.SDK_INT < 30 ||
            (binding.favoriteButton.parent == null && menu == null)) {
            clear()
            return
        }
        val row = MediaItemSkeleton(item.id, item.path, item.name, item.dateModified, item.size, item.isVideo)
        if (page == row && (edit != null || lookup?.isActive == true)) {
            render()
            return
        }
        clear()
        if (LocalMediaAccess.scope(owner).mustRefresh) return
        page = row
        render()
        lookup = owner.lifecycleScope.launch {
            val selection = try {
                FavoriteEdits.awaitIdle()
                repository.selection(row)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (page != row || current()?.path != row.path) return@launch
            lookup = null
            retry = selection == null
            edit = selection?.let(::Edit)
            render()
        }
    }

    private fun render() {
        val enabled = edit != null || retry
        val selected = edit?.desired == true
        val label = when {
            retry -> R.string.retry
            selected -> R.string.favorite_remove
            else -> R.string.favorite_add
        }
        val icon = if (selected) R.drawable.ic_star else R.drawable.ic_star_border
        binding.favoriteButton.apply {
            visibility = if (page != null) View.VISIBLE else View.GONE
            isSelected = selected
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.5f
            contentDescription = owner.getString(label)
        }
        binding.favoriteIcon.setImageResource(icon)
        binding.favoriteLabel.setText(when {
            retry -> R.string.retry
            selected -> R.string.favorite_saved
            else -> R.string.favorite_short
        })
        menu?.apply {
            isVisible = page != null
            isEnabled = enabled
            setTitle(label)
            setIcon(icon)
        }
    }

    fun toggle() {
        if (retry) {
            Toast.makeText(owner, R.string.favorites_retry, Toast.LENGTH_SHORT).show()
            bind(current())
            return
        }
        val state = edit ?: return
        val item = current() ?: return
        if (state.target.item.path != item.path || state.target.item.id != item.id ||
            item.isVideo != state.target.item.isVideo) return
        undo?.dismiss()
        state.desired = !state.desired
        render()
        if (state.writing) return
        state.writing = true
        owner.lifecycleScope.launch {
            // Finish only explicit taps across Activity destruction. A burst of taps on this
            // row changes one desired state, without scheduling a transaction per tap.
            val success = withContext(NonCancellable) {
                FavoriteEdits.writer.withLock {
                    try {
                        while (state.desired != state.saved) {
                            val selected = state.desired
                            if (!repository.set(state.target, selected, System.currentTimeMillis())) {
                                return@withLock false
                            }
                            state.saved = selected
                        }
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
            }
            coroutineContext.ensureActive()
            state.writing = false
            committed(state.target.item, state.saved)
            if (!success) {
                Toast.makeText(owner, R.string.favorite_error, Toast.LENGTH_SHORT).show()
                if (state === edit) {
                    clear()
                    bind(current())
                }
            } else if (state === edit && !state.saved) {
                undo = Snackbar.make(binding.root, R.string.favorite_removed, Snackbar.LENGTH_LONG)
                    .setAnchorView(binding.bottomOverlay)
                    .setAction(R.string.folder_undo) { if (state === edit && !state.desired) toggle() }
                    .also { it.show() }
            }
        }
    }
}
