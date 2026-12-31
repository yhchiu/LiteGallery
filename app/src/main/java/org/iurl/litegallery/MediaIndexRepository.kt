package org.iurl.litegallery

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.room.withTransaction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class MediaIndexRepository internal constructor(
    context: Context,
    private val database: MediaIndexDatabase
) {

    constructor(context: Context) : this(
        context = context,
        database = MediaIndexDatabase.getInstance(context.applicationContext)
    )

    private val appContext = context.applicationContext
    private val dao = database.mediaIndexDao()
    internal val previews: StateFlow<List<MediaFolder>> get() = database.previews

    internal val publishedRevision: Long get() = database.publishedRevision.get()

    suspend fun synchronizeIndexIfNeeded() {
        withContext(Dispatchers.IO) { synchronizeIfNeeded() }
    }

    suspend fun getFolders(): List<MediaFolder> = withContext(Dispatchers.IO) {
        synchronizeIfNeeded()
        dao.getFolders().map { it.toMediaFolder() }
    }

    suspend fun getCachedFolders(): List<MediaFolder> = withContext(Dispatchers.IO) {
        if (!LocalMediaAccess.scope(appContext).fullLibrary) return@withContext emptyList()
        dao.getFolders().map { it.toMediaFolder() }
    }

    suspend fun getMediaInFolder(folderPath: String): List<MediaItem> = withContext(Dispatchers.IO) {
        synchronizeIfNeeded()
        dao.getMediaInFolder(folderPath).map { it.toMediaItem() }
    }

    suspend fun getCachedMediaByPaths(paths: List<String>): List<MediaItem> = withContext(Dispatchers.IO) {
        if (paths.isEmpty() || !LocalMediaAccess.scope(appContext).fullLibrary) {
            return@withContext emptyList()
        }
        dao.findByPaths(paths).map { it.toMediaItem() }
    }

    suspend fun getCachedMediaInFolder(folderPath: String): List<MediaItem> = withContext(Dispatchers.IO) {
        if (!LocalMediaAccess.scope(appContext).fullLibrary) return@withContext emptyList()
        dao.getMediaInFolder(folderPath).map { it.toMediaItem() }
    }

    private suspend fun verifiedFolder(path: String): MediaSyncStateEntity? {
        if (!path.startsWith("/")) return null
        val checkpoint = readMediaStoreCheckpoint()
        if (!checkpoint.reusable) return null
        val state = dao.getSyncState(checkpoint.volumeName) ?: return null
        return state.takeIf {
            it.version == checkpoint.version && it.generation == checkpoint.generation &&
                dao.getFolder(path) != null
        }
    }

    internal suspend fun canFilterMetadata(path: String) = withContext(Dispatchers.IO) {
        verifiedFolder(path) != null
    }

    internal suspend fun matchingFolderIds(path: String, details: SearchDetails): LongArray? =
        withContext(Dispatchers.IO) {
            val revision = publishedRevision
            val state = verifiedFolder(path) ?: return@withContext null
            val ids = dao.matchingMediaIds(MediaIndexSearchSql.metadataIds(path, details)).toLongArray()
            ids.sort()
            ids.takeIf { state == verifiedFolder(path) && revision == publishedRevision }
        }

    // Never wait on a full sync just to show the first grid. A new FirstScreen from
    // MediaStore replaces any tentative pages if the source changes during paging.
    internal suspend fun streamIndexedFolder(
        path: String,
        cached: FolderMediaRepository.SkeletonSnapshot? = null,
        send: suspend (LoadEvent) -> Unit
    ): Boolean {
        if (Build.VERSION.SDK_INT < 30 || !path.startsWith("/")) return false
        val checkpoint = readMediaStoreCheckpoint()
        if (!checkpoint.reusable) return false
        val state = dao.getSyncState(checkpoint.volumeName) ?: return false
        if (state.version != checkpoint.version || state.generation != checkpoint.generation) return false
        val folder = dao.getFolder(path) ?: return false
        val stamp = FolderIndexStamp(state.version, state.generation, publishedRevision)
        suspend fun stillValid() = checkpoint == readMediaStoreCheckpoint() &&
            state == dao.getSyncState(checkpoint.volumeName) && folder == dao.getFolder(path) &&
            publishedRevision == stamp.revision

        // Reopening the same large folder used to allocate another copy of every path and
        // name. Reuse only the original order, applying the exact same source checks.
        if (cached != null && cached.reusableFor(path, stamp, folder.itemCount)) {
            if (!stillValid()) return false
            val first = minOf(cached.items.size, MediaScanner.FIRST_SCREEN_LIMIT)
            send(LoadEvent.FirstScreen(cached.items.take(first)))
            val rest = cached.items.subList(first, cached.items.size)
            send(LoadEvent.Progress(rest, cached.items.size, isFinal = true, stamp = stamp))
            if (BuildConfig.DEBUG) android.util.Log.i("IndexPerf", "source=snapshot rows=${cached.items.size}")
            return true
        }
        return streamPages(folder, { event ->
            send(if (event is LoadEvent.Progress && event.isFinal) event.copy(stamp = stamp) else event)
        }, ::stillValid)
    }

    internal suspend fun streamPages(
        folder: FolderIndexEntity,
        send: suspend (LoadEvent) -> Unit,
        stillValid: suspend () -> Boolean
    ): Boolean {
        var count = 0
        var date = Long.MAX_VALUE
        var id = 0L
        var queries = 0
        while (count < folder.itemCount) {
            currentCoroutineContext().ensureActive()
            val limit = if (count == 0) MediaScanner.FIRST_SCREEN_LIMIT else MediaScanner.CHUNK_SIZE
            val page = dao.skeletonPage(folder.path, date, id, limit)
            queries++
            if (page.isEmpty() || count + page.size > folder.itemCount) return false
            val first = count == 0
            count += page.size
            date = page.last().dateModified
            id = page.last().id
            if (first) {
                send(LoadEvent.FirstScreen(page))
                if (BuildConfig.DEBUG && count < folder.itemCount) afterFirstFolderPageForTest?.invoke()
            } else {
                send(LoadEvent.Progress(page, count, isFinal = false))
            }
        }
        if (count == 0 || !stillValid()) return false
        if (BuildConfig.DEBUG) android.util.Log.i("IndexPerf", "source=room rows=$count queries=$queries")
        send(LoadEvent.Progress(emptyList(), count, isFinal = true))
        return true
    }

    suspend fun searchMedia(query: MediaSearchQuery, limit: Int): List<MediaItemSkeleton> = withContext(Dispatchers.IO) {
        if (query.isEmpty || limit <= 0) return@withContext emptyList()
        synchronizeIfNeeded()

        dao.searchMediaWindow(MediaIndexSearchSql.buildQuery(query, "date_desc", limit))
            .filter { query.matches(it) }
    }

    fun searchMediaStreamed(query: MediaSearchQuery, sortOrder: String, debugRun: Long = 0L): Flow<LoadEvent> = flow {
        if (query.isEmpty) {
            emit(LoadEvent.FirstScreen(emptyList()))
            emit(LoadEvent.Progress(emptyList(), totalLoaded = 0, isFinal = true))
            return@flow
        }

        val started = SystemClock.elapsedRealtime()
        // A refresh can replace the published index between two pages. Restart once
        // with a new FirstScreen, never publish a mixture as the complete snapshot.
        repeat(2) { attempt ->
            val scope = LocalMediaAccess.scope(appContext)
            // On a full grant we can read a published first page privately, then validate it
            // before emitting anything. For a single page this is also the final check.
            // Unverifiable sources, selected grants and retries always synchronize first.
            val cached = if (attempt == 0 && !scope.mustRefresh &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                dao.getSyncState(externalVolumeName())?.takeIf { it.generation >= 0 && it.version != null }
            } else null
            val before = if (cached == null) synchronizeIfNeeded() else null
            val revision = publishedRevision
            val state = cached ?: dao.getSyncState(checkNotNull(before).volumeName) ?: throw SourceChanged()
            if (before != null && (state.version != before.version ||
                (before.reusable && state.generation != before.generation))) return@repeat
            var verifyFirstPage = cached != null
            var syncMs = SystemClock.elapsedRealtime() - started
            val valid = streamSearchPages(query, sortOrder, { emit(it) }, debugRun) { last ->
                if (scope != LocalMediaAccess.scope(appContext)) throw SecurityException("Access changed")
                if (revision != publishedRevision) return@streamSearchPages false
                if (!verifyFirstPage && !last) return@streamSearchPages true

                val checkStart = SystemClock.elapsedRealtime()
                val current = readMediaStoreCheckpoint()
                if (verifyFirstPage) syncMs += SystemClock.elapsedRealtime() - checkStart
                verifyFirstPage = false
                val sameSource = if (before == null) {
                    current.reusable && state.version == current.version && state.generation == current.generation
                } else {
                    current == before
                }
                sameSource && state == dao.getSyncState(current.volumeName) && revision == publishedRevision
            }
            if (valid) {
                if (BuildConfig.DEBUG) android.util.Log.i("SearchPerf", "syncMs=$syncMs run=$debugRun")
                return@flow
            }
        }
        throw SourceChanged()
    }.flowOn(Dispatchers.IO)

    internal suspend fun streamSearchPages(
        query: MediaSearchQuery,
        sortOrder: String,
        send: suspend (LoadEvent) -> Unit,
        debugRun: Long = 0L,
        stillValid: suspend (last: Boolean) -> Boolean
    ): Boolean {
        val started = SystemClock.elapsedRealtime()
        var after: MediaItemSkeleton? = null
        var scanned = 0
        var loaded = 0
        var pages = 0
        val searchContext = currentCoroutineContext()
        do {
            searchContext.ensureActive()
            val limit = when {
                loaded != 0 -> MediaScanner.CHUNK_SIZE
                BuildConfig.DEBUG && singleRowFirstPageForTest -> 1
                else -> SEARCH_FIRST_PAGE
            }
            val candidates = dao.searchMediaWindow(
                MediaIndexSearchSql.buildQuery(
                    query, sortOrder, limit, offset = if (after == null) scanned else 0, after = after
                )
            )
            pages++
            if (BuildConfig.DEBUG && pages == 1) android.util.Log.i("SearchPerf",
                "firstSqlMs=${SystemClock.elapsedRealtime() - started} run=$debugRun")
            val last = candidates.size < limit
            if (!stillValid(last)) return false
            scanned += candidates.size
            if (sortOrder == "date_desc") after = candidates.lastOrNull()

            // Advance by SQL candidates, even if the final Kotlin matcher drops rows.
            var filtered: ArrayList<MediaItemSkeleton>? = null
            candidates.forEachIndexed { index, item ->
                if (index % 256 == 0) searchContext.ensureActive()
                if (query.matches(item)) {
                    filtered?.add(item)
                } else if (filtered == null) {
                    filtered = ArrayList(candidates.subList(0, index))
                }
            }
            val matches = filtered ?: candidates
            if (loaded == 0 && (matches.isNotEmpty() || last)) {
                send(LoadEvent.FirstScreen(matches))
                if (BuildConfig.DEBUG && !last) afterFirstSearchPageForTest?.invoke()
            } else if (matches.isNotEmpty()) {
                send(LoadEvent.Progress(matches, loaded + matches.size, isFinal = false))
            }
            loaded += matches.size
        } while (!last)
        if (BuildConfig.DEBUG) android.util.Log.i("SearchPerf", "pages=$pages candidates=$scanned hits=$loaded run=$debugRun")
        send(LoadEvent.Progress(emptyList(), loaded, isFinal = true))
        return true
    }

    private suspend fun publishChanges(block: suspend () -> Unit) {
        database.withTransaction { block() }
        database.publishedRevision.incrementAndGet()
    }

    suspend fun removePath(path: String) = withContext(Dispatchers.IO) {
        if (path.isBlank()) return@withContext
        val nowMs = System.currentTimeMillis()
        publishChanges {
            val affectedFolder = dao.getFolderPathByPath(path)
            if (dao.deleteMediaByPath(path) > 0) {
                if (affectedFolder != null) {
                    refreshFoldersLocked(listOf(affectedFolder), nowMs)
                } else {
                    rebuildFolderIndexLocked(nowMs)
                }
            }
        }
    }

    suspend fun updateMediaItem(oldPath: String, item: MediaItem) = withContext(Dispatchers.IO) {
        if (oldPath.isBlank() || item.path.isBlank() || item.isRemote) return@withContext
        val folderPath = folderPathForMediaItem(item) ?: return@withContext
        val nowMs = System.currentTimeMillis()
        publishChanges {
            val previousFolder = dao.getFolderPathByPath(oldPath)
            if (dao.updateMediaByPath(
                    oldPath = oldPath,
                    newPath = item.path,
                    folderPath = folderPath,
                    name = item.name,
                    dateModifiedMs = item.dateModified,
                    sizeBytes = item.size.coerceAtLeast(0L),
                    mimeType = item.mimeType,
                    durationMs = item.duration.coerceAtLeast(0L),
                    width = item.width.coerceAtLeast(0),
                    height = item.height.coerceAtLeast(0),
                    updatedAtMs = nowMs
                ) > 0
            ) {
                refreshFoldersLocked(listOfNotNull(previousFolder, folderPath), nowMs)
            }
        }
    }

    suspend fun updateMetadata(items: List<MediaItem>) = withContext(Dispatchers.IO) {
        val localItems = items.filter { !it.isRemote && it.path.isNotBlank() }
        if (localItems.isEmpty()) return@withContext

        val nowMs = System.currentTimeMillis()
        publishChanges {
            val updatedPaths = ArrayList<String>(localItems.size)
            localItems.forEach { item ->
                if (dao.updateMetadataByPath(
                        path = item.path,
                        sizeBytes = item.size.coerceAtLeast(0L),
                        width = item.width.coerceAtLeast(0),
                        height = item.height.coerceAtLeast(0),
                        durationMs = item.duration.coerceAtLeast(0L),
                        updatedAtMs = nowMs
                    ) > 0
                ) {
                    updatedPaths.add(item.path)
                }
            }
            if (updatedPaths.isNotEmpty()) {
                val affectedFolders = collectFolderPathsForPaths(updatedPaths)
                refreshFoldersLocked(affectedFolders, nowMs)
            }
        }
    }

    private suspend fun synchronizeIfNeeded() = syncMutex.withLock {
        try {
            syncOnce()
        } catch (_: SourceChanged) {
            // Retry once if a file was added/removed during the first build.
            if (BuildConfig.DEBUG) android.util.Log.i("IndexPerf", "syncRetry=sourceChanged")
            database.previews.value = emptyList()
            syncOnce()
        } finally {
            database.previews.value = emptyList()
        }
    }

    private suspend fun syncOnce(): MediaStoreCheckpoint {
        val checkpoint = readMediaStoreCheckpoint()
        val state = dao.getSyncState(checkpoint.volumeName)?.takeIf {
            !checkpoint.limited && it.version == checkpoint.version
        }
        if (state != null) {
            if (checkpoint.reusable && state.generation == checkpoint.generation) return checkpoint
            if (!checkpoint.reusable && checkpoint.version != null) return checkpoint
            if (checkpoint.version == null &&
                System.currentTimeMillis() - state.syncedAtMs < LEGACY_SYNC_THROTTLE_MS) return checkpoint
        }

        return if (checkpoint.reusable && state != null &&
            state.generation in 0L..checkpoint.generation) {
            synchronizeChanges(checkpoint, state.generation)
        } else {
            buildIndex(checkpoint)
        }
    }

    internal data class Changes(
        val images: List<MediaIndexEntity>,
        val videos: List<MediaIndexEntity>,
        val imageIds: List<Long>,
        val videoIds: List<Long>
    )

    private suspend fun changesSince(generation: Long, scanId: Long): Changes? {
        val imageSpec = imageSpec()
        val videoSpec = videoSpec()
        return Changes(
            queryMediaEntities(imageSpec, generation, scanId),
            queryMediaEntities(videoSpec, generation, scanId),
            queryCurrentMediaIds(imageSpec) ?: return null,
            queryCurrentMediaIds(videoSpec) ?: return null
        )
    }

    private suspend fun synchronizeChanges(
        checkpoint: MediaStoreCheckpoint,
        changedSinceGeneration: Long
    ): MediaStoreCheckpoint {
        val scanId = System.currentTimeMillis()
        val changes = changesSince(changedSinceGeneration, scanId) ?: return buildIndex(checkpoint)

        publishChanges {
            applyIncrementalSyncLocked(changes.images, changes.videos, changes.imageIds, changes.videoIds, scanId)
            if (checkpoint != readMediaStoreCheckpoint()) throw SourceChanged()

            dao.upsertSyncState(
                MediaSyncStateEntity(
                    volumeName = checkpoint.volumeName,
                    version = checkpoint.version,
                    generation = checkpoint.generation,
                    syncedAtMs = scanId
                )
            )
        }
        return checkpoint
    }

    private class SourceChanged : Exception()

    internal suspend fun startBuild(version: String, generation: Long, reusable: Boolean): MediaIndexBuild {
        val saved = dao.getBuild()
        if (reusable && saved != null && saved.version == version && saved.generation == generation &&
            dao.pendingCount() == saved.itemCount) {
            return saved
        }
        val build = MediaIndexBuild(version = version, generation = generation, scanId = System.currentTimeMillis())
        database.withTransaction {
            dao.clearPending()
            dao.saveBuild(build)
        }
        return build
    }

    internal suspend fun stageBatch(build: MediaIndexBuild, rows: List<MediaIndexEntity>): MediaIndexBuild {
        val last = rows.last()
        val next = build.copy(
            imageAfter = if (last.mediaType == MEDIA_INDEX_TYPE_IMAGE) last.mediaStoreId else build.imageAfter,
            videoAfter = if (last.mediaType == MEDIA_INDEX_TYPE_VIDEO) last.mediaStoreId else build.videoAfter,
            itemCount = build.itemCount + rows.size
        )
        database.withTransaction {
            dao.stageMedia(rows.map(::PendingMedia))
            dao.saveBuild(next)
        }
        return next
    }

    internal suspend fun publishBuild(
        build: MediaIndexBuild,
        state: MediaSyncStateEntity,
        changes: Changes? = null,
        validate: () -> Boolean
    ) {
        publishChanges {
            check(dao.getBuild() == build)
            dao.clearMedia()
            dao.publishPending()
            if (dao.getMediaCount() != build.itemCount) throw SourceChanged()
            if (changes != null) {
                applyIncrementalSyncLocked(
                    changes.images, changes.videos, changes.imageIds, changes.videoIds, build.scanId
                )
                // A deletion can shift a later CursorWindow past an unchanged row. A
                // generation delta alone cannot restore it. Retry from the new checkpoint.
                if (dao.getMediaCount() != changes.imageIds.size + changes.videoIds.size) throw SourceChanged()
            }
            val aggregateStart = SystemClock.elapsedRealtime()
            rebuildFolderIndexLocked(build.scanId)
            val aggregateMs = SystemClock.elapsedRealtime() - aggregateStart
            if (!validate()) throw SourceChanged()
            dao.upsertSyncState(state)
            dao.clearPending()
            dao.clearBuild()
            if (BuildConfig.DEBUG) android.util.Log.i("IndexPerf",
                "aggregateMs=$aggregateMs")
        }
    }

    private suspend fun buildIndex(checkpoint: MediaStoreCheckpoint): MediaStoreCheckpoint {
        val trace = if (BuildConfig.PERF_TRACE) GalleryTrace.start(GalleryTrace.INDEX) else 0
        val start = SystemClock.elapsedRealtime()
        var build = startBuild(checkpoint.version.orEmpty(), checkpoint.generation, checkpoint.reusable)
        val resumed = build.itemCount
        val preview = if (checkpoint.limited) null else IndexPreview()
        var stageMs = 0L
        fun offer(rows: List<MediaIndexEntity>) {
            preview?.add(rows, SystemClock.elapsedRealtime())?.let { database.previews.value = it }
        }
        if (resumed > 0) offer(dao.pendingPreview().map { it.item })
        for (spec in listOf(imageSpec(), videoSpec())) {
            val after = if (spec.mediaType == MEDIA_INDEX_TYPE_IMAGE) build.imageAfter else build.videoAfter
            queryMediaEntities(spec, null, build.scanId, after) { rows ->
                offer(rows)
                val before = SystemClock.elapsedRealtime()
                build = stageBatch(build, rows)
                stageMs += SystemClock.elapsedRealtime() - before
            }
        }
        // The generation can advance while the user browses the preview. Reconcile
        // inserts, edits and deletions before publication if the source is still the same.
        val readEnd = SystemClock.elapsedRealtime()
        val latest = readMediaStoreCheckpoint()
        val changes = when {
            latest == checkpoint -> null
            latest.reusable && checkpoint.reusable && latest.version == checkpoint.version &&
                latest.generation > checkpoint.generation ->
                changesSince(checkpoint.generation, build.scanId) ?: throw SourceChanged()
            else -> throw SourceChanged()
        }
        val publishStart = SystemClock.elapsedRealtime()
        val state = MediaSyncStateEntity(latest.volumeName, latest.version,
            latest.generation, System.currentTimeMillis())
        publishBuild(build, state, changes) { latest == readMediaStoreCheckpoint() }
        val end = SystemClock.elapsedRealtime()
        if (BuildConfig.PERF_TRACE) GalleryTrace.finish(GalleryTrace.INDEX, trace)
        if (BuildConfig.DEBUG) android.util.Log.i("IndexPerf",
            "source=store queries=${if (changes == null) 2 else 6} rows=${build.itemCount - resumed} " +
                "resumed=$resumed total=${dao.getMediaCount()} reconcileMs=${publishStart - readEnd} " +
                "readAndPreviewMs=${readEnd - start - stageMs} stageMs=$stageMs " +
                "publishMs=${end - publishStart} elapsedMs=${end - start} committedAt=$end")
        return latest
    }

    /**
     * Applies an incremental MediaStore delta by diffing indexed IDs against current IDs in memory
     * rather than rewriting `lastSeenScanId` on every surviving row, and refreshes aggregates only
     * for folders touched by added, updated, moved, or deleted items.
     */
    internal suspend fun applyIncrementalSyncLocked(
        imageEntities: List<MediaIndexEntity>,
        videoEntities: List<MediaIndexEntity>,
        currentImageIds: List<Long>,
        currentVideoIds: List<Long>,
        scanId: Long
    ) {
        val removedImageIds = computeRemovedIds(
            indexedIds = dao.getMediaIdsByType(MEDIA_INDEX_TYPE_IMAGE),
            currentIds = currentImageIds
        )
        val removedVideoIds = computeRemovedIds(
            indexedIds = dao.getMediaIdsByType(MEDIA_INDEX_TYPE_VIDEO),
            currentIds = currentVideoIds
        )

        val affectedFolders = LinkedHashSet<String>()
        if (imageEntities.isNotEmpty()) {
            affectedFolders.addAll(
                collectFolderPathsForIds(MEDIA_INDEX_TYPE_IMAGE, imageEntities.map { it.mediaStoreId })
            )
            imageEntities.forEach { affectedFolders.add(it.folderPath) }
        }
        if (videoEntities.isNotEmpty()) {
            affectedFolders.addAll(
                collectFolderPathsForIds(MEDIA_INDEX_TYPE_VIDEO, videoEntities.map { it.mediaStoreId })
            )
            videoEntities.forEach { affectedFolders.add(it.folderPath) }
        }
        if (removedImageIds.isNotEmpty()) {
            affectedFolders.addAll(collectFolderPathsForIds(MEDIA_INDEX_TYPE_IMAGE, removedImageIds))
        }
        if (removedVideoIds.isNotEmpty()) {
            affectedFolders.addAll(collectFolderPathsForIds(MEDIA_INDEX_TYPE_VIDEO, removedVideoIds))
        }

        if (imageEntities.isNotEmpty()) dao.upsertMedia(imageEntities)
        if (videoEntities.isNotEmpty()) dao.upsertMedia(videoEntities)
        deleteMediaByIdsChunked(MEDIA_INDEX_TYPE_IMAGE, removedImageIds)
        deleteMediaByIdsChunked(MEDIA_INDEX_TYPE_VIDEO, removedVideoIds)
        refreshFoldersLocked(affectedFolders, scanId)
    }

    internal suspend fun refreshFoldersLocked(folderPaths: Collection<String>, nowMs: Long) {
        val distinctPaths = folderPaths.asSequence()
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        if (distinctPaths.isEmpty()) return

        val updatedFolders = ArrayList<FolderIndexEntity>(distinctPaths.size)
        for (folderPath in distinctPaths) {
            val aggregate = dao.getFolderAggregateForFolder(folderPath)
            if (aggregate != null) {
                updatedFolders.add(aggregate.toFolderIndexEntity(nowMs))
            } else {
                dao.deleteFolderIndexByPath(folderPath)
            }
        }
        if (updatedFolders.isNotEmpty()) {
            dao.upsertFolders(updatedFolders)
        }
    }

    private suspend fun collectFolderPathsForIds(mediaType: String, ids: List<Long>): List<String> {
        if (ids.isEmpty()) return emptyList()
        val result = ArrayList<String>()
        ids.chunked(SQLITE_BIND_PARAMETER_LIMIT).forEach { chunk ->
            if (chunk.isNotEmpty()) {
                result.addAll(dao.getFolderPathsByIds(mediaType, chunk))
            }
        }
        return result
    }

    private suspend fun collectFolderPathsForPaths(paths: List<String>): List<String> {
        if (paths.isEmpty()) return emptyList()
        val result = ArrayList<String>()
        paths.chunked(SQLITE_BIND_PARAMETER_LIMIT).forEach { chunk ->
            if (chunk.isNotEmpty()) {
                result.addAll(dao.getFolderPathsByPaths(chunk))
            }
        }
        return result
    }

    private suspend fun deleteMediaByIdsChunked(mediaType: String, ids: List<Long>) {
        if (ids.isEmpty()) return
        ids.chunked(SQLITE_BIND_PARAMETER_LIMIT).forEach { chunk ->
            if (chunk.isNotEmpty()) {
                dao.deleteMediaByIds(mediaType, chunk)
            }
        }
    }

    private suspend fun rebuildFolderIndexLocked(nowMs: Long) {
        val folders = dao.getFolderAggregates().map { it.toFolderIndexEntity(nowMs) }
        dao.clearFolderIndex()
        if (folders.isNotEmpty()) {
            dao.upsertFolders(folders)
        }
    }

    private suspend fun queryMediaEntities(
        spec: MediaQuerySpec,
        changedSinceGeneration: Long?,
        scanId: Long,
        afterId: Long = 0L,
        batch: (suspend (List<MediaIndexEntity>) -> Unit)? = null
    ): List<MediaIndexEntity> {
        val generationSelection = if (
            changedSinceGeneration != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        ) {
            "${MediaStore.MediaColumns.GENERATION_ADDED} > ? OR ${MediaStore.MediaColumns.GENERATION_MODIFIED} > ?"
        } else {
            null
        }
        val selectionArgs = changedSinceGeneration?.let {
            arrayOf(it.toString(), it.toString())
        }

        val cursor = appContext.contentResolver.query(
            spec.collectionUri,
            spec.projection(),
            generationSelection ?: "${spec.idColumn} > ?",
            selectionArgs ?: arrayOf(afterId.toString()),
            if (batch != null) "${spec.idColumn} ASC" else null
        ) ?: error("MediaStore did not return a cursor")

        return cursor.use { readMediaEntities(it, spec, scanId, batch) }
    }

    private suspend fun readMediaEntities(
        cursor: Cursor,
        spec: MediaQuerySpec,
        scanId: Long,
        batch: (suspend (List<MediaIndexEntity>) -> Unit)?
    ): List<MediaIndexEntity> {
        var entities = ArrayList<MediaIndexEntity>()
        var batchSize = PREVIEW_BATCH_SIZE
        val idColumn = cursor.getColumnIndexOrThrow(spec.idColumn)
        val nameColumn = cursor.getColumnIndex(spec.nameColumn)
        val relativePathColumn = cursor.getColumnIndex(spec.relativePathColumn)
        val dataColumn = cursor.getColumnIndex(spec.dataColumn)
        val dateColumn = cursor.getColumnIndex(spec.dateModifiedColumn)
        val mimeColumn = cursor.getColumnIndex(spec.mimeTypeColumn)
        val sizeColumn = cursor.getColumnIndex(spec.sizeColumn)
        val widthColumn = cursor.getColumnIndex(spec.widthColumn)
        val heightColumn = cursor.getColumnIndex(spec.heightColumn)
        val durationColumn = spec.durationColumn?.let { cursor.getColumnIndex(it) } ?: -1
        val generationAddedColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            cursor.getColumnIndex(MediaStore.MediaColumns.GENERATION_ADDED)
        } else {
            -1
        }
        val generationModifiedColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            cursor.getColumnIndex(MediaStore.MediaColumns.GENERATION_MODIFIED)
        } else {
            -1
        }

        while (cursor.moveToNext()) {
            val mediaStoreId = cursor.getLong(idColumn)
            if (mediaStoreId <= 0L) continue

            val fileName = cursor.getStringOrNull(nameColumn)
            if (isTrashedName(fileName)) continue

            val path = MediaRefResolver.pathOrUri(cursor, dataColumn, idColumn,
                spec.mediaType == MEDIA_INDEX_TYPE_VIDEO) ?: continue
            val folderPath = MediaRefResolver.folder(cursor, path, relativePathColumn) ?: continue

            if (!path.startsWith("content://")) {
                val file = File(path)
                if (isTrashedFile(file)) continue
            }

            entities.add(
                MediaIndexEntity(
                    mediaType = spec.mediaType,
                    mediaStoreId = mediaStoreId,
                    path = path,
                    folderPath = folderPath,
                    name = fileName ?: File(path).name,
                    dateModifiedMs = cursor.getLongOrDefault(dateColumn, 0L) * 1000L,
                    sizeBytes = cursor.getLongOrDefault(sizeColumn, 0L).coerceAtLeast(0L),
                    mimeType = cursor.getStringOrNull(mimeColumn) ?: spec.defaultMimeType,
                    durationMs = if (durationColumn >= 0) {
                        cursor.getLong(durationColumn).coerceAtLeast(0L)
                    } else {
                        0L
                    },
                    width = cursor.getIntOrDefault(widthColumn, 0).coerceAtLeast(0),
                    height = cursor.getIntOrDefault(heightColumn, 0).coerceAtLeast(0),
                    generationAdded = cursor.getLongOrDefault(generationAddedColumn, 0L),
                    generationModified = cursor.getLongOrDefault(generationModifiedColumn, 0L),
                    lastSeenScanId = scanId,
                    updatedAtMs = scanId
                )
            )
            if (batch != null && entities.size >= batchSize) {
                currentCoroutineContext().ensureActive()
                batch(entities)
                batchSize = INDEX_BATCH_SIZE
                entities = ArrayList(batchSize)
            }
        }
        if (batch != null && entities.isNotEmpty()) {
            batch(entities)
            return emptyList()
        }
        return entities
    }

    private fun queryCurrentMediaIds(spec: MediaQuerySpec): List<Long>? {
        val cursor = appContext.contentResolver.query(
            spec.collectionUri,
            arrayOf(spec.idColumn, spec.nameColumn),
            null,
            null,
            null
        ) ?: return null

        return cursor.use {
            val ids = ArrayList<Long>()
            val idColumn = it.getColumnIndex(spec.idColumn)
            val nameColumn = it.getColumnIndex(spec.nameColumn)
            while (it.moveToNext()) {
                if (idColumn < 0) continue
                if (isTrashedName(it.getStringOrNull(nameColumn))) continue
                val id = it.getLong(idColumn)
                if (id > 0L) ids.add(id)
            }
            ids
        }
    }

    internal fun readMediaStoreCheckpoint(): MediaStoreCheckpoint {
        val volumeName = externalVolumeName()
        val scope = LocalMediaAccess.scope(appContext)
        val volumes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { MediaStore.getExternalVolumeNames(appContext).sorted() }.getOrNull()
        } else null
        val singlePrimary = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            volumes?.singleOrNull() == MediaStore.VOLUME_EXTERNAL_PRIMARY
        val version = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val queried = volumes?.takeIf { it.isNotEmpty() } ?: listOf(volumeName)
                scope.name + ":" + queried.joinToString { volume ->
                    // Multiple volumes have independent generations. Use them only to detect
                    // an unchanged library, never as a shared incremental watermark.
                    val stamp = if (Build.VERSION.SDK_INT >= 30 && !singlePrimary) {
                        "@" + MediaStore.getGeneration(appContext, volume)
                    } else ""
                    val version = MediaStore.getVersion(appContext, volume)
                    require(!version.isNullOrBlank())
                    "$volume=$version$stamp"
                }
            }.getOrNull()
        } else {
            null
        }
        val limited = scope.mustRefresh
        val generation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && singlePrimary && !limited) {
            runCatching { MediaStore.getGeneration(appContext, MediaStore.VOLUME_EXTERNAL_PRIMARY) }.getOrDefault(-1L)
        } else {
            -1L
        }

        return MediaStoreCheckpoint(
            volumeName = volumeName,
            version = version,
            generation = generation,
            limited = limited || (Build.VERSION.SDK_INT >= 30 &&
                (volumes.isNullOrEmpty() || version == null || (singlePrimary && generation < 0)))
        ).also { database.favoriteSource.value = it.reusable }
    }

    private fun externalVolumeName(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.VOLUME_EXTERNAL
        } else {
            LEGACY_EXTERNAL_VOLUME
        }
    }

    private fun imageSpec(): MediaQuerySpec {
        return MediaQuerySpec(
            mediaType = MEDIA_INDEX_TYPE_IMAGE,
            collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            idColumn = MediaStore.Images.Media._ID,
            nameColumn = MediaStore.Images.Media.DISPLAY_NAME,
            relativePathColumn = MediaStore.Images.Media.RELATIVE_PATH,
            dataColumn = MediaStore.Images.Media.DATA,
            dateModifiedColumn = MediaStore.Images.Media.DATE_MODIFIED,
            mimeTypeColumn = MediaStore.Images.Media.MIME_TYPE,
            sizeColumn = MediaStore.Images.Media.SIZE,
            widthColumn = MediaStore.Images.Media.WIDTH,
            heightColumn = MediaStore.Images.Media.HEIGHT,
            durationColumn = null,
            defaultMimeType = "image/*"
        )
    }

    private fun videoSpec(): MediaQuerySpec {
        return MediaQuerySpec(
            mediaType = MEDIA_INDEX_TYPE_VIDEO,
            collectionUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            idColumn = MediaStore.Video.Media._ID,
            nameColumn = MediaStore.Video.Media.DISPLAY_NAME,
            relativePathColumn = MediaStore.Video.Media.RELATIVE_PATH,
            dataColumn = MediaStore.Video.Media.DATA,
            dateModifiedColumn = MediaStore.Video.Media.DATE_MODIFIED,
            mimeTypeColumn = MediaStore.Video.Media.MIME_TYPE,
            sizeColumn = MediaStore.Video.Media.SIZE,
            widthColumn = MediaStore.Video.Media.WIDTH,
            heightColumn = MediaStore.Video.Media.HEIGHT,
            durationColumn = MediaStore.Video.Media.DURATION,
            defaultMimeType = "video/*"
        )
    }

    private fun folderPathForMediaItem(item: MediaItem): String? {
        if (item.path.startsWith("content://")) return null
        val sep = maxOf(item.path.lastIndexOf('/'), item.path.lastIndexOf(File.separatorChar))
        if (sep > 0) return item.path.substring(0, sep)
        return File(item.path).parent
    }

    private fun isTrashedName(fileName: String?): Boolean {
        return fileName?.startsWith(TrashBinStore.TRASH_FILE_PREFIX) == true
    }

    private fun isTrashedFile(file: File): Boolean {
        return file.name.startsWith(TrashBinStore.TRASH_FILE_PREFIX)
    }

    suspend fun loadWindow(folderPath: String, offset: Int, limit: Int): List<MediaItem> = withContext(Dispatchers.IO) {
        dao.loadWindow(folderPath, offset, limit).map { it.toMediaItem() }
    }

    suspend fun findIndexOfPath(folderPath: String, targetPath: String): Int = withContext(Dispatchers.IO) {
        dao.findIndexOfPath(folderPath, targetPath)
    }

    private fun Cursor.getStringOrNull(column: Int): String? {
        if (column < 0 || isNull(column)) return null
        return getString(column)
    }

    private fun Cursor.getLongOrDefault(column: Int, defaultValue: Long): Long {
        if (column < 0 || isNull(column)) return defaultValue
        return getLong(column)
    }

    private fun Cursor.getIntOrDefault(column: Int, defaultValue: Int): Int {
        if (column < 0 || isNull(column)) return defaultValue
        return getInt(column)
    }

    internal data class MediaStoreCheckpoint(
        val volumeName: String,
        val version: String?,
        val generation: Long,
        val limited: Boolean
    ) {
        val reusable get() = generation >= 0L && !limited && version != null
    }

    private data class MediaQuerySpec(
        val mediaType: String,
        val collectionUri: Uri,
        val idColumn: String,
        val nameColumn: String,
        val relativePathColumn: String,
        val dataColumn: String,
        val dateModifiedColumn: String,
        val mimeTypeColumn: String,
        val sizeColumn: String,
        val widthColumn: String,
        val heightColumn: String,
        val durationColumn: String?,
        val defaultMimeType: String
    ) {
        fun projection(): Array<String> {
            val columns = mutableListOf(
                idColumn,
                nameColumn,
                relativePathColumn,
                dataColumn,
                dateModifiedColumn,
                mimeTypeColumn,
                sizeColumn,
                widthColumn,
                heightColumn
            )
            durationColumn?.let(columns::add)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                columns.add(MediaStore.MediaColumns.GENERATION_ADDED)
                columns.add(MediaStore.MediaColumns.GENERATION_MODIFIED)
            }
            return columns.distinct().toTypedArray().withMediaVolume()
        }
    }

    companion object {
        private const val LEGACY_EXTERNAL_VOLUME = "external"
        private const val LEGACY_SYNC_THROTTLE_MS = 60_000L
        private const val PREVIEW_BATCH_SIZE = 128
        private const val INDEX_BATCH_SIZE = 5_000
        private const val SQLITE_BIND_PARAMETER_LIMIT = 900
        internal const val SEARCH_FIRST_PAGE = 128

        @Volatile
        @androidx.annotation.VisibleForTesting
        internal var afterFirstSearchPageForTest: (suspend () -> Unit)? = null

        @Volatile
        @androidx.annotation.VisibleForTesting
        internal var afterFirstFolderPageForTest: (suspend () -> Unit)? = null

        // Exercise the production paging/cancellation path with two user-selected files.
        @Volatile
        @androidx.annotation.VisibleForTesting
        internal var singleRowFirstPageForTest = false

        private val syncMutex = Mutex()

        internal fun computeRemovedIds(indexedIds: List<Long>, currentIds: List<Long>): List<Long> {
            if (indexedIds.isEmpty()) return emptyList()
            if (currentIds.isEmpty()) return indexedIds
            val currentSet = HashSet<Long>((currentIds.size * 4) / 3 + 1)
            currentSet.addAll(currentIds)
            return indexedIds.filter { it !in currentSet }
        }
    }
}
