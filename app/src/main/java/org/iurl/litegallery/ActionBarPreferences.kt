package org.iurl.litegallery

object ActionBarPreferences {
    const val PREFS_NAME = "action_bar_prefs"
    const val KEY_ORDER = "order"
    const val KEY_VISIBLE = "visible"
    const val ACTION_FAVORITE = "favorite"
    const val ACTION_SCAN_QR = "scan_qr"

    // Keep first-install defaults aligned with Customize Action Bar settings UI.
    val DEFAULT_ACTION_ORDER = listOf(
        "delete",
        "rename",
        ACTION_FAVORITE,
        "rotate_screen",
        "properties",
        ACTION_SCAN_QR,
        "reload_video"
    )

    fun visible(stored: String?): Set<String> =
        stored?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: DEFAULT_ACTION_ORDER.toSet()

    /**
     * Resolves the ordered list of action keys from [storedOrderRaw], keeping only [supportedKeys]
     * in user-defined order and appending any newly added defaults that are not yet stored.
     */
    fun resolveOrder(storedOrderRaw: String?, supportedKeys: Collection<String>): List<String> {
        val supportedSet = supportedKeys.toSet()
        val stored = storedOrderRaw
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && it in supportedSet }
            ?.distinct()
            .orEmpty()
        val base = if (stored.isNotEmpty()) stored else DEFAULT_ACTION_ORDER.filter { it in supportedSet }
        val missingDefaults = DEFAULT_ACTION_ORDER.filter { it in supportedSet && it !in base }
        return base + missingDefaults
    }
}
