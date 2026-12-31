package org.iurl.litegallery

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.system.Os
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

internal data class DeleteOperationResult(
    val success: Boolean,
    val error: Exception? = null,
    val userActionIntentSender: android.content.IntentSender? = null,
    val userActionUri: Uri? = null,
    val userActionType: DeleteUserActionType? = null,
    val favoriteRequest: String? = null,
    val pendingLocalTrash: Boolean = false
)

internal enum class DeleteUserActionType { DELETE_URI, TRASH_URI }

/** Runs on IO. System confirmation is launched separately by the Activity. */
internal object ViewerLocalFiles {
    suspend fun delete(
        context: Context,
        item: MediaItem,
        trash: Boolean,
        perform: (File, Uri?) -> DeleteOperationResult
    ): DeleteOperationResult {
        val file = item.getFile()
        if (!file.exists()) return DeleteOperationResult(false)
        val ref = MediaRefResolver.resolveFile(context.contentResolver, item)
        if (item.id > 0 && ref == null) return DeleteOperationResult(false)
        if (ref == null || item.id <= 0) return perform(file, ref?.uri)
        FavoriteEdits.awaitIdle()
        val tracker = FavoriteMediaChanges.open(context) ?: return perform(file, ref.uri)
        val action = if (trash) MediaChangeAction.TRASH else MediaChangeAction.DELETE
        val change = tracker.prepare(item, ref, action) ?: return perform(file, ref.uri)
        val result = try {
            val current = MediaRefResolver.resolveFile(context.contentResolver, item)
            if (current == null || current.uri != ref.uri || current.generationAdded != ref.generationAdded) {
                DeleteOperationResult(false)
            } else perform(file, ref.uri)
        } catch (e: Exception) {
            tracker.cancel(change)
            throw e
        }
        return when {
            result.success -> result.also { tracker.completed(change) }
            result.userActionIntentSender != null -> {
                try {
                    result.copy(favoriteRequest = tracker.attach(listOf(change)))
                } catch (e: Exception) {
                    tracker.cancel(change)
                    throw e
                }
            }
            else -> result.also { tracker.cancel(change) }
        }
    }

    sealed interface Rename {
        data object Exists : Rename
        data object Failed : Rename
        data class Success(val item: MediaItem) : Rename
    }

    suspend fun rename(context: Context, item: MediaItem, target: File): Rename {
        val old = item.getFile()
        if (target.parentFile != old.parentFile || target.name in listOf(".", "..")) return Rename.Failed
        if (target.exists()) return Rename.Exists
        FavoriteEdits.awaitIdle()
        val tracker = if (item.id > 0) FavoriteMediaChanges.open(context) else null
        val change = tracker?.let {
            val ref = MediaRefResolver.resolveFile(context.contentResolver, item) ?: return Rename.Failed
            it.prepare(item, ref, MediaChangeAction.RENAME)
        }
        // Keep the original inode alive until verification. Matching paths or timestamps alone
        // do not suffice when a provider allocates a different ID after the rename.
        val handle = if (change != null) runCatching { old.inputStream() }.getOrNull() else null
        handle.use {
            val renamed = try {
                val live = if (change != null) MediaRefResolver.resolveFile(context.contentResolver, item) else null
                val valid = change == null || (live?.volume == change.source.volumeName &&
                    live.generationAdded == change.source.generationAdded)
                valid && !target.exists() && old.renameTo(target)
            } catch (_: SecurityException) {
                false
            }
            if (!renamed) {
                if (change != null) tracker.cancel(change)
                return Rename.Failed
            }
            val updated = item.copy(path = target.absolutePath, name = target.name)
            val scanned = if (change != null) CompletableDeferred<Unit>() else null
            try {
                MediaScannerConnection.scanFile(context.applicationContext,
                    arrayOf(old.absolutePath, target.absolutePath), null) { path, _ ->
                    if (path == target.absolutePath) scanned?.complete(Unit)
                }
            } catch (_: Exception) {
                scanned?.complete(Unit)
            }
            if (change == null) return Rename.Success(updated)
            suspend fun verify() = tracker.renamed(change, updated) {
                if (handle == null) false else {
                    val original = Os.fstat(handle.fd)
                    val actual = Os.lstat(target.absolutePath)
                    original.st_dev == actual.st_dev && original.st_ino == actual.st_ino &&
                        original.st_size == change.source.sizeBytes
                }
            }
            val id = verify() ?: withTimeoutOrNull(2_000) {
                checkNotNull(scanned).await()
                verify()
            }
            return Rename.Success(updated.copy(id = id ?: MediaItem.NO_MEDIASTORE_ID))
        }
    }
}
