package org.iurl.litegallery

import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One bounded, settled viewport shared by flat and grouped results. Never read storage from bind. */
internal class GridFavorites(
    private val owner: AppCompatActivity,
    private val list: RecyclerView,
    private val itemAt: (Int) -> MediaItemSkeleton?,
    private val collectionCurrent: (() -> Boolean)?,
    private val collectionChanged: (() -> Unit)?,
    private val removeMember: ((View) -> Unit)?
) : RecyclerView.OnScrollListener(), RecyclerView.OnChildAttachStateChangeListener, View.OnClickListener {
    private val db = MediaIndexDatabase.getInstance(owner)
    private val repository by lazy { FavoriteRepository.create(owner) }
    private var enabled = false
    private var revision: Long? = null
    private var published = -1L
    private var loading = false
    private var dragging = false
    private var selecting = false
    private var window: List<MediaItemSkeleton> = emptyList()
    private var saved: Set<MediaItemSkeleton> = emptySet()
    private var read: Job? = null
    private var lookup: Job? = null
    private var popup: PopupMenu? = null
    private var undo: Snackbar? = null
    private val pending = Runnable { refresh() }

    private val watch = owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                db.favoriteSource.combine(db.favoriteWindows) { source, version -> source to version }
                    .collect { (source, version) ->
                        enabled = source && !LocalMediaAccess.scope(owner).mustRefresh
                        revision = version
                        if (selecting) return@collect
                        reset()
                        // A completed edit on an idle grid should be visible immediately.
                        settle(delayMs = 0L)
                    }
            } finally {
                enabled = false
                revision = null
                undo?.dismiss()
                reset()
            }
        }
    }

    init {
        list.addOnChildAttachStateChangeListener(this)
        list.addOnScrollListener(this)
    }

    fun release() {
        list.removeOnChildAttachStateChangeListener(this)
        list.removeOnScrollListener(this)
        watch.cancel()
        cancelPending()
    }

    private fun row(child: View): MediaItemSkeleton? {
        val bound = child.findViewById<View>(R.id.favoriteOptions)?.tag as? MediaItemSkeleton ?: return null
        return bound.takeIf { it == itemAt(list.getChildAdapterPosition(child)) }
    }

    override fun onChildViewAttachedToWindow(view: View) {
        val button = view.findViewById<View>(R.id.favoriteOptions) ?: return
        val item = button.tag as? MediaItemSkeleton ?: return
        render(button, item)
    }

    override fun onChildViewDetachedFromWindow(view: View) = Unit

    // In-place metadata binds and reattached cached holders follow different RecyclerView paths.
    fun bind(view: View, item: MediaItemSkeleton) {
        val button = view.findViewById<View>(R.id.favoriteOptions)
        button.tag = item
        if (view.isAttachedToWindow) render(button, item)
    }

    private fun render(button: View, item: MediaItemSkeleton) {
        if (selecting) return
        val eligible = enabled && !loading && item.id > 0 && item.size > 0 && item.dateModified > 0 && item.path.startsWith('/')
        button.visibility = if (eligible) View.VISIBLE else View.GONE
        if (eligible && !button.hasOnClickListeners()) button.setOnClickListener(this)
        // FavoriteResults has already verified every row before the final submission.
        val starred = eligible && (collectionCurrent?.invoke() ?: (saved.isNotEmpty() && current() && item in saved))
        if (button.isActivated != starred) {
            button.isActivated = starred
            button.contentDescription = owner.getString(
                if (starred) R.string.favorite_saved_options else R.string.favorite_options
            )
        }
    }

    private fun repaint() {
        for (i in 0 until list.childCount) onChildViewAttachedToWindow(list.getChildAt(i))
    }

    private fun current() = revision == db.favoriteRevision.get() && published == db.publishedRevision.get()

    private fun cancelPending() {
        list.removeCallbacks(pending)
        read?.cancel()
        read = null
        lookup?.cancel()
        lookup = null
        popup?.dismiss()
        popup = null
    }

    fun reset() {
        cancelPending()
        window = emptyList()
        saved = emptySet()
        repaint()
    }

    fun loading(value: Boolean) {
        loading = value
        if (value) reset() else {
            repaint()
            settle()
        }
    }

    fun selecting(value: Boolean) {
        selecting = value
        undo?.dismiss()
        reset()
        if (!value) settle()
    }

    fun dragging(value: Boolean) {
        dragging = value
        if (value) cancelPending() else settle()
    }

    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
        if (newState == RecyclerView.SCROLL_STATE_IDLE) settle() else cancelPending()
    }

    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
        // scrollToPosition and layout changes can move the viewport without changing scroll state.
        if (!dragging && recyclerView.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
            // A metadata payload can cause a zero-distance layout while a menu has focus.
            if (dx != 0 || dy != 0) cancelPending()
            settle()
        }
    }

    private fun idle() = enabled && !selecting && !loading && !dragging && list.scrollState == RecyclerView.SCROLL_STATE_IDLE

    // 100ms pauses between consecutive short scrolls can exceed 120ms on slower frames.
    fun settle(delayMs: Long = 220L) {
        if (collectionCurrent != null || revision == null || !idle()) return
        list.removeCallbacks(pending)
        list.postDelayed(pending, delayMs)
    }

    private fun refresh() {
        if (!idle() || !list.isShown || revision == null) return
        if (list.hasPendingAdapterUpdates() || list.isLayoutRequested) {
            list.doOnPreDraw { settle() }
            return
        }
        val rows = ArrayList<MediaItemSkeleton>(minOf(list.childCount, FavoriteRepository.WINDOW))
        for (i in 0 until list.childCount) {
            val view = list.getChildAt(i)
            if (view.bottom > list.paddingTop && view.top < list.height - list.paddingBottom) {
                row(view)?.let { rows.add(it) }
                if (rows.size == FavoriteRepository.WINDOW) break
            }
        }
        if (rows.isEmpty() || current() && window == rows) return
        val index = db.publishedRevision.get()
        read?.cancel()
        read = owner.lifecycleScope.launch {
            val matches = try {
                FavoriteEdits.awaitIdle()
                if (BuildConfig.DEBUG) android.util.Log.d("FavoriteBadges", "window=${rows.size}")
                repository.visible(rows)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            coroutineContext.ensureActive()
            if (!idle() || revision != db.favoriteRevision.get() || index != db.publishedRevision.get()) return@launch
            published = index
            window = if (matches == null) emptyList() else rows
            saved = matches.orEmpty()
            repaint()
        }
    }

    override fun onClick(button: View) {
        if (!idle() || list.hasPendingAdapterUpdates()) return
        val child = list.findContainingItemView(button) ?: return
        val item = row(child) ?: return
        val index = db.publishedRevision.get()
        val version = db.favoriteRevision.get()
        fun valid() = idle() && child.parent === list && row(child) == item &&
            db.publishedRevision.get() == index && db.favoriteRevision.get() == version
        lookup?.cancel()
        popup?.dismiss()
        lookup = owner.lifecycleScope.launch {
            val target = try {
                FavoriteEdits.awaitIdle()
                repository.selection(item)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (!valid()) return@launch
            if (target == null) {
                Toast.makeText(owner, R.string.favorites_retry, Toast.LENGTH_SHORT).show()
                return@launch
            }
            popup = PopupMenu(owner, button).apply {
                menu.add(if (target.selected) R.string.favorite_remove else R.string.favorite_add)
                if (removeMember != null) {
                    menu.add(0, R.id.action_remove_album, 0, R.string.manual_album_remove)
                }
                setOnMenuItemClickListener {
                    if (valid()) {
                        if (it.itemId == R.id.action_remove_album) removeMember?.invoke(child)
                        else change(target, !target.selected)
                    }
                    true
                }
                setOnDismissListener { popup = null }
                show()
            }
        }
    }

    private fun change(target: FavoriteRepository.Selection, selected: Boolean) {
        undo?.dismiss()
        owner.lifecycleScope.launch {
            val success = withContext(NonCancellable) {
                FavoriteEdits.writer.withLock {
                    try {
                        repository.set(target, selected, System.currentTimeMillis())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
            }
            coroutineContext.ensureActive()
            if (!enabled) return@launch
            if (!success) {
                Toast.makeText(owner, R.string.favorite_error, Toast.LENGTH_SHORT).show()
                return@launch
            }
            collectionChanged?.invoke()
            if (!selected) {
                val version = db.favoriteRevision.get()
                undo = Snackbar.make(list, R.string.favorite_removed, Snackbar.LENGTH_LONG)
                    .setAction(R.string.folder_undo) {
                        if (enabled && db.favoriteRevision.get() == version) change(target, true)
                    }.also { it.show() }
            }
        }
    }
}
