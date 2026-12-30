package org.iurl.litegallery

import android.content.Context
import android.database.Cursor
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns

/** Local MediaStore images only. The containing preference supplies the exact folder key.
 * The stored value is never a URI to open, a file path or a thumbnail cache key. */
internal class FolderCoverRef private constructor(
    val volume: String,
    val id: Long,
    val added: Long,
    val version: String
) {
    fun encode() = "image-v1|$volume|$id|$added|$version"

    companion object {
        fun create(volume: String, id: Long, added: Long, version: String): FolderCoverRef? {
            if (id <= 0 || added <= 0 || volume.isEmpty() || volume.length > 128 ||
                volume == "external" || volume == "internal" ||
                volume.any { it !in 'a'..'z' && it !in '0'..'9' && it != '-' && it != '_' } ||
                version.isBlank() || version.length > 256 || version.any { it == '|' || it.isISOControl() }
            ) return null
            return FolderCoverRef(volume, id, added, version)
        }

        fun decode(value: String): FolderCoverRef? {
            if (value.length > 512) return null
            val parts = value.split('|', limit = 5)
            if (parts.size != 5 || parts[0] != "image-v1") return null
            return create(parts[1], parts[2].toLongOrNull() ?: return null,
                parts[3].toLongOrNull() ?: return null, parts[4])?.takeIf { it.encode() == value }
        }
    }
}

/** IO only. Even an unchanged LIMITED checkpoint needs a fresh, permission-filtered query. */
internal interface FolderCoverSource {
    fun checkpoint(): MediaIndexRepository.MediaStoreCheckpoint?
    fun version(volume: String): String?
    fun images(ids: List<Long>): Cursor?
}

internal class MediaStoreCoverSource(
    context: Context, database: MediaIndexDatabase
) : FolderCoverSource {
    private val app = context.applicationContext
    private val index = MediaIndexRepository(app, database)

    override fun checkpoint(): MediaIndexRepository.MediaStoreCheckpoint? {
        if (Build.VERSION.SDK_INT < 30) return null
        val access = LocalMediaAccess.scope(app)
        if (access == LocalMediaAccess.NONE || access == LocalMediaAccess.VIDEOS) return null
        return index.readMediaStoreCheckpoint().takeIf { it.version != null }
    }

    override fun version(volume: String): String? =
        if (Build.VERSION.SDK_INT >= 30) MediaStore.getVersion(app, volume) else null

    override fun images(ids: List<Long>): Cursor? {
        if (Build.VERSION.SDK_INT < 30 || ids.isEmpty()) return null
        return app.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaColumns._ID, MediaColumns.VOLUME_NAME, MediaColumns.GENERATION_ADDED,
                MediaColumns.DATA, MediaColumns.RELATIVE_PATH, MediaColumns.DISPLAY_NAME,
                MediaColumns.SIZE, MediaColumns.DATE_MODIFIED, MediaColumns.MIME_TYPE,
                MediaColumns.IS_PENDING, MediaColumns.IS_TRASHED),
            "${MediaColumns._ID} IN (${ids.joinToString(",") { "?" }})",
            ids.map { it.toString() }.toTypedArray(), null
        )
    }
}
