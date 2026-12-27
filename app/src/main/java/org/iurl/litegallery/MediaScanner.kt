package org.iurl.litegallery

import android.content.Context
import android.content.ContentUris
import android.database.Cursor
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File

class MediaScanner(private val context: Context) {

    companion object {
        internal const val FIRST_SCREEN_LIMIT = 500
        internal const val CHUNK_SIZE = 5_000

        internal fun buildImageFolderProjection(includeDeferredMetadata: Boolean): Array<String> {
            // SIZE is always included — it is a cheap MediaStore column and the
            // Folder View hero card needs it to display total bytes regardless
            // of view mode. WIDTH/HEIGHT remain deferred since they may require
            // file reads to populate accurately.
            val projection = mutableListOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.DATA,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.SIZE
            )
            if (includeDeferredMetadata) {
                projection.add(MediaStore.Images.Media.WIDTH)
                projection.add(MediaStore.Images.Media.HEIGHT)
            }
            return projection.toTypedArray()
        }

        internal fun buildVideoFolderProjection(
            includeDeferredMetadata: Boolean,
            includeVideoDuration: Boolean
        ): Array<String> {
            val projection = mutableListOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.RELATIVE_PATH,
                MediaStore.Video.Media.DATA,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.MIME_TYPE,
                MediaStore.Video.Media.SIZE
            )
            if (includeVideoDuration) {
                projection.add(MediaStore.Video.Media.DURATION)
            }
            if (includeDeferredMetadata) {
                projection.add(MediaStore.Video.Media.WIDTH)
                projection.add(MediaStore.Video.Media.HEIGHT)
            }
            return projection.toTypedArray()
        }

        internal fun streamSkeletonLoadEvents(
            cursor: Cursor,
            exactFolderPath: String? = null
        ): Flow<LoadEvent> = flow {
            cursor.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val dataCol = c.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                val nameCol = c.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val relativePathCol = c.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val mediaTypeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)

                val firstScreen = ArrayList<MediaItemSkeleton>(FIRST_SCREEN_LIMIT)
                val pendingDelta = ArrayList<MediaItemSkeleton>(CHUNK_SIZE)
                var firstScreenSent = false
                var totalLoaded = 0

                while (c.moveToNext()) {
                    val mediaType = c.getInt(mediaTypeCol)
                    val name = if (nameCol >= 0) c.getString(nameCol) else null
                    if (isTrashedMediaName(name)) continue

                    val path = resolveSkeletonPath(c, dataCol, relativePathCol, name) ?: continue
                    if (!isPathInExactFolder(path, exactFolderPath)) continue
                    if (isTrashedMediaPath(path)) continue

                    val skeleton = MediaItemSkeleton(
                        id = c.getLong(idCol),
                        path = path,
                        name = name ?: File(path).name,
                        dateModified = c.getLong(dateCol) * 1000L,
                        size = c.getLong(sizeCol).coerceAtLeast(0L),
                        isVideo = mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    )

                    totalLoaded++
                    if (!firstScreenSent) {
                        firstScreen.add(skeleton)
                        if (firstScreen.size >= FIRST_SCREEN_LIMIT) {
                            emit(LoadEvent.FirstScreen(firstScreen.toList()))
                            firstScreenSent = true
                        }
                    } else {
                        pendingDelta.add(skeleton)
                        if (pendingDelta.size >= CHUNK_SIZE) {
                            emit(LoadEvent.Progress(pendingDelta.toList(), totalLoaded, isFinal = false))
                            pendingDelta.clear()
                        }
                    }
                }

                if (!firstScreenSent) {
                    emit(LoadEvent.FirstScreen(firstScreen.toList()))
                }
                if (pendingDelta.isNotEmpty()) {
                    emit(LoadEvent.Progress(pendingDelta.toList(), totalLoaded, isFinal = false))
                }
                emit(LoadEvent.Progress(emptyList(), totalLoaded, isFinal = true))
            }
        }

        internal fun streamFilesCursorOrFallback(
            cursor: Cursor?,
            exactFolderPath: String?,
            fallbackSkeletons: suspend () -> List<MediaItemSkeleton>
        ): Flow<LoadEvent> = flow {
            if (cursor == null) {
                streamSkeletonListLoadEvents(fallbackSkeletons()).collect { emit(it) }
                return@flow
            }

            var emittedAnySkeleton = false
            streamSkeletonLoadEvents(cursor, exactFolderPath).collect { event ->
                if (emittedAnySkeleton) {
                    emit(event)
                    return@collect
                }

                if (event.hasSkeletons()) {
                    emittedAnySkeleton = true
                    emit(event)
                }
            }

            if (!emittedAnySkeleton) {
                streamSkeletonListLoadEvents(fallbackSkeletons()).collect { emit(it) }
            }
        }

        internal fun streamSkeletonListLoadEvents(skeletons: List<MediaItemSkeleton>): Flow<LoadEvent> = flow {
            val firstScreenCount = FIRST_SCREEN_LIMIT.coerceAtMost(skeletons.size)
            emit(LoadEvent.FirstScreen(skeletons.take(firstScreenCount)))

            var nextIndex = firstScreenCount
            while (nextIndex < skeletons.size) {
                val endIndex = (nextIndex + CHUNK_SIZE).coerceAtMost(skeletons.size)
                emit(LoadEvent.Progress(skeletons.subList(nextIndex, endIndex).toList(), endIndex, isFinal = false))
                nextIndex = endIndex
            }
            emit(LoadEvent.Progress(emptyList(), skeletons.size, isFinal = true))
        }

        internal fun isPathInExactFolder(path: String, exactFolderPath: String?): Boolean {
            if (exactFolderPath.isNullOrBlank()) return true
            if (path.startsWith("content://")) return true

            if ('\\' !in path && '\\' !in exactFolderPath) {
                val folder = exactFolderPath.trimEnd('/')
                val lastSlash = path.lastIndexOf('/')
                if (lastSlash < 0) return folder.isEmpty()
                if (lastSlash == folder.length) return path.startsWith(folder)
            }
            val normalizedFolder = exactFolderPath.replace('\\', '/').trimEnd('/')
            val parent = path.replace('\\', '/')
                .substringBeforeLast('/', missingDelimiterValue = "")
                .trimEnd('/')
            return parent == normalizedFolder
        }

        private fun LoadEvent.hasSkeletons(): Boolean {
            return when (this) {
                is LoadEvent.FirstScreen -> items.isNotEmpty()
                is LoadEvent.Progress -> totalLoaded > 0 || deltaItems.isNotEmpty()
                is LoadEvent.Failed -> false
            }
        }

        private fun resolveSkeletonPath(
            cursor: Cursor,
            dataColumn: Int,
            relativePathColumn: Int,
            displayName: String?
        ): String? {
            if (dataColumn >= 0) {
                cursor.getString(dataColumn)?.takeIf { it.isNotBlank() }?.let { return it }
            }
            if (relativePathColumn < 0) return null
            val relativePath = cursor.getString(relativePathColumn)
            if (relativePath.isNullOrBlank() || displayName.isNullOrBlank()) return null
            val root = Environment.getExternalStorageDirectory()?.absolutePath ?: return null
            return File(File(root, relativePath), displayName).absolutePath
        }

        private fun isTrashedMediaName(fileName: String?): Boolean {
            return fileName?.startsWith(TrashBinStore.TRASH_FILE_PREFIX) == true
        }

        private fun isTrashedMediaPath(path: String): Boolean {
            if (path.startsWith("content://")) return false
            val nameStart = path.trimEnd('/').lastIndexOf('/') + 1
            return path.startsWith(TrashBinStore.TRASH_FILE_PREFIX, nameStart)
        }
    }
    
    private val fileSystemScanner = FileSystemScanner(context)
    private val mediaIndexRepository = MediaIndexRepository(context.applicationContext)
    internal val folderPreviews get() = mediaIndexRepository.previews
    private val primaryExternalRootPath: String? =
        Environment.getExternalStorageDirectory()?.absolutePath

    suspend fun synchronizeMediaIndexIfNeeded() {
        mediaIndexRepository.synchronizeIndexIfNeeded()
    }

    private data class FolderAggregate(
        var imageCount: Int = 0,
        var videoCount: Int = 0,
        var totalSizeBytes: Long = 0L,
        var thumbnailPath: String? = null,
        var latestDateModifiedMs: Long = Long.MIN_VALUE
    ) {
        val itemCount: Int get() = imageCount + videoCount
    }

    private data class FolderQuery(
        val selection: String,
        val selectionArgs: Array<String>
    )
    
    suspend fun scanMediaFolders(
        allowDeepFileSystemFallback: Boolean = false
    ): List<MediaFolder> = withContext(Dispatchers.IO) {
        val indexedFolders = try {
            mediaIndexRepository.getFolders()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("MediaScanner", "Using live folder scan after index failure", e)
            null
        }
        if (indexedFolders != null) {
            if (indexedFolders.isNotEmpty()) return@withContext indexedFolders
            if (!allowDeepFileSystemFallback) return@withContext emptyList()
        }

        val folders = mutableMapOf<String, FolderAggregate>()
        
        // Lightweight scan for folder list: only count items and keep a representative thumbnail path.
        scanImagesForFolderList(folders)
        
        scanVideosForFolderList(folders)

        if (folders.isNotEmpty()) {
            return@withContext folders.map { (path, aggregate) ->
                val folderFile = File(path)
                MediaFolder(
                    name = folderFile.name,
                    path = path,
                    itemCount = aggregate.itemCount,
                    thumbnail = aggregate.thumbnailPath,
                    imageCount = aggregate.imageCount,
                    videoCount = aggregate.videoCount,
                    totalSizeBytes = aggregate.totalSizeBytes,
                    latestDateModifiedMs = aggregate.latestDateModifiedMs.coerceAtLeast(0L)
                )
            }.sortedBy { it.name }
        }

        // Deep file-system fallback is disabled by default and allowed only in advanced mode.
        if (allowDeepFileSystemFallback && canUseDeepFileSystemFallback()) {
            return@withContext fileSystemScanner.scanAllFoldersForMedia(ignoreNomedia = false)
        }
        emptyList()
    }

    suspend fun getCachedMediaFolders(): List<MediaFolder> {
        return mediaIndexRepository.getCachedFolders()
    }

    suspend fun searchIndexedMedia(query: MediaSearchQuery, limit: Int): List<MediaItemSkeleton> {
        return mediaIndexRepository.searchMedia(query, limit)
    }

    fun searchIndexedMediaStreamed(query: MediaSearchQuery, sortOrder: String): Flow<LoadEvent> {
        return mediaIndexRepository.searchMediaStreamed(query, sortOrder)
    }

    private fun isTrashedFile(file: File): Boolean {
        return file.name.startsWith(TrashBinStore.TRASH_FILE_PREFIX)
    }
    
    suspend fun scanMediaInFolder(
        folderPath: String,
        includeDeferredMetadata: Boolean = false,
        includeVideoDuration: Boolean = true,
        mergeFileSystemFallback: Boolean = true
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<MediaItem>()
        val indexedItems = runCatching { mediaIndexRepository.getMediaInFolder(folderPath) }.getOrNull()

        if (indexedItems != null) {
            items.addAll(indexedItems)
        } else {
            // Scan images in folder
            scanImagesInFolder(folderPath, items, includeDeferredMetadata)

            // Scan videos in folder
            scanVideosInFolder(folderPath, items, includeDeferredMetadata, includeVideoDuration)
        }
        
        if (mergeFileSystemFallback && canUseDeepFileSystemFallback()) {
            // If MediaStore didn't find anything, try file system scan (for non-media folders)
            if (items.isEmpty()) {
                val fileSystemItems = fileSystemScanner.scanFolderForMedia(folderPath, ignoreNomedia = true)
                items.addAll(fileSystemItems)
            } else {
                // Merge with file system results to get files not in MediaStore
                val fileSystemItems = fileSystemScanner.scanFolderForMedia(folderPath, ignoreNomedia = true)
                val existingPaths = items.map { it.path }.toSet()
                fileSystemItems.forEach { item ->
                    if (!existingPaths.contains(item.path)) {
                        items.add(item)
                    }
                }
            }
        }
        
        val sortedItems = items.sortedByDescending { it.dateModified }
        if (includeDeferredMetadata) {
            if (sortedItems.any(::needsDeferredMetadata)) {
                enrichItemsWithSizeAndDimensions(sortedItems)
            } else {
                sortedItems
            }
        } else {
            sortedItems
        }
    }

    suspend fun scanSkeletonsInFolder(folderPath: String): List<MediaItemSkeleton> = withContext(Dispatchers.IO) {
        val fullItems = scanMediaInFolder(
            folderPath = folderPath,
            includeDeferredMetadata = false,
            includeVideoDuration = false,
            mergeFileSystemFallback = true
        )
        fullItems.map { item ->
            MediaItemSkeleton(
                id = item.id,
                path = item.path,
                name = item.name,
                dateModified = item.dateModified,
                size = item.size,
                isVideo = item.isVideo
            )
        }
    }

    fun scanMediaInFolderStreamed(folderPath: String, useIndex: Boolean = true): Flow<LoadEvent> = flow {
        if (useIndex) {
            val complete = try {
                mediaIndexRepository.streamIndexedFolder(folderPath) { emit(it) }
            } catch (e: android.database.sqlite.SQLiteException) {
                android.util.Log.w("MediaScanner", "Index unavailable, using MediaStore", e)
                false
            }
            if (complete) return@flow
        }
        val externalUri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.MEDIA_TYPE
        )

        val folderQuery = buildFolderQuery(
            folderPath = folderPath,
            dataColumn = MediaStore.Files.FileColumns.DATA,
            relativePathColumn = MediaStore.Files.FileColumns.RELATIVE_PATH
        )

        val selection = "${folderQuery.selection} AND (${MediaStore.Files.FileColumns.MEDIA_TYPE} = ? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE} = ?)"
        val selectionArgs = folderQuery.selectionArgs + arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        )

        val cursor = context.contentResolver.query(
            externalUri,
            projection,
            selection,
            selectionArgs,
            "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC, ${MediaStore.Files.FileColumns._ID} ASC"
        )

        streamFilesCursorOrFallback(
            cursor = cursor,
            exactFolderPath = folderPath,
            fallbackSkeletons = { scanSkeletonsInFolder(folderPath) }
        ).collect { event ->
            if (BuildConfig.DEBUG && event is LoadEvent.Progress && event.isFinal) {
                android.util.Log.i("IndexPerf", "source=folderStore rows=${event.totalLoaded}")
            }
            emit(event)
        }
    }

    suspend fun getCachedMediaInFolder(folderPath: String): List<MediaItem> {
        return mediaIndexRepository.getCachedMediaInFolder(folderPath)
    }

    suspend fun getCachedMediaByIds(ids: List<Long>): List<MediaItem> {
        return mediaIndexRepository.getCachedMediaByIds(ids)
    }

    suspend fun removeIndexedMediaPath(path: String) {
        mediaIndexRepository.removePath(path)
    }

    suspend fun updateIndexedMediaItem(oldPath: String, item: MediaItem) {
        mediaIndexRepository.updateMediaItem(oldPath, item)
    }

    suspend fun enrichItemsWithSizeAndDimensions(items: List<MediaItem>): List<MediaItem> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext items

        val mutableItems = items.toMutableList()
        val indexByPath = mutableItems.mapIndexed { index, item -> item.path to index }.toMap()
        var changed = false

        // Query MediaStore in batches by folder only when metadata is missing.
        val foldersToQuery = mutableItems.asSequence()
            .filter { needsDeferredMetadata(it) && !it.path.startsWith("content://") }
            .mapNotNull { File(it.path).parent }
            .toSet()

        foldersToQuery.forEach { folderPath ->
            if (enrichImageMetadataInFolder(folderPath, indexByPath, mutableItems)) {
                changed = true
            }
            if (enrichVideoMetadataInFolder(folderPath, indexByPath, mutableItems)) {
                changed = true
            }
        }

        for (index in mutableItems.indices) {
            val current = mutableItems[index]
            if (!needsDeferredMetadata(current)) continue
            val enriched = fillMissingMetadataFromSource(current)
            if (enriched != current) {
                mutableItems[index] = enriched
                changed = true
            }
        }

        if (changed) {
            val changedItems = mutableItems.filterIndexed { index, item -> item != items[index] }
            mediaIndexRepository.updateMetadata(changedItems)
            mutableItems
        } else {
            items
        }
    }

    suspend fun enrichItemWithSizeAndDimensions(item: MediaItem): MediaItem = withContext(Dispatchers.IO) {
        if (!needsDeferredMetadata(item)) return@withContext item

        var enrichedItem = enrichItemFromMediaStore(item)
        if (needsDeferredMetadata(enrichedItem)) {
            enrichedItem = fillMissingMetadataFromSource(enrichedItem)
        }
        if (enrichedItem != item) {
            mediaIndexRepository.updateMetadata(listOf(enrichedItem))
        }
        enrichedItem
    }
    
    private fun scanImagesForFolderList(folders: MutableMap<String, FolderAggregate>) {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DATA,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.SIZE
        )

        val cursor: Cursor? = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            null
        )

        cursor?.use {
            val idColumn = it.getColumnIndex(MediaStore.Images.Media._ID)
            val nameColumn = it.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            val relativePathColumn = it.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            val dataColumn = it.getColumnIndex(MediaStore.Images.Media.DATA)
            val dateColumn = it.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
            val sizeColumn = it.getColumnIndex(MediaStore.Images.Media.SIZE)

            while (it.moveToNext()) {
                val fileName = if (nameColumn >= 0) it.getString(nameColumn) else null
                if (isTrashedName(fileName)) continue

                val path = resolveCursorMediaPath(
                    cursor = it,
                    dataColumn = dataColumn,
                    relativePathColumn = relativePathColumn,
                    nameColumn = nameColumn,
                    idColumn = idColumn,
                    fallbackContentUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                ) ?: continue
                val folderPath = deriveFolderPathFromCursor(it, path, relativePathColumn) ?: continue

                val dateModifiedMs = if (dateColumn >= 0) it.getLong(dateColumn) * 1000 else 0L
                val sizeBytes = if (sizeColumn >= 0) it.getLong(sizeColumn).coerceAtLeast(0L) else 0L
                updateFolderAggregate(folders, folderPath, path, dateModifiedMs, sizeBytes, isVideo = false)
            }
        }
    }
    
    private fun scanVideosForFolderList(folders: MutableMap<String, FolderAggregate>) {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.SIZE
        )

        val cursor: Cursor? = context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            null
        )

        cursor?.use {
            val idColumn = it.getColumnIndex(MediaStore.Video.Media._ID)
            val nameColumn = it.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
            val relativePathColumn = it.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            val dataColumn = it.getColumnIndex(MediaStore.Video.Media.DATA)
            val dateColumn = it.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
            val sizeColumn = it.getColumnIndex(MediaStore.Video.Media.SIZE)

            while (it.moveToNext()) {
                val fileName = if (nameColumn >= 0) it.getString(nameColumn) else null
                if (isTrashedName(fileName)) continue

                val path = resolveCursorMediaPath(
                    cursor = it,
                    dataColumn = dataColumn,
                    relativePathColumn = relativePathColumn,
                    nameColumn = nameColumn,
                    idColumn = idColumn,
                    fallbackContentUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                ) ?: continue
                val folderPath = deriveFolderPathFromCursor(it, path, relativePathColumn) ?: continue

                val dateModifiedMs = if (dateColumn >= 0) it.getLong(dateColumn) * 1000 else 0L
                val sizeBytes = if (sizeColumn >= 0) it.getLong(sizeColumn).coerceAtLeast(0L) else 0L
                updateFolderAggregate(folders, folderPath, path, dateModifiedMs, sizeBytes, isVideo = true)
            }
        }
    }

    private fun updateFolderAggregate(
        folders: MutableMap<String, FolderAggregate>,
        folderPath: String,
        mediaPath: String,
        dateModifiedMs: Long,
        sizeBytes: Long,
        isVideo: Boolean
    ) {
        val aggregate = folders.getOrPut(folderPath) { FolderAggregate() }
        if (isVideo) aggregate.videoCount += 1 else aggregate.imageCount += 1
        aggregate.totalSizeBytes += sizeBytes
        if (aggregate.thumbnailPath == null || dateModifiedMs > aggregate.latestDateModifiedMs) {
            aggregate.thumbnailPath = mediaPath
            aggregate.latestDateModifiedMs = dateModifiedMs
        }
    }

    private fun buildFolderQuery(
        folderPath: String,
        dataColumn: String,
        relativePathColumn: String
    ): FolderQuery {
        val relativePath = resolveRelativePathFromFolder(folderPath)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !relativePath.isNullOrBlank()) {
            FolderQuery(
                selection = "$relativePathColumn = ?",
                selectionArgs = arrayOf(relativePath)
            )
        } else {
            FolderQuery(
                selection = "$dataColumn LIKE ?",
                selectionArgs = arrayOf("$folderPath%")
            )
        }
    }

    private fun resolveRelativePathFromFolder(folderPath: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val root = primaryExternalRootPath ?: return null

        val normalizedRoot = root.trimEnd(File.separatorChar) + File.separator
        val normalizedFolder = folderPath.trimEnd(File.separatorChar) + File.separator
        if (!normalizedFolder.startsWith(normalizedRoot)) return null

        val relative = normalizedFolder.removePrefix(normalizedRoot)
        return relative.ifBlank { null }
    }

    private fun canUseDeepFileSystemFallback(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        return Environment.isExternalStorageManager()
    }

    private fun resolveAbsolutePathFromRelative(relativePath: String?, displayName: String?): String? {
        if (relativePath.isNullOrBlank() || displayName.isNullOrBlank()) return null
        val root = primaryExternalRootPath ?: return null
        return File(File(root, relativePath), displayName).absolutePath
    }

    private fun resolveCursorMediaPath(
        cursor: Cursor,
        dataColumn: Int,
        relativePathColumn: Int,
        nameColumn: Int,
        idColumn: Int,
        fallbackContentUri: Uri
    ): String? {
        if (dataColumn >= 0) {
            val dataPath = cursor.getString(dataColumn)
            if (!dataPath.isNullOrBlank()) return dataPath
        }

        val relativePath = if (relativePathColumn >= 0) cursor.getString(relativePathColumn) else null
        val displayName = if (nameColumn >= 0) cursor.getString(nameColumn) else null
        resolveAbsolutePathFromRelative(relativePath, displayName)?.let { return it }

        if (idColumn >= 0) {
            val id = cursor.getLong(idColumn)
            if (id > 0L) {
                return ContentUris.withAppendedId(fallbackContentUri, id).toString()
            }
        }

        return null
    }

    private fun deriveFolderPathFromCursor(
        cursor: Cursor,
        mediaPath: String,
        relativePathColumn: Int
    ): String? {
        if (!mediaPath.startsWith("content://")) {
            return File(mediaPath).parent
        }

        if (relativePathColumn < 0) return null
        val relativePath = cursor.getString(relativePathColumn) ?: return null
        val root = primaryExternalRootPath ?: return null
        return File(root, relativePath).absolutePath.trimEnd(File.separatorChar)
    }

    private fun isTrashedName(fileName: String?): Boolean {
        return fileName?.startsWith(TrashBinStore.TRASH_FILE_PREFIX) == true
    }
    
    private fun scanImagesInFolder(
        folderPath: String,
        items: MutableList<MediaItem>,
        includeDeferredMetadata: Boolean
    ) {
        val projection = buildImageFolderProjection(includeDeferredMetadata)

        val folderQuery = buildFolderQuery(
            folderPath = folderPath,
            dataColumn = MediaStore.Images.Media.DATA,
            relativePathColumn = MediaStore.Images.Media.RELATIVE_PATH
        )
        
        val cursor: Cursor? = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            folderQuery.selection,
            folderQuery.selectionArgs,
            MediaStore.Images.Media.DATE_MODIFIED + " DESC"
        )
        
        cursor?.use {
            val idColumn = it.getColumnIndex(MediaStore.Images.Media._ID)
            val nameColumn = it.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            val relativePathColumn = it.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            val dataColumn = it.getColumnIndex(MediaStore.Images.Media.DATA)
            val dateColumn = it.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
            val mimeColumn = it.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
            val sizeColumn = it.getColumnIndex(MediaStore.Images.Media.SIZE)
            val widthColumn = if (includeDeferredMetadata) {
                it.getColumnIndex(MediaStore.Images.Media.WIDTH)
            } else {
                -1
            }
            val heightColumn = if (includeDeferredMetadata) {
                it.getColumnIndex(MediaStore.Images.Media.HEIGHT)
            } else {
                -1
            }

            while (it.moveToNext()) {
                val fileName = if (nameColumn >= 0) it.getString(nameColumn) else null
                if (isTrashedName(fileName)) continue

                val path = resolveCursorMediaPath(
                    cursor = it,
                    dataColumn = dataColumn,
                    relativePathColumn = relativePathColumn,
                    nameColumn = nameColumn,
                    idColumn = idColumn,
                    fallbackContentUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                ) ?: continue

                if (!path.startsWith("content://")) {
                    val file = File(path)
                    if (file.parent != folderPath || isTrashedFile(file)) continue
                }

                val mediaItem = MediaItem(
                    id = if (idColumn >= 0) it.getLong(idColumn) else MediaItem.NO_MEDIASTORE_ID,
                    name = fileName ?: File(path).name,
                    path = path,
                    dateModified = if (dateColumn >= 0) it.getLong(dateColumn) * 1000 else 0L,
                    size = if (sizeColumn >= 0) it.getLong(sizeColumn).coerceAtLeast(0L) else 0L,
                    mimeType = if (mimeColumn >= 0) it.getString(mimeColumn) ?: "image/*" else "image/*",
                    width = if (includeDeferredMetadata && widthColumn >= 0) it.getInt(widthColumn).coerceAtLeast(0) else 0,
                    height = if (includeDeferredMetadata && heightColumn >= 0) it.getInt(heightColumn).coerceAtLeast(0) else 0
                )

                items.add(mediaItem)
            }
        }
    }

    private fun scanVideosInFolder(
        folderPath: String,
        items: MutableList<MediaItem>,
        includeDeferredMetadata: Boolean,
        includeVideoDuration: Boolean
    ) {
        val projection = buildVideoFolderProjection(
            includeDeferredMetadata = includeDeferredMetadata,
            includeVideoDuration = includeVideoDuration
        )
        
        val folderQuery = buildFolderQuery(
            folderPath = folderPath,
            dataColumn = MediaStore.Video.Media.DATA,
            relativePathColumn = MediaStore.Video.Media.RELATIVE_PATH
        )
        
        val cursor: Cursor? = context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            folderQuery.selection,
            folderQuery.selectionArgs,
            MediaStore.Video.Media.DATE_MODIFIED + " DESC"
        )
        
        cursor?.use {
            val idColumn = it.getColumnIndex(MediaStore.Video.Media._ID)
            val nameColumn = it.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
            val relativePathColumn = it.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            val dataColumn = it.getColumnIndex(MediaStore.Video.Media.DATA)
            val dateColumn = it.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
            val mimeColumn = it.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
            val durationColumn = if (includeVideoDuration) {
                it.getColumnIndex(MediaStore.Video.Media.DURATION)
            } else {
                -1
            }
            val sizeColumn = it.getColumnIndex(MediaStore.Video.Media.SIZE)
            val widthColumn = if (includeDeferredMetadata) {
                it.getColumnIndex(MediaStore.Video.Media.WIDTH)
            } else {
                -1
            }
            val heightColumn = if (includeDeferredMetadata) {
                it.getColumnIndex(MediaStore.Video.Media.HEIGHT)
            } else {
                -1
            }

            while (it.moveToNext()) {
                val fileName = if (nameColumn >= 0) it.getString(nameColumn) else null
                if (isTrashedName(fileName)) continue

                val path = resolveCursorMediaPath(
                    cursor = it,
                    dataColumn = dataColumn,
                    relativePathColumn = relativePathColumn,
                    nameColumn = nameColumn,
                    idColumn = idColumn,
                    fallbackContentUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                ) ?: continue

                if (!path.startsWith("content://")) {
                    val file = File(path)
                    if (file.parent != folderPath || isTrashedFile(file)) continue
                }

                val mediaItem = MediaItem(
                    id = if (idColumn >= 0) it.getLong(idColumn) else MediaItem.NO_MEDIASTORE_ID,
                    name = fileName ?: File(path).name,
                    path = path,
                    dateModified = if (dateColumn >= 0) it.getLong(dateColumn) * 1000 else 0L,
                    size = if (sizeColumn >= 0) it.getLong(sizeColumn).coerceAtLeast(0L) else 0L,
                    mimeType = if (mimeColumn >= 0) it.getString(mimeColumn) ?: "video/*" else "video/*",
                    duration = if (includeVideoDuration && durationColumn >= 0) it.getLong(durationColumn).coerceAtLeast(0L) else 0L,
                    width = if (includeDeferredMetadata && widthColumn >= 0) it.getInt(widthColumn).coerceAtLeast(0) else 0,
                    height = if (includeDeferredMetadata && heightColumn >= 0) it.getInt(heightColumn).coerceAtLeast(0) else 0
                )
                
                items.add(mediaItem)
            }
        }
    }

    private fun needsDeferredMetadata(item: MediaItem): Boolean {
        return MediaMetadataPolicy.needsDetailedMetadata(item)
    }

    private fun enrichImageMetadataInFolder(
        folderPath: String,
        indexByPath: Map<String, Int>,
        items: MutableList<MediaItem>
    ): Boolean {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DATA,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        val folderQuery = buildFolderQuery(
            folderPath = folderPath,
            dataColumn = MediaStore.Images.Media.DATA,
            relativePathColumn = MediaStore.Images.Media.RELATIVE_PATH
        )

        var changed = false
        val cursor: Cursor? = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            folderQuery.selection,
            folderQuery.selectionArgs,
            null
        )

        cursor?.use {
            val idColumn = it.getColumnIndex(MediaStore.Images.Media._ID)
            val nameColumn = it.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            val relativePathColumn = it.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            val dataColumn = it.getColumnIndex(MediaStore.Images.Media.DATA)
            val sizeColumn = it.getColumnIndex(MediaStore.Images.Media.SIZE)
            val widthColumn = it.getColumnIndex(MediaStore.Images.Media.WIDTH)
            val heightColumn = it.getColumnIndex(MediaStore.Images.Media.HEIGHT)

            while (it.moveToNext()) {
                val fileName = if (nameColumn >= 0) it.getString(nameColumn) else null
                if (isTrashedName(fileName)) continue

                val path = resolveCursorMediaPath(
                    cursor = it,
                    dataColumn = dataColumn,
                    relativePathColumn = relativePathColumn,
                    nameColumn = nameColumn,
                    idColumn = idColumn,
                    fallbackContentUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                ) ?: continue
                if (path.startsWith("content://")) continue

                val file = File(path)
                if (file.parent != folderPath || isTrashedFile(file)) continue

                val index = indexByPath[path] ?: continue
                val current = items[index]
                if (current.isVideo || !needsDeferredMetadata(current)) continue

                val updated = current.copy(
                    size = if (current.size > 0L || sizeColumn < 0) current.size else it.getLong(sizeColumn).coerceAtLeast(0L),
                    width = if (current.width > 0 || widthColumn < 0) current.width else it.getInt(widthColumn).coerceAtLeast(0),
                    height = if (current.height > 0 || heightColumn < 0) current.height else it.getInt(heightColumn).coerceAtLeast(0)
                )

                if (updated != current) {
                    items[index] = updated
                    changed = true
                }
            }
        }

        return changed
    }

    private fun enrichVideoMetadataInFolder(
        folderPath: String,
        indexByPath: Map<String, Int>,
        items: MutableList<MediaItem>
    ): Boolean {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DURATION
        )
        val folderQuery = buildFolderQuery(
            folderPath = folderPath,
            dataColumn = MediaStore.Video.Media.DATA,
            relativePathColumn = MediaStore.Video.Media.RELATIVE_PATH
        )

        var changed = false
        val cursor: Cursor? = context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            folderQuery.selection,
            folderQuery.selectionArgs,
            null
        )

        cursor?.use {
            val idColumn = it.getColumnIndex(MediaStore.Video.Media._ID)
            val nameColumn = it.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
            val relativePathColumn = it.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            val dataColumn = it.getColumnIndex(MediaStore.Video.Media.DATA)
            val sizeColumn = it.getColumnIndex(MediaStore.Video.Media.SIZE)
            val widthColumn = it.getColumnIndex(MediaStore.Video.Media.WIDTH)
            val heightColumn = it.getColumnIndex(MediaStore.Video.Media.HEIGHT)
            val durationColumn = it.getColumnIndex(MediaStore.Video.Media.DURATION)

            while (it.moveToNext()) {
                val fileName = if (nameColumn >= 0) it.getString(nameColumn) else null
                if (isTrashedName(fileName)) continue

                val path = resolveCursorMediaPath(
                    cursor = it,
                    dataColumn = dataColumn,
                    relativePathColumn = relativePathColumn,
                    nameColumn = nameColumn,
                    idColumn = idColumn,
                    fallbackContentUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                ) ?: continue
                if (path.startsWith("content://")) continue

                val file = File(path)
                if (file.parent != folderPath || isTrashedFile(file)) continue

                val index = indexByPath[path] ?: continue
                val current = items[index]
                if (!current.isVideo || !needsDeferredMetadata(current)) continue

                val updated = current.copy(
                    size = if (current.size > 0L || sizeColumn < 0) current.size else it.getLong(sizeColumn).coerceAtLeast(0L),
                    width = if (current.width > 0 || widthColumn < 0) current.width else it.getInt(widthColumn).coerceAtLeast(0),
                    height = if (current.height > 0 || heightColumn < 0) current.height else it.getInt(heightColumn).coerceAtLeast(0),
                    duration = if (current.duration > 0L || durationColumn < 0) current.duration else it.getLong(durationColumn).coerceAtLeast(0L)
                )

                if (updated != current) {
                    items[index] = updated
                    changed = true
                }
            }
        }

        return changed
    }

    private fun enrichItemFromMediaStore(item: MediaItem): MediaItem {
        if (item.path.startsWith("content://")) return item

        val itemFile = File(item.path)
        val itemFolderPath = itemFile.parent
        val itemName = itemFile.name

        return if (item.isVideo) {
            val projection = arrayOf(
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.DURATION
            )
            val relativeFolderPath = itemFolderPath?.let { resolveRelativePathFromFolder(it) }
            val usesScopedSelection = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !relativeFolderPath.isNullOrBlank()
            val selection = if (usesScopedSelection) {
                "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.DISPLAY_NAME} = ?"
            } else {
                "${MediaStore.Video.Media.DATA} = ?"
            }
            val selectionArgs = if (usesScopedSelection) {
                arrayOf(relativeFolderPath!!, itemName)
            } else {
                arrayOf(item.path)
            }
            val cursor: Cursor? = context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )

            cursor?.use {
                if (!it.moveToFirst()) return@use item
                val sizeColumn = it.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val widthColumn = it.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val heightColumn = it.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                val durationColumn = it.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

                item.copy(
                    size = if (item.size > 0L) item.size else it.getLong(sizeColumn).coerceAtLeast(0L),
                    width = if (item.width > 0) item.width else it.getInt(widthColumn).coerceAtLeast(0),
                    height = if (item.height > 0) item.height else it.getInt(heightColumn).coerceAtLeast(0),
                    duration = if (item.duration > 0L) item.duration else it.getLong(durationColumn).coerceAtLeast(0L)
                )
            } ?: item
        } else {
            val projection = arrayOf(
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT
            )
            val relativeFolderPath = itemFolderPath?.let { resolveRelativePathFromFolder(it) }
            val usesScopedSelection = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !relativeFolderPath.isNullOrBlank()
            val selection = if (usesScopedSelection) {
                "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND ${MediaStore.Images.Media.DISPLAY_NAME} = ?"
            } else {
                "${MediaStore.Images.Media.DATA} = ?"
            }
            val selectionArgs = if (usesScopedSelection) {
                arrayOf(relativeFolderPath!!, itemName)
            } else {
                arrayOf(item.path)
            }
            val cursor: Cursor? = context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )

            cursor?.use {
                if (!it.moveToFirst()) return@use item
                val sizeColumn = it.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val widthColumn = it.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
                val heightColumn = it.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)

                item.copy(
                    size = if (item.size > 0L) item.size else it.getLong(sizeColumn).coerceAtLeast(0L),
                    width = if (item.width > 0) item.width else it.getInt(widthColumn).coerceAtLeast(0),
                    height = if (item.height > 0) item.height else it.getInt(heightColumn).coerceAtLeast(0)
                )
            } ?: item
        }
    }

    private fun fillMissingMetadataFromSource(item: MediaItem): MediaItem {
        return if (item.path.startsWith("content://")) {
            fillMissingMetadataFromUri(item, Uri.parse(item.path))
        } else {
            fillMissingMetadataFromFile(item)
        }
    }

    private fun fillMissingMetadataFromFile(item: MediaItem): MediaItem {
        val file = File(item.path)
        var updated = item

        if (updated.size <= 0L && file.exists()) {
            updated = updated.copy(size = file.length().coerceAtLeast(0L))
        }

        if (updated.width <= 0 || updated.height <= 0) {
            updated = if (updated.isVideo) {
                val metadata = getVideoMetadataFromPath(item.path)
                updated.copy(
                    width = if (updated.width > 0) updated.width else metadata.width,
                    height = if (updated.height > 0) updated.height else metadata.height,
                    duration = if (updated.duration > 0L) updated.duration else metadata.duration
                )
            } else {
                val (width, height) = getImageDimensionsFromPath(item.path)
                updated.copy(
                    width = if (updated.width > 0) updated.width else width,
                    height = if (updated.height > 0) updated.height else height
                )
            }
        }

        return updated
    }

    private fun fillMissingMetadataFromUri(item: MediaItem, uri: Uri): MediaItem {
        var updated = item

        if (updated.size <= 0L) {
            val uriSize = try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length.takeIf { it > 0L } ?: -1L
                } ?: -1L
            } catch (_: Exception) {
                -1L
            }
            if (uriSize > 0L) {
                updated = updated.copy(size = uriSize)
            }
        }

        if (updated.width <= 0 || updated.height <= 0) {
            updated = if (updated.isVideo) {
                val metadata = getVideoMetadataFromUri(uri)
                updated.copy(
                    width = if (updated.width > 0) updated.width else metadata.width,
                    height = if (updated.height > 0) updated.height else metadata.height,
                    duration = if (updated.duration > 0L) updated.duration else metadata.duration
                )
            } else {
                val (width, height) = getImageDimensionsFromUri(uri)
                updated.copy(
                    width = if (updated.width > 0) updated.width else width,
                    height = if (updated.height > 0) updated.height else height
                )
            }
        }

        return updated
    }

    private data class VideoMetadata(
        val width: Int = 0,
        val height: Int = 0,
        val duration: Long = 0L
    )

    private fun getImageDimensionsFromPath(path: String): Pair<Int, Int> {
        return try {
            val options = BitmapFactory.Options()
            options.inJustDecodeBounds = true
            BitmapFactory.decodeFile(path, options)
            Pair(options.outWidth.coerceAtLeast(0), options.outHeight.coerceAtLeast(0))
        } catch (_: Exception) {
            Pair(0, 0)
        }
    }

    private fun getImageDimensionsFromUri(uri: Uri): Pair<Int, Int> {
        return try {
            val options = BitmapFactory.Options()
            options.inJustDecodeBounds = true
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                BitmapFactory.decodeStream(inputStream, null, options)
            }
            Pair(options.outWidth.coerceAtLeast(0), options.outHeight.coerceAtLeast(0))
        } catch (_: Exception) {
            Pair(0, 0)
        }
    }

    private fun getVideoMetadataFromPath(path: String): VideoMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            VideoMetadata(
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            )
        } catch (_: Exception) {
            VideoMetadata()
        } finally {
            retriever.release()
        }
    }

    private fun getVideoMetadataFromUri(uri: Uri): VideoMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            VideoMetadata(
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            )
        } catch (_: Exception) {
            VideoMetadata()
        } finally {
            retriever.release()
        }
    }
}
