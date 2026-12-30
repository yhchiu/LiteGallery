package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionBarPreferencesTest {

    private val supported = listOf(
        "delete",
        "rename",
        ActionBarPreferences.ACTION_FAVORITE,
        "rotate_screen",
        "properties",
        ActionBarPreferences.ACTION_SCAN_QR,
        "reload_video"
    )

    @Test
    fun favoriteRespectsExplicitVisibilityAndPosition() {
        val key = ActionBarPreferences.ACTION_FAVORITE
        assertTrue(key in ActionBarPreferences.visible(null))
        assertTrue(key !in ActionBarPreferences.visible("delete,rename"))
        assertTrue(ActionBarPreferences.visible("").isEmpty())
        assertTrue(key in ActionBarPreferences.visible("rename,favorite"))
        assertEquals(key, ActionBarPreferences.resolveOrder("favorite,delete", supported).first())
    }

    @Test
    fun resolveOrder_returnsDefaultsWhenNothingStored() {
        assertEquals(
            ActionBarPreferences.DEFAULT_ACTION_ORDER,
            ActionBarPreferences.resolveOrder(null, supported)
        )
        assertTrue(ActionBarPreferences.ACTION_SCAN_QR in ActionBarPreferences.DEFAULT_ACTION_ORDER)
    }

    @Test
    fun resolveOrder_preservesCustomOrderAndAppendsNewlyAddedDefaults() {
        val legacyStored = "properties,rename,delete,rotate_screen,reload_video"

        val resolved = ActionBarPreferences.resolveOrder(legacyStored, supported)

        assertEquals(
            listOf(
                "properties",
                "rename",
                "delete",
                "rotate_screen",
                "reload_video",
                ActionBarPreferences.ACTION_FAVORITE,
                ActionBarPreferences.ACTION_SCAN_QR
            ),
            resolved
        )
    }

    @Test
    fun resolveOrder_dropsUnknownAndDuplicateKeys() {
        val resolved = ActionBarPreferences.resolveOrder(
            "rename,unknown_action,rename,delete",
            supported
        )

        assertEquals(
            listOf(
                "rename",
                "delete",
                ActionBarPreferences.ACTION_FAVORITE,
                "rotate_screen",
                "properties",
                ActionBarPreferences.ACTION_SCAN_QR,
                "reload_video"
            ),
            resolved
        )
    }
}
