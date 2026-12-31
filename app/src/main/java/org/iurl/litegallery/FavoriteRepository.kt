package org.iurl.litegallery

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Explicit operations only. A null result means that the caller must discard its snapshot.
 * A missing, replaced or temporarily inaccessible index row never deletes a favorite.
 */
internal class FavoriteRepository(
    private val db: MediaIndexDatabase,
    private val checkpoint: () -> MediaIndexRepository.MediaStoreCheckpoint?,
    private val recoverPending: (suspend () -> Unit)? = null,
    private val resolve: (MediaItem) -> MediaRef?
) {
    companion object {
        const val WINDOW = 128
        const val FIRST_PAGE = 256
        private const val VOLUME = "external_primary"

        fun create(context: Context): FavoriteRepository {
            val app = context.applicationContext
            val db = MediaIndexDatabase.getInstance(app)
            return FavoriteRepository(
                db, MediaIndexRepository(app, db)::readMediaStoreCheckpoint,
                recoverPending = { FavoriteMediaChanges.recover(app, db) },
                resolve = { MediaRefResolver.resolveFile(app.contentResolver, it) }
            )
        }
    }

    private val dao get() = db.favoriteDao()

    private fun MediaItemSkeleton.eligible() =
        id > 0 && size > 0 && dateModified > 0 && path.startsWith('/') && !isRemote

    private val MediaItemSkeleton.type get() = if (isVideo) MEDIA_INDEX_TYPE_VIDEO else MEDIA_INDEX_TYPE_IMAGE

    private data class Source(
        val stamp: MediaIndexRepository.MediaStoreCheckpoint,
        val version: String,
        val scope: String,
        val published: Long
    ) {
        fun allows(video: Boolean) = when (scope) {
            "ALL_FILES", "MEDIA" -> true
            "IMAGES" -> !video
            "VIDEOS" -> video
            else -> false
        }
    }

    private suspend fun published(source: Source): Boolean {
        val state = db.mediaIndexDao().getSyncState("external") ?: return false
        return state.version == source.stamp.version && state.generation == source.stamp.generation &&
            source.published == db.publishedRevision.get()
    }

    private fun revisionFor(albumId: Long?) = if (albumId == null) db.favoriteRevision.get() else db.albumRevision.get()

    private fun Source.stillCurrent(revision: Long, albumId: Long? = null) =
        checkpoint() == stamp && revision == revisionFor(albumId) && published == db.publishedRevision.get()

    private suspend fun source(): Source? {
        val revision = db.publishedRevision.get()
        val stamp = checkpoint() ?: return null
        if (!stamp.reusable || stamp.volumeName != "external") return null
        val version = stamp.version ?: return null
        val scope = version.substringBefore(':')
        val prefix = "$scope:$VOLUME="
        if (!version.startsWith(prefix)) return null
        val value = version.removePrefix(prefix)
        if (value.isBlank() || ", " in value) return null
        val result = Source(stamp, value, scope, revision)
        if (!result.allows(false) && !result.allows(true)) return null
        return result.takeIf { published(it) }
    }

    private suspend fun identify(item: MediaItemSkeleton, source: Source): FavoriteIdentity? {
        if (!source.allows(item.isVideo)) return null
        val added = dao.generation(item.type, item.id, item.path, item.size, item.dateModified) ?: return null
        return FavoriteIdentity(VOLUME, source.version, item.type, item.id, added, item.size, item.dateModified)
    }

    private suspend fun entry(key: FavoriteIdentity) =
        dao.find(key.volumeName, key.sourceVersion, key.mediaType, key.mediaStoreId, key.generationAdded)

    // A delayed tap must not mutate a replacement at the same path, even with identical metadata.
    data class Selection(val item: MediaItemSkeleton, val identity: FavoriteIdentity, val selected: Boolean)

    suspend fun selection(item: MediaItemSkeleton): Selection? {
        if (!item.eligible()) return null
        return withContext(Dispatchers.IO) {
            val source = source() ?: return@withContext null
            val revision = db.favoriteRevision.get()
            val key = identify(item, source) ?: return@withContext null
            val saved = entry(key)
            if (saved != null && !saved.activeFor(key)) return@withContext null
            Selection(item, key, saved != null).takeIf {
                source.stillCurrent(revision)
            }
        }
    }

    private fun FavoriteEntity.activeFor(key: FavoriteIdentity) =
        state == "active" && trashKey == null && identity == key

    /** Resolve a single live provider row before the transaction. Repeating a target is a no-op. */
    suspend fun set(target: Selection, selected: Boolean, nowMs: Long): Boolean = withContext(Dispatchers.IO) {
        val item = target.item
        if (!item.eligible()) return@withContext false
        val source = source() ?: return@withContext false
        val key = target.identity
        if (identify(item, source) != key) return@withContext false
        val live = resolve(item.toMediaItem()) ?: return@withContext false
        if (live.volume != key.volumeName || live.id != item.id || live.isVideo != item.isVideo ||
            live.generationAdded != key.generationAdded || checkpoint() != source.stamp) return@withContext false

        var publish: (() -> Unit)? = null
        val accepted = db.withTransaction {
            if (!published(source) || identify(item, source) != key) return@withTransaction false
            val saved = entry(key)
            if (selected && saved == null && db.mediaChangeDao()
                    .pendingFor(key.sourceVersion, key.mediaType, listOf(key.mediaStoreId))
                    .any { it.source.generationAdded == key.generationAdded }) return@withTransaction false
            if (saved != null && !saved.activeFor(key)) return@withTransaction false
            if (selected == (saved != null)) return@withTransaction true
            if (selected) dao.insert(FavoriteEntity(key, nowMs))
            else check(dao.delete(checkNotNull(saved)) == 1)
            publish = db.favoriteChange(selected || dao.hasEntries())
            true
        }
        publish?.invoke()
        accepted
    }

    /** Called on IO under the same per-batch writer lock as Viewer. No provider IO in Room. */
    internal suspend fun setBatch(
        rows: List<MediaItemSkeleton>,
        scope: SelectionScope,
        selected: Boolean,
        revision: Long,
        nowMs: Long,
        verify: (List<MediaIndexEntity>) -> Set<String>,
        album: VirtualAlbum? = null
    ): BatchActionRunner.Progress {
        require(rows.size in 1..BatchActionRunner.LIMIT)
        val source = checkNotNull(source())
        check(source.published == scope.publishedRevision && source.scope == scope.access.name &&
            revision == revisionFor(album?.id))
        val indexed = db.mediaIndexDao().findByPaths(rows.map { it.path }).associateBy { it.path }
        val candidates = rows.mapNotNull { row ->
            indexed[row.path]?.takeIf {
                row.eligible() && source.allows(row.isVideo) && it.generationAdded > 0 &&
                    it.toMediaItemSkeleton() == row
            }
        }
        val verified = verify(candidates)
        val keys = candidates.filter { it.path in verified }.map {
            FavoriteIdentity(VOLUME, source.version, it.mediaType, it.mediaStoreId,
                it.generationAdded, it.sizeBytes, it.dateModifiedMs)
        }
        check(keys.distinct().size == keys.size && source.stillCurrent(revision, album?.id))
        currentCoroutineContext().ensureActive()
        // Once dispatched, publish the exact result of this short transaction even if the
        // screen stops. A cancelled job may never start the next batch.
        return withContext(NonCancellable) {
            var publish: (() -> Unit)? = null
            val result = db.withTransaction {
                check(published(source) && revision == revisionFor(album?.id))
                if (album != null) {
                    check(db.albumDao().get(album.id) == album)
                    scope.favoriteRevision?.let { check(it == db.favoriteRevision.get()) }
                } else scope.albumRevision?.let { check(it == db.albumRevision.get()) }
                val pending = HashSet<Triple<String, Long, Long>>()
                val saved = keys.groupBy { it.mediaType }.flatMap { (type, items) ->
                    val ids = items.map { it.mediaStoreId }
                    if (selected) db.mediaChangeDao().pendingFor(source.version, type, ids)
                        .mapTo(pending) { it.source.primaryKey() }
                    if (album == null) db.mediaChangeDao().candidates(source.version, type, ids)
                    else db.albumDao().candidates(album.id, source.version, type, ids).map { it.entry }
                }.associateBy { it.identity.primaryKey() }
                val changes = ArrayList<FavoriteEntity>()
                var unchanged = 0
                for (key in keys) {
                    if (key.primaryKey() in pending) continue
                    val old = saved[key.primaryKey()]
                    if (old != null && !old.activeFor(key)) continue
                    if (selected == (old != null)) unchanged++
                    else changes.add(old ?: FavoriteEntity(key, nowMs))
                }
                if (changes.isNotEmpty()) {
                    if (album != null) {
                        val members = changes.map { AlbumMember(album.id, it) }
                        if (selected) db.albumDao().add(members)
                        else check(db.albumDao().remove(members) == members.size)
                        publish = { db.albumRevision.incrementAndGet() }
                    } else {
                        if (selected) dao.insertBatch(changes)
                        else check(dao.deleteBatch(changes) == changes.size)
                        publish = db.favoriteChange(selected || dao.hasEntries())
                    }
                }
                BatchActionRunner.Progress(changes.size, unchanged, rows.size - changes.size - unchanged)
            }
            publish?.invoke()
            result
        }
    }

    // The candidate query already restricts volume and source version. Compare the other
    // primary-key fields first so changed metadata cannot overwrite a pending favorite.
    private fun FavoriteIdentity.primaryKey() = Triple(mediaType, mediaStoreId, generationAdded)

    /** The caller supplies only the settled viewport. Returning the input rows avoids stale badges. */
    suspend fun visible(items: List<MediaItemSkeleton>): Set<MediaItemSkeleton>? {
        require(items.size <= WINDOW)
        val eligible = items.filter { it.eligible() }
        if (eligible.isEmpty()) return emptySet()
        return withContext(Dispatchers.IO) {
            val revision = db.favoriteRevision.get()
            val source = source() ?: return@withContext null
            val rows = eligible.filter { source.allows(it.isVideo) }
            if (rows.isEmpty()) return@withContext emptySet()
            val matches = dao.visible(VOLUME, source.version, rows.map { it.path }).toHashSet()
            rows.filterTo(HashSet()) { it in matches }.takeIf {
                source.stillCurrent(revision)
            }
        }
    }

    // Seek in primary-key order. The display builder handles the requested sort after enumeration.
    class Cursor internal constructor(
        internal val stamp: MediaIndexRepository.MediaStoreCheckpoint,
        internal val published: Long,
        internal val revision: Long,
        internal val video: Boolean,
        internal val afterId: Long,
        internal val albumId: Long? = null
    )

    data class Page(
        val items: List<MediaItemSkeleton>,
        val next: Cursor?,
        val stamp: MediaIndexRepository.MediaStoreCheckpoint,
        val published: Long,
        val revision: Long
    )

    suspend fun page(after: Cursor? = null, albumId: Long? = null): Page? = withContext(Dispatchers.IO) {
        if (after == null) recoverPending?.invoke()
        val revision = revisionFor(albumId)
        // Later pages are protected by the cursor's album ID and revision, including deletion.
        if (after == null && albumId != null && db.albumDao().get(albumId) == null) return@withContext null
        val source = source() ?: return@withContext null
        if (after != null && (after.published != source.published ||
            after.albumId != albumId || after.stamp != source.stamp || after.revision != revision)) return@withContext null

        var video = after?.video ?: !source.allows(false)
        if (!source.allows(video)) return@withContext null
        val type = if (video) MEDIA_INDEX_TYPE_VIDEO else MEDIA_INDEX_TYPE_IMAGE
        // Rechecking the live source dominates small pages. Keep the first batch small, then
        // use the same bound as album and search loads, without weakening the checks.
        val limit = if (after == null) FIRST_PAGE else MediaScanner.CHUNK_SIZE
        suspend fun read(kind: String, start: Long, count: Int) =
            if (albumId == null) dao.page(VOLUME, source.version, kind, start, count)
            else db.albumDao().page(albumId, VOLUME, source.version, kind, start, count)
        val rows = read(type, after?.afterId ?: 0L, limit + 1)
        // Carry the same source and revision across the image/video boundary.
        val page = if (!video && rows.size <= limit && source.allows(true)) {
            val videos = read(MEDIA_INDEX_TYPE_VIDEO, 0L, limit + 1 - rows.size)
            video = true
            rows + videos
        } else rows
        val next = when {
            page.size <= limit -> null
            else -> {
                val last = page[limit - 1]
                Cursor(source.stamp, source.published, revision, video, if (last.isVideo == video) last.id else 0L, albumId)
            }
        }
        val items = if (next == null) page else page.subList(0, limit)
        Page(items, next, source.stamp, source.published, revision).takeIf { source.stillCurrent(revision, albumId) }
    }
}
