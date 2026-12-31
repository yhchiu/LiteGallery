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

    private val albums get() = db.albumDao()

    private suspend fun members(key: FavoriteIdentity): List<AlbumMember> {
        if (key.volumeName != "external_primary" || !albums.hasAlbums()) return emptyList()
        return albums.memberships(key.sourceVersion, key.mediaType, listOf(key.mediaStoreId))
            .filter { it.entry.identity.generationAdded == key.generationAdded }
    }

    internal suspend fun tracked(key: FavoriteIdentity): FavoriteEntity? =
        favorite(key) ?: members(key).firstOrNull()?.entry

    // The trash session expects one revision per tracked batch. Never turn on favorite
    // badge reads for a collection which contains only manual album members.
    private suspend fun publication(membersChanged: Boolean): () -> Unit {
        val publish = db.favoriteChange(favorites.hasEntries())
        return {
            if (membersChanged) db.albumRevision.incrementAndGet()
            publish()
        }
    }

    private suspend fun mark(
        change: PendingMediaChange, saved: FavoriteEntity?, rows: List<AlbumMember>
    ): Boolean {
        if (saved == null && rows.isEmpty()) return false
        val key = change.source
        val inTrash = change.action == MediaChangeAction.RESTORE || change.action == MediaChangeAction.PURGE
        fun pending(row: FavoriteEntity): FavoriteEntity {
            check(row.identity == key)
            check((row.state == "active" && row.trashKey == null) ||
                (inTrash && row.state == "trash" && row.trashKey == key.trashKey()))
            return row.copy(state = "pending")
        }
        dao.insert(change)
        if (saved != null) check(dao.update(pending(saved)) == 1)
        if (rows.isNotEmpty()) {
            check(albums.updateMembers(rows.map { it.copy(entry = pending(it.entry)) }) == rows.size)
        }
        return true
    }

    suspend fun prepare(key: FavoriteIdentity, action: MediaChangeAction): PendingMediaChange? {
        val change = PendingMediaChange(session + UUID.randomUUID(), action, System.currentTimeMillis(), source = key)
        val publish = db.withTransaction {
            val rows = members(key)
            if (!mark(change, favorite(key), rows)) return@withTransaction null
            publication(rows.isNotEmpty())
        } ?: return null
        publish()
        return change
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

    /** One journal record per file, regardless of how many collections refer to it. */
    suspend fun prepareTrashBatch(request: String, keys: List<FavoriteIdentity>, fromAlbum: Long? = null): Boolean {
        require(keys.size in 1..MediaTrashExecutor.LIMIT && request.isNotEmpty())
        val version = keys.first().sourceVersion
        require(keys.all { it.volumeName == "external_primary" && it.sourceVersion == version })
        val publish = db.withTransaction {
            val now = System.currentTimeMillis()
            var changed = false
            var membersChanged = false
            val manual = albums.hasAlbums()
            for ((type, group) in keys.groupBy { it.mediaType }) {
                val ids = group.map { it.mediaStoreId }
                val rows = dao.candidates(version, type, ids)
                    .associateBy { it.identity.mediaStoreId to it.identity.generationAdded }
                val groups = if (manual) albums.memberships(version, type, ids)
                    .groupBy { it.entry.identity.mediaStoreId to it.entry.identity.generationAdded } else emptyMap()
                for (key in group) {
                    val id = key.mediaStoreId to key.generationAdded
                    val members = groups[id].orEmpty()
                    if (fromAlbum != null) check(members.any { it.albumId == fromAlbum })
                    if (rows[id] == null && members.isEmpty()) continue
                    val change = PendingMediaChange(session + UUID.randomUUID(), MediaChangeAction.TRASH, now, request, key)
                    check(mark(change, rows[id], members))
                    changed = true
                    if (members.isNotEmpty()) membersChanged = true
                }
            }
            if (changed) publication(membersChanged) else null
        }
        publish?.invoke()
        return publish != null
    }

    /** Missing observations stay pending for recovery. A late result cannot settle a newer request. */
    suspend fun settleTrashBatch(request: String, observed: Map<FavoriteIdentity, Boolean>): Boolean {
        require(observed.size <= MediaTrashExecutor.LIMIT && request.isNotEmpty())
        val publish = db.withTransaction {
            var after = ""
            var changed = false
            var membersChanged = false
            val manual = albums.hasAlbums()
            while (true) {
                val batch = dao.awaiting(request, after)
                if (batch.isEmpty()) break
                // Fetch all links for this bounded journal page in at most one query per type.
                val linked = if (!manual) emptyMap() else batch.map { it.source }
                    .groupBy { it.sourceVersion to it.mediaType }
                    .flatMap { (partition, keys) ->
                        albums.memberships(partition.first, partition.second, keys.map { it.mediaStoreId })
                    }.groupBy { it.entry.identity }
                for (change in batch) {
                    check(change.action == MediaChangeAction.TRASH)
                    val key = change.source
                    val trashed = observed[key] ?: continue
                    val saved = favorite(key)
                    val rows = linked[key].orEmpty()
                    check(saved != null || rows.isNotEmpty())
                    fun settled(row: FavoriteEntity): FavoriteEntity {
                        check(row.identity == key && row.state == "pending" && row.trashKey == null)
                        return if (trashed) row.copy(state = "trash", trashKey = key.trashKey())
                            else row.copy(state = "active")
                    }
                    if (saved != null) check(dao.update(settled(saved)) == 1)
                    if (rows.isNotEmpty()) {
                        check(albums.updateMembers(rows.map { it.copy(entry = settled(it.entry)) }) == rows.size)
                        membersChanged = true
                    }
                    check(dao.complete(change.operationId) == 1)
                    changed = true
                }
                after = batch.last().operationId
            }
            if (changed) publication(membersChanged) else null
        }
        publish?.invoke()
        return publish != null
    }

    suspend fun resolve(change: PendingMediaChange, outcome: Outcome): Boolean {
        val key = change.source
        var playbackChanged = false
        val publish = db.withTransaction {
            if (dao.pending(change.operationId) != change) return@withTransaction null
            val saved = favorite(key)
            val rows = members(key)
            if (saved == null && rows.isEmpty()) return@withTransaction null
            fun valid(row: FavoriteEntity) = row.identity == key && row.state == "pending"
            if (saved != null && !valid(saved) || rows.any { !valid(it.entry) }) return@withTransaction null
            val destination = when (outcome) {
                Outcome.Cancelled -> key
                Outcome.Deleted -> {
                    if (change.action != MediaChangeAction.DELETE && change.action != MediaChangeAction.PURGE)
                        return@withTransaction null
                    null
                }
                is Outcome.Observed -> {
                    if (outcome.identity != key) return@withTransaction null
                    key
                }
                is Outcome.Renamed -> {
                    val target = outcome.identity
                    if (change.action != MediaChangeAction.RENAME || target.volumeName != key.volumeName ||
                        target.sourceVersion != key.sourceVersion || target.mediaType != key.mediaType ||
                        target.sizeBytes != key.sizeBytes || target.dateModifiedMs != key.dateModifiedMs ||
                        target.mediaStoreId <= 0 || target.generationAdded <= 0) return@withTransaction null
                    target
                }
            }
            fun settled(row: FavoriteEntity): FavoriteEntity = when {
                outcome == Outcome.Cancelled -> row.copy(state = if (row.trashKey == null) "active" else "trash")
                outcome is Outcome.Observed && outcome.trashed -> row.copy(state = "trash", trashKey = key.trashKey())
                else -> row.copy(state = "active", trashKey = null)
            }
            if (destination == key) {
                if (saved != null) check(dao.update(settled(saved)) == 1)
                if (rows.isNotEmpty()) {
                    check(albums.updateMembers(rows.map { it.copy(entry = settled(it.entry)) }) == rows.size)
                }
            } else {
                val oldFavorite = if (destination != null && saved != null) favorite(destination) else null
                val existing = if (destination != null && rows.isNotEmpty())
                    members(destination).associateBy { it.albumId } else emptyMap()
                fun conflict(row: FavoriteEntity?) = row != null &&
                    (row.state != "active" || row.trashKey != null || row.identity != destination)
                if (conflict(oldFavorite) || rows.any { conflict(existing[it.albumId]?.entry) }) return@withTransaction null
                if (saved != null) check(favorites.delete(saved) == 1)
                if (rows.isNotEmpty()) check(albums.remove(rows) == rows.size)
                if (destination != null) {
                    fun merged(old: FavoriteEntity, other: FavoriteEntity?) =
                        FavoriteEntity(destination, minOf(old.addedAtMs, other?.addedAtMs ?: Long.MAX_VALUE))
                    if (saved != null) {
                        val next = merged(saved, oldFavorite)
                        if (oldFavorite == null) favorites.insert(next) else check(dao.update(next) == 1)
                    }
                    val targets = rows.map { it.copy(entry = merged(it.entry, existing[it.albumId]?.entry)) }
                    val (replace, add) = targets.partition { it.albumId in existing }
                    if (replace.isNotEmpty()) check(albums.updateMembers(replace) == replace.size)
                    if (add.isNotEmpty()) albums.add(add)
                }
                playbackChanged = updatePersonalData(key, destination, (outcome as? Outcome.Renamed)?.folder)
            }
            check(dao.complete(change.operationId) == 1)
            publication(rows.isNotEmpty())
        } ?: return false
        if (playbackChanged) db.playbackRevision++
        publish()
        return true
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
