package org.iurl.litegallery

import android.content.ContentResolver
import android.content.ContentUris
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import java.io.File

internal object MediaRefResolver {
    // An organizational key. It must never be used to construct the actual file path.
    private const val FOLDER_PREFIX = "mediastore-folder://"

    fun isVirtualFolder(path: String) = path.startsWith(FOLDER_PREFIX)

    fun splitFolder(path: String): Pair<String, String>? {
        if (!isVirtualFolder(path)) return null
        val key = path.removePrefix(FOLDER_PREFIX)
        val volume = key.substringBefore('/')
        val relative = key.substringAfter('/', "")
        if (!validVolume(volume) || relative.isBlank()) return null
        return volume to "$relative/"
    }

    private fun validVolume(volume: String?) =
        !volume.isNullOrBlank() && volume != MediaStore.VOLUME_EXTERNAL &&
            volume != MediaStore.VOLUME_INTERNAL && '/' !in volume

    private fun Cursor.volume(): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        val column = getColumnIndex(MediaColumns.VOLUME_NAME)
        if (column < 0) return null
        return getString(column)?.takeIf(::validVolume)
    }

    private fun uri(volume: String?, id: Long, video: Boolean): Uri {
        val source = volume ?: "external"
        val collection = if (video) MediaStore.Video.Media.getContentUri(source)
            else MediaStore.Images.Media.getContentUri(source)
        return ContentUris.withAppendedId(collection, id)
    }

    /** The common DATA case never reads or allocates a volume string. */
    fun pathOrUri(row: Cursor, dataColumn: Int, idColumn: Int, video: Boolean): String? {
        if (dataColumn >= 0) row.getString(dataColumn)?.takeIf { it.isNotBlank() }?.let { return it }
        val volume = row.volume() ?: return null
        val id = if (idColumn >= 0) row.getLong(idColumn) else return null
        return if (id > 0) uri(volume, id, video).toString() else null
    }

    fun folder(row: Cursor, path: String, relativeColumn: Int): String? {
        if (!path.startsWith("content://")) return File(path).parent
        val volume = row.volume() ?: return null
        if (relativeColumn < 0) return null
        val relative = row.getString(relativeColumn)?.trimEnd('/') ?: return null
        if (relative.isBlank() || relative.startsWith('/')) return null
        return "$FOLDER_PREFIX$volume/$relative"
    }

    /** IO only. Match the complete DATA value, never just a relative directory and name. */
    fun resolveFile(resolver: ContentResolver, item: MediaItem, requireMetadata: Boolean = false): MediaRef? {
        if (!item.path.startsWith('/')) return null
        val collection = if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns = mutableListOf(MediaColumns._ID, MediaColumns.DATA, MediaColumns.DATE_MODIFIED, MediaColumns.SIZE)
        if (Build.VERSION.SDK_INT >= 29) columns.add(MediaColumns.VOLUME_NAME)
        if (Build.VERSION.SDK_INT >= 30) columns.add(MediaColumns.GENERATION_ADDED)
        return try {
            resolver.query(collection, columns.toTypedArray(), "${MediaColumns.DATA} = ?",
                arrayOf(item.path), null)?.use { match(it, item, requireMetadata) }
        } catch (_: Exception) {
            null
        }
    }

    internal fun match(cursor: Cursor, item: MediaItem, requireMetadata: Boolean = false): MediaRef? {
        if (!cursor.moveToFirst() || cursor.count != 1) return null
        val path = cursor.getString(cursor.getColumnIndexOrThrow(MediaColumns.DATA))
        if (path != item.path) return null
        val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaColumns._ID))
        if (id <= 0 || item.id > 0 && item.id != id) return null
        val volume = cursor.volume()
        if (Build.VERSION.SDK_INT >= 29 && volume == null) return null
        if (item.id > 0) {
            val size = cursor.getLong(cursor.getColumnIndexOrThrow(MediaColumns.SIZE))
            val modified = cursor.getLong(cursor.getColumnIndexOrThrow(MediaColumns.DATE_MODIFIED))
            if (requireMetadata && (size <= 0 || modified <= 0)) return null
            if (item.size > 0 && size > 0 && size != item.size) return null
            if (item.dateModified > 0 && modified > 0 && modified != item.dateModified / 1000) return null
        }
        val added = if (Build.VERSION.SDK_INT >= 30) {
            cursor.getColumnIndex(MediaColumns.GENERATION_ADDED).takeIf { it >= 0 && !cursor.isNull(it) }
                ?.let { cursor.getLong(it) }
        } else null
        return MediaRef(volume, id, item.isVideo, uri(volume, id, item.isVideo), added)
    }
}

/** RELATIVE_PATH and VOLUME_NAME were both introduced in API 29. */
internal fun Array<String>.withMediaVolume(): Array<String> =
    if (Build.VERSION.SDK_INT >= 29) this + MediaColumns.VOLUME_NAME
    else filterNot { it == MediaColumns.RELATIVE_PATH }.toTypedArray()
