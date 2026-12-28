package org.iurl.litegallery

import android.net.Uri

/**
 * A single, freshly verified MediaStore row. Never materialized for every grid cell.
 * The aggregate collection on API 24–28 cannot provide a concrete volume. This
 * reference is for one operation, not a persistent identifier across index rebuilds.
 */
internal class MediaRef(
    val volume: String?,
    val id: Long,
    val isVideo: Boolean,
    val uri: Uri,
    val generationAdded: Long?
)
