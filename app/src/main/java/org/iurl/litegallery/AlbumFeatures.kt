package org.iurl.litegallery

/**
 * Independent release switches. Keep schema v11, saved definitions, file reconciliation and
 * existing search/sort semantics intact when withdrawing an entry point.
 */
internal object AlbumFeatures {
    const val SMART_SHORTCUTS = true
    const val LARGE_FILE_ENTRY = true
    const val MANUAL_EDITS = true
}
