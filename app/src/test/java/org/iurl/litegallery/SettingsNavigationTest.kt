package org.iurl.litegallery

import android.os.Environment
import android.os.Looper
import android.view.View
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import java.io.File
import java.lang.reflect.Modifier
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowEnvironment

@Implements(Environment::class)
class SettingsEnvironmentShadow : ShadowEnvironment() {
    companion object {
        @JvmStatic
        @Implementation
        fun isExternalStorageManager(): Boolean = false
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [SettingsEnvironmentShadow::class])
class SettingsNavigationTest {

    @Test
    fun preferenceXmlFragmentReferencesResolveAndAreKeptForR8() {
        val xmlDir = findProjectFile("app/src/main/res/xml")
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val fragmentNames = linkedSetOf<String>()

        xmlDir.listFiles { file -> file.extension == "xml" }
            ?.sortedBy { it.name }
            ?.forEach { file ->
                val doc = factory.newDocumentBuilder().parse(file)
                val elements = doc.getElementsByTagName("*")
                for (index in 0 until elements.length) {
                    val attrs = elements.item(index).attributes ?: continue
                    for (attrIndex in 0 until attrs.length) {
                        val attr = attrs.item(attrIndex)
                        val localName = attr.localName ?: attr.nodeName.substringAfter(':')
                        if (localName == "fragment" && attr.nodeValue.isNotBlank()) {
                            fragmentNames += attr.nodeValue
                        }
                    }
                }
            }

        assertTrue("Expected at least one preference fragment declaration in res/xml", fragmentNames.isNotEmpty())
        fragmentNames.forEach { className ->
            val clazz = Class.forName(className)
            assertTrue(
                "$className must extend PreferenceFragmentCompat",
                PreferenceFragmentCompat::class.java.isAssignableFrom(clazz)
            )
            assertTrue(
                "$className must be public so R8 keep rule and FragmentFactory match",
                Modifier.isPublic(clazz.modifiers)
            )
            assertNotNull(
                "$className must have a public no-arg constructor",
                clazz.getConstructor()
            )
        }

        val proguardRules = findProjectFile("app/proguard-rules.pro").readText()
        assertTrue(
            "app/proguard-rules.pro must keep PreferenceFragmentCompat subclasses for android:fragment inflation",
            proguardRules.contains("-keep public class * extends androidx.preference.PreferenceFragmentCompat")
        )
    }

    @Test
    fun clickingEveryMainSettingsEntryOpensExpectedSubScreenAndPopsBack() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        activity.supportFragmentManager.executePendingTransactions()

        val expectedSubScreens = linkedMapOf(
            "screen_display" to listOf("theme_pack", "default_sort_order", "app_language"),
            "screen_video" to listOf("video_single_tap_action", "restore_brightness"),
            "screen_rename" to listOf("rename_history_count", "rename_default_sort"),
            "screen_storage" to listOf("external_folder_access_prompt_enabled", "trash_retention_days"),
            "screen_backup" to listOf("export_settings", "import_settings"),
            "screen_advanced" to listOf("enable_playback_diagnostics"),
            "screen_about" to listOf("about_app_name", "about_edition", "about_version")
        )

        val footerCard = activity.findViewById<View>(R.id.offlineFooterCard)
        assertEquals(View.VISIBLE, footerCard.visibility)

        expectedSubScreens.forEach { (screenKey, expectedKeys) ->
            val rootFragment = activity.supportFragmentManager
                .findFragmentById(R.id.settings_container) as SettingsActivity.SettingsFragment
            val entry = checkNotNull(rootFragment.findPreference<Preference>(screenKey)) {
                "Missing main settings entry $screenKey"
            }

            entry.performClick()
            activity.supportFragmentManager.executePendingTransactions()

            assertEquals(1, activity.supportFragmentManager.backStackEntryCount)
            assertEquals(View.GONE, footerCard.visibility)

            val childFragment = activity.supportFragmentManager
                .findFragmentById(R.id.settings_container) as SettingsActivity.SettingsFragment
            expectedKeys.forEach { childKey ->
                assertNotNull(
                    "Expected preference '$childKey' in sub-screen '$screenKey'",
                    childFragment.findPreference<Preference>(childKey)
                )
            }

            assertTrue(activity.supportFragmentManager.popBackStackImmediate())
            assertEquals(0, activity.supportFragmentManager.backStackEntryCount)
            assertEquals(View.VISIBLE, footerCard.visibility)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun onPreferenceStartFragmentReturnsFalseWhenFragmentIsMissing() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        activity.supportFragmentManager.executePendingTransactions()

        val rootFragment = activity.supportFragmentManager
            .findFragmentById(R.id.settings_container) as SettingsActivity.SettingsFragment
        val prefWithoutFragment = Preference(activity).apply {
            key = "no_fragment"
            fragment = null
        }

        assertFalse(activity.onPreferenceStartFragment(rootFragment, prefWithoutFragment))
        assertEquals(0, activity.supportFragmentManager.backStackEntryCount)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun findProjectFile(relativePath: String): File {
        val userDir = requireNotNull(System.getProperty("user.dir"))
        return generateSequence(File(userDir)) { it.parentFile }
            .map { File(it, relativePath) }
            .firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from $userDir")
    }
}
