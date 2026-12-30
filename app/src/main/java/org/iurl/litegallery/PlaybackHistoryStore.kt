package org.iurl.litegallery

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Never refresh the index on behalf of playback. Skip stale or ambiguous sources. */
internal class PlaybackHistoryStore(
    private val db: MediaIndexDatabase,
    private val enabled: () -> Boolean,
    private val checkpoint: () -> MediaIndexRepository.MediaStoreCheckpoint?
) {
    private val dao get() = db.playbackHistoryDao()

    private fun current(): MediaIndexRepository.MediaStoreCheckpoint? {
        if (!enabled()) return null
        val source = checkpoint() ?: return null
        val version = source.version ?: return null
        if (!source.reusable || source.volumeName != "external") return null
        when (version.substringBefore(':')) {
            "ALL_FILES", "MEDIA", "VIDEOS" -> Unit
            else -> return null
        }
        return source.takeIf {
            version.substringAfter(':').startsWith("external_primary=") && version.substringAfter('=').isNotBlank()
        }
    }

    // Capture the revision synchronously, before any queued work can race a clear.
    fun open(item: MediaItem): Visit? {
        if (!enabled() || !item.isVideo || item.id <= 0 || item.size <= 0 ||
            !item.path.startsWith('/') || item.isRemote) return null
        return Visit(item, db.playbackRevision)
    }

    inner class Visit internal constructor(private val item: MediaItem, private val revision: Long) {
        private var video: PlaybackVideo? = null

        fun active() = revision == db.playbackRevision && enabled()

        private suspend fun identify(source: MediaIndexRepository.MediaStoreCheckpoint) =
            dao.identify(item.id, item.path, item.size, item.dateModified,
                checkNotNull(source.version), source.generation)

        /** Resolve once before the first save. A replacement must never inherit an open visit. */
        suspend fun load(): PlaybackProgress? = withContext(Dispatchers.IO) {
            if (!active()) return@withContext null
            val published = db.publishedRevision.get()
            val source = current() ?: return@withContext null
            val match = identify(source) ?: return@withContext null
            val saved = dao.entry(item.id)
            if (current() != source || !active() || published != db.publishedRevision.get()) return@withContext null
            video = match
            saved?.takeIf { it.video == match }?.let {
                PlaybackProgress(it.positionMs, it.durationMs, it.completed).takeIf { progress -> progress.valid }
            }
        }

        suspend fun save(progress: PlaybackProgress, atMs: Long): Boolean = withContext(Dispatchers.IO) {
            val original = video ?: return@withContext false
            if (!progress.valid || !active()) return@withContext false
            val source = current() ?: return@withContext false
            db.withTransaction {
                if (!active() || identify(source) != original) return@withTransaction false
                dao.save(PlaybackHistoryEntry(original, progress.positionMs, progress.durationMs,
                    atMs, progress.completed))
                dao.trim()
                true
            }
        }
    }

    suspend fun recent(offset: Int): List<RecentVideo> = withContext(Dispatchers.IO) {
        if (offset !in 0..99) return@withContext emptyList()
        val revision = db.playbackRevision
        val published = db.publishedRevision.get()
        val source = current() ?: return@withContext emptyList()
        val rows = dao.recent(checkNotNull(source.version), source.generation, 20, offset)
        if (current() == source && db.playbackRevision == revision && published == db.publishedRevision.get())
            rows else emptyList()
    }

    // Clearing must remain available with the feature off or permissions revoked.
    suspend fun remove(video: PlaybackVideo) = db.withTransaction {
        val removed = dao.remove(video.mediaStoreId, video.sourceVersion, video.generationAdded,
            video.dateModifiedMs, video.sizeBytes)
        if (removed > 0) db.playbackRevision++
    }

    suspend fun clearAll() = db.withTransaction {
        dao.clearAll()
        db.playbackRevision++
    }
}
