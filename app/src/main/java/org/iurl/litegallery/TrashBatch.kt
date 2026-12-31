package org.iurl.litegallery

import android.os.Bundle

/** Only the outstanding system request survives recreation. Never replay the original selection. */
internal class TrashBatch(
    val request: String,
    val keys: List<FavoriteIdentity>,
    val access: LocalMediaAccess,
    val generation: Long,
    val total: Int,
    val previous: Int
) {
    val version = keys.first().sourceVersion
    val source = "${access.name}:external_primary=$version"

    init {
        require(request.isNotEmpty() && version.isNotBlank() && generation >= 0 && !access.mustRefresh)
        require(keys.size in 1..MediaTrashExecutor.LIMIT && previous in 0..total - keys.size)
        require(keys.distinctBy { it.mediaStoreId }.size == keys.size)
        require(keys.all {
            it.volumeName == "external_primary" && it.sourceVersion == version &&
                (it.mediaType == MEDIA_INDEX_TYPE_IMAGE || it.mediaType == MEDIA_INDEX_TYPE_VIDEO) &&
                it.mediaStoreId > 0 && it.generationAdded > 0 && it.sizeBytes > 0 && it.dateModifiedMs > 0
        })
    }

    /** Five longs per item. No paths, URI strings, thumbnails or future batches. */
    fun save() = Bundle().apply {
        putString("request", request)
        putString("version", version)
        putString("access", access.name)
        putLong("generation", generation)
        putInt("total", total)
        putInt("previous", previous)
        val values = LongArray(keys.size * WIDTH)
        keys.forEachIndexed { i, row ->
            val start = WIDTH * i
            values[start] = if (row.mediaType == MEDIA_INDEX_TYPE_VIDEO) 1 else 0
            values[start + 1] = row.mediaStoreId
            values[start + 2] = row.generationAdded
            values[start + 3] = row.sizeBytes
            values[start + 4] = row.dateModifiedMs
        }
        putLongArray("keys", values)
    }

    companion object {
        private const val WIDTH = 5

        fun restore(state: Bundle): TrashBatch {
            val values = checkNotNull(state.getLongArray("keys"))
            check(values.size % WIDTH == 0 && values.size / WIDTH in 1..MediaTrashExecutor.LIMIT)
            val version = checkNotNull(state.getString("version"))
            val keys = List(values.size / WIDTH) { i ->
                val start = WIDTH * i
                val type = when (values[start]) {
                    0L -> MEDIA_INDEX_TYPE_IMAGE
                    1L -> MEDIA_INDEX_TYPE_VIDEO
                    else -> error("Invalid media type")
                }
                FavoriteIdentity("external_primary", version, type, values[start + 1], values[start + 2],
                    values[start + 3], values[start + 4])
            }
            return TrashBatch(checkNotNull(state.getString("request")), keys,
                LocalMediaAccess.valueOf(checkNotNull(state.getString("access"))),
                state.getLong("generation", -1), state.getInt("total"), state.getInt("previous"))
        }
    }
}
