package org.iurl.litegallery

import android.content.Context
import android.os.Build
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** A single explicit collection read. No media scan on an empty collection or an unsupported grant. */
internal class FavoriteResults(private val app: Context, val albumId: Long? = null) {
    private fun revisionNow() = if (albumId == null) db.favoriteRevision.get() else db.albumRevision.get()
    private val db by lazy { MediaIndexDatabase.getInstance(app) }
    private val index by lazy { MediaIndexRepository(app, db) }
    private var stamp: MediaIndexRepository.MediaStoreCheckpoint? = null
    private var revision = -1L
    private var published = -1L
    var error = R.string.favorites_retry
        private set

    private fun requireSource(): MediaIndexRepository.MediaStoreCheckpoint {
        error = if (albumId == null) R.string.favorites_permission else R.string.manual_album_permission
        check(!LocalMediaAccess.scope(app).mustRefresh)
        error = if (albumId == null) R.string.favorites_unavailable else R.string.manual_album_unavailable
        check(Build.VERSION.SDK_INT >= 30)
        val source = index.readMediaStoreCheckpoint()
        check(source.reusable)
        error = R.string.favorites_retry
        return source
    }

    fun unchanged() = revision == revisionNow() && published == db.publishedRevision.get()

    suspend fun stillCurrent(): Boolean {
        FavoriteEdits.awaitIdle()
        return withContext(Dispatchers.IO) { stamp == requireSource() && unchanged() }
    }

    // Consumed by prepareSearchPages on IO. Pages use the favorite PK, then the shared
    // display builder sorts the final snapshot. The Viewer resolves previews by path.
    fun pages(): Flow<LoadEvent> = flow {
        FavoriteEdits.awaitIdle()
        val source = requireSource()
        revision = revisionNow()
        published = db.publishedRevision.get()
        val present = if (albumId == null) db.favoriteDao().hasEntries() else {
            checkNotNull(db.albumDao().get(albumId))
            db.albumDao().hasMembers(albumId)
        }
        if (!present) {
            stamp = source
            emit(LoadEvent.FirstScreen(emptyList()))
            emit(LoadEvent.Progress(emptyList(), 0, true))
            return@flow
        }
        val state = db.mediaIndexDao().getSyncState(source.volumeName)
        if (state?.version != source.version || state?.generation != source.generation) {
            index.synchronizeIndexIfNeeded()
        }
        val favorites = FavoriteRepository.create(app)
        var page = checkNotNull(favorites.page(albumId = albumId))
        revision = page.revision
        published = page.published
        stamp = page.stamp
        var total = page.items.size
        emit(LoadEvent.FirstScreen(page.items))
        if (page.next == null) emit(LoadEvent.Progress(emptyList(), total, true))
        while (page.next != null) {
            page = checkNotNull(favorites.page(page.next, albumId))
            total += page.items.size
            emit(LoadEvent.Progress(page.items, total, page.next == null))
        }
    }
}

/** Restore the first visible media row or its nearest neighbour after removing a favorite. */
internal class FavoriteAnchor private constructor(
    private val path: String,
    private val position: Int,
    private val offset: Int
) {
    companion object {
        fun capture(view: RecyclerView, grid: MediaGridPresenter): FavoriteAnchor? {
            val layout = view.layoutManager as? LinearLayoutManager ?: return null
            for (i in layout.findFirstVisibleItemPosition()..layout.findLastVisibleItemPosition()) {
                val row = grid.itemAt(i) ?: continue
                val child = layout.findViewByPosition(i) ?: continue
                return FavoriteAnchor(row.path, i, layout.getDecoratedTop(child) - view.paddingTop)
            }
            return null
        }
    }

    fun restore(view: RecyclerView, grid: MediaGridPresenter) {
        val layout = view.layoutManager as? LinearLayoutManager ?: return
        val count = view.adapter?.itemCount ?: return
        if (count == 0) return
        val near = position.coerceIn(0, count - 1)
        val start = maxOf(0, near - FavoriteRepository.WINDOW)
        val end = minOf(count - 1, near + FavoriteRepository.WINDOW)
        val target = (start..end).firstOrNull { grid.itemAt(it)?.path == path } ?: near
        layout.scrollToPositionWithOffset(target, offset)
    }
}
