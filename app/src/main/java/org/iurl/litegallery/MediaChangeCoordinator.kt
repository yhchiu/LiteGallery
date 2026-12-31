package org.iurl.litegallery

import androidx.room.withTransaction
import java.util.UUID

/** IO is performed by the caller between prepare and resolve, never inside a Room transaction. */
internal class MediaChangeCoordinator(private val db: MediaIndexDatabase) {
    companion object {
        private val session = UUID.randomUUID().toString() + "/"
        fun currentProcess(change: PendingMediaChange) = change.operationId.startsWith(session)
    }

    private val dao get() = db.mediaChangeDao()
    private val favorites get() = db.favoriteDao()

    internal sealed interface Outcome {
        data object Cancelled : Outcome
        data object Deleted : Outcome
        data class Observed(val identity: FavoriteIdentity, val trashed: Boolean) : Outcome
        // Only a successful local rename with the same open file at the destination can rekey a row.
        data class Renamed(val identity: FavoriteIdentity, val folder: String) : Outcome
    }

    private suspend fun favorite(key: FavoriteIdentity) = favorites.find(
        key.volumeName, key.sourceVersion, key.mediaType, key.mediaStoreId, key.generationAdded
    )

    private fun FavoriteIdentity.trashKey() = "$volumeName/$mediaType/$mediaStoreId/$generationAdded"

    suspend fun prepare(key: FavoriteIdentity, action: MediaChangeAction): PendingMediaChange? {
        val change = PendingMediaChange(session + UUID.randomUUID(), action, System.currentTimeMillis(), source = key)
        var publish: (() -> Unit)? = null
        val marked = db.withTransaction {
            val row = favorite(key) ?: return@withTransaction false
            check(row.identity == key) { "Favorite metadata changed" }
            val inTrash = action == MediaChangeAction.RESTORE || action == MediaChangeAction.PURGE
            // The system can also have trashed an active favorite outside LiteGallery.
            check((row.state == "active" && row.trashKey == null) ||
                (inTrash && row.state == "trash" && row.trashKey == key.trashKey()))
            dao.insert(change)
            check(dao.update(row.copy(state = "pending")) == 1)
            publish = db.favoriteChange(true)
            true
        }
        publish?.invoke()
        return change.takeIf { marked }
    }

    /** Only rows actually handed to this system request can be settled by its result. */
    suspend fun attach(changes: List<PendingMediaChange>): String? {
        if (changes.isEmpty()) return null
        val request = UUID.randomUUID().toString()
        db.withTransaction {
            for (change in changes) check(dao.attach(change.operationId, request) == 1)
        }
        return request
    }

    /** Mark only the matching favorites in a verified system trash request, atomically. */
    suspend fun prepareTrashBatch(request: String, keys: List<FavoriteIdentity>): Boolean {
        require(keys.size in 1..MediaTrashExecutor.LIMIT && request.isNotEmpty())
        val version = keys.first().sourceVersion
        require(keys.all { it.volumeName == "external_primary" && it.sourceVersion == version })
        var publish: (() -> Unit)? = null
        db.withTransaction {
            val now = System.currentTimeMillis()
            for ((type, group) in keys.groupBy { it.mediaType }) {
                val rows = dao.candidates(version, type, group.map { it.mediaStoreId })
                    .associateBy { it.identity.mediaStoreId to it.identity.generationAdded }
                for (key in group) {
                    val row = rows[key.mediaStoreId to key.generationAdded] ?: continue
                    check(row.identity == key && row.state == "active" && row.trashKey == null)
                    dao.insert(PendingMediaChange(session + UUID.randomUUID(), MediaChangeAction.TRASH,
                        now, request, key))
                    check(dao.update(row.copy(state = "pending")) == 1)
                    if (publish == null) publish = db.favoriteChange(true)
                }
            }
        }
        publish?.invoke()
        return publish != null
    }

    /** Missing observations stay pending for recovery. A late result cannot settle a newer request. */
    suspend fun settleTrashBatch(request: String, observed: Map<FavoriteIdentity, Boolean>): Boolean {
        require(observed.size <= MediaTrashExecutor.LIMIT && request.isNotEmpty())
        var publish: (() -> Unit)? = null
        db.withTransaction {
            var after = ""
            while (true) {
                val batch = dao.awaiting(request, after)
                if (batch.isEmpty()) break
                for (change in batch) {
                    check(change.action == MediaChangeAction.TRASH)
                    val key = change.source
                    val trashed = observed[key] ?: continue
                    val row = checkNotNull(favorite(key))
                    check(row.identity == key && row.state == "pending" && row.trashKey == null)
                    val next = if (trashed) row.copy(state = "trash", trashKey = key.trashKey())
                        else row.copy(state = "active")
                    check(dao.update(next) == 1)
                    check(dao.complete(change.operationId) == 1)
                    if (publish == null) publish = db.favoriteChange(true)
                }
                after = batch.last().operationId
            }
        }
        publish?.invoke()
        return publish != null
    }

    suspend fun resolve(change: PendingMediaChange, outcome: Outcome): Boolean {
        val key = change.source
        var publish: (() -> Unit)? = null
        var playbackChanged = false
        val committed = db.withTransaction {
            if (dao.pending(change.operationId) != change) return@withTransaction false
            val row = favorite(key) ?: return@withTransaction false
            if (row.identity != key || row.state != "pending") return@withTransaction false
            val next = when (outcome) {
                Outcome.Cancelled -> row.copy(state = if (row.trashKey == null) "active" else "trash")
                Outcome.Deleted -> {
                    if (change.action != MediaChangeAction.DELETE && change.action != MediaChangeAction.PURGE) {
                        return@withTransaction false
                    }
                    null
                }
                is Outcome.Observed -> {
                    if (outcome.identity != key) return@withTransaction false
                    if (outcome.trashed) row.copy(state = "trash", trashKey = key.trashKey())
                    else row.copy(state = "active", trashKey = null)
                }
                is Outcome.Renamed -> {
                    val destination = outcome.identity
                    if (change.action != MediaChangeAction.RENAME || destination.volumeName != key.volumeName ||
                        destination.sourceVersion != key.sourceVersion || destination.mediaType != key.mediaType ||
                        destination.sizeBytes != key.sizeBytes || destination.dateModifiedMs != key.dateModifiedMs ||
                        destination.mediaStoreId <= 0 || destination.generationAdded <= 0) return@withTransaction false
                    val existing = if (destination == key) null else favorite(destination)
                    if (existing != null && (existing.state != "active" || existing.trashKey != null ||
                            existing.identity != destination)) return@withTransaction false
                    FavoriteEntity(destination, minOf(row.addedAtMs, existing?.addedAtMs ?: Long.MAX_VALUE))
                }
            }
            if (next == null || next.identity != key) {
                check(favorites.delete(row) == 1)
                if (next != null) {
                    if (favorite(next.identity) == null) favorites.insert(next)
                    else check(dao.update(next) == 1)
                }
                playbackChanged = updatePersonalData(key, next?.identity, (outcome as? Outcome.Renamed)?.folder)
            } else {
                check(dao.update(next) == 1)
            }
            check(dao.complete(change.operationId) == 1)
            publish = db.favoriteChange(next != null || favorites.hasEntries())
            true
        }
        if (committed) {
            if (playbackChanged) db.playbackRevision++
            publish?.invoke()
        }
        return committed
    }

    private suspend fun updatePersonalData(old: FavoriteIdentity, next: FavoriteIdentity?, folder: String?): Boolean {
        fun matches(version: String) = version.substringAfter(':') == "${old.volumeName}=${old.sourceVersion}"
        val positions = db.folderPositionDao()
        for (position in dao.positions(old.mediaType, old.mediaStoreId, old.generationAdded)) {
            if (!matches(position.sourceVersion)) continue
            if (next != null && position.folderKey == folder) {
                positions.save(position.copy(mediaStoreId = next.mediaStoreId, generationAdded = next.generationAdded))
            } else positions.clear(position.folderKey)
        }
        if (old.mediaType == MEDIA_INDEX_TYPE_IMAGE) {
            fun FavoriteIdentity.cover() = FolderCoverRef.create(volumeName, mediaStoreId, generationAdded, sourceVersion)?.encode()
            val reference = old.cover() ?: return false
            for (key in dao.covers(reference)) {
                db.folderPreferenceDao().changeCover(key, reference, if (key == folder) next?.cover() else null)
            }
        } else {
            val history = db.playbackHistoryDao()
            val entry = history.entry(old.mediaStoreId) ?: return false
            val video = entry.video
            if (!matches(video.sourceVersion) || video.generationAdded != old.generationAdded ||
                video.sizeBytes != old.sizeBytes || video.dateModifiedMs != old.dateModifiedMs) return false
            history.remove(video.mediaStoreId, video.sourceVersion, video.generationAdded, video.dateModifiedMs, video.sizeBytes)
            if (next != null && history.entry(next.mediaStoreId) == null) {
                history.save(entry.copy(video = video.copy(mediaStoreId = next.mediaStoreId,
                    generationAdded = next.generationAdded)))
            }
            return true
        }
        return false
    }
}
