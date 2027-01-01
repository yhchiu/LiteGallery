package org.iurl.litegallery

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.MenuItem
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceFragmentCompat
import org.iurl.litegallery.databinding.ActivitySettingsBinding
import org.iurl.litegallery.theme.GradientHelper
import org.iurl.litegallery.theme.ThemeColorResolver
import org.iurl.litegallery.theme.ThemeVariant

class SettingsActivity : AppCompatActivity(), PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {

    private lateinit var binding: ActivitySettingsBinding
    private var currentPackKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Apply theme pack before setting content view
        ThemeHelper.applyTheme(this)
        ThemeHelper.applyPackTheme(this, ThemeVariant.NoActionBar)

        super.onCreate(savedInstanceState)
        ThemeHelper.captureCustomThemeGeneration(this)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        currentPackKey = ThemeHelper.getCurrentPack(this).key

        // Handle window insets for navigation bar
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
        binding.root.setOnApplyWindowInsetsListener { view, insets ->
            val navigationInsets = insets.getInsets(android.view.WindowInsets.Type.navigationBars())
            val statusInsets = insets.getInsets(android.view.WindowInsets.Type.statusBars())
            // Apply padding to prevent navigation bar overlap
            view.setPadding(0, statusInsets.top, 0, navigationInsets.bottom)
            insets
        }

        setupToolbar()
        ThemeHelper.applyRuntimeCustomColors(this)
        applySettingsGradientAccent()
        binding.root.post { applySettingsGradientAccent() }
        
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.settings_container, SettingsFragment())
                .commit()
        }
    }
    
    override fun onResume() {
        super.onResume()
        // Apply theme in case the user changed pack/mode in ThemePackActivity
        ThemeHelper.applyTheme(this)

        // Recreate if the pack changed (e.g., user picked a new pack from
        // ThemePackActivity and that didn't itself trigger a system-wide recreate)
        val newPackKey = ThemeHelper.getCurrentPack(this).key
        if (currentPackKey != null && currentPackKey != newPackKey) {
            recreate()
            return
        }
        currentPackKey = newPackKey
        if (ThemeHelper.checkAndRecreateForCustomThemeChange(this)) return
        applySettingsGradientAccent()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                if (supportFragmentManager.backStackEntryCount > 0) {
                    supportFragmentManager.popBackStack()
                } else {
                    finish()
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
    
    override fun onPreferenceStartFragment(
        caller: PreferenceFragmentCompat,
        pref: androidx.preference.Preference
    ): Boolean {
        val fragmentName = pref.fragment ?: return false
        val args = Bundle(pref.extras).apply {
            putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pref.key)
        }
        val fragment = supportFragmentManager.fragmentFactory.instantiate(
            classLoader,
            fragmentName
        ).apply {
            arguments = args
            setTargetFragment(caller, 0)
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.settings_container, fragment)
            .addToBackStack(null)
            .commit()
        return true
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            // Title lives in the hero block below the toolbar (Phase 5).
            title = ""
        }
        
        supportFragmentManager.addOnBackStackChangedListener {
            val isRoot = supportFragmentManager.backStackEntryCount == 0
            if (isRoot) {
                binding.offlineFooterCard.visibility = android.view.View.VISIBLE
            } else {
                binding.offlineFooterCard.visibility = android.view.View.GONE
            }
        }
    }

    private fun applySettingsGradientAccent() {
        val gradient = GradientHelper.createForCurrentPack(this, binding.offlineFooterCard.radius) ?: return
        val primary = ThemeColorResolver.resolveColor(
            this,
            com.google.android.material.R.attr.colorPrimary,
            Color.TRANSPARENT,
        )
        val onPrimary = ThemeColorResolver.resolveColor(
            this,
            com.google.android.material.R.attr.colorOnPrimary,
            Color.WHITE,
        )

        binding.offlineFooterCard.setCardBackgroundColor(Color.TRANSPARENT)
        binding.offlineFooterCard.strokeWidth = 0
        binding.offlineFooterContent.background = gradient
        binding.offlineFooterContent.setTag(R.id.tag_custom_theme_skip_subtree, true)
        binding.settingsOfflineTitle.setTextColor(onPrimary)
        binding.settingsOfflineBody.setTextColor(onPrimary.withAlpha(0xCC))

        binding.shieldIconCard.setCardBackgroundColor(primary)
        binding.shieldIconBg.background = null
        binding.shieldIconImage.imageTintList = ColorStateList.valueOf(onPrimary)
    }

    private fun Int.withAlpha(alpha: Int): Int =
        (this and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
    
    class SettingsFragment : PreferenceFragmentCompat() {

        private lateinit var settingsHelper: SettingsExportImportHelper

        // Activity result launchers for file picking
        private val exportFileLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            uri?.let { exportToUri(it) }
        }

        private val importFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { importFromUri(it) }
        }

        override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            ThemeHelper.applyRuntimeCustomColors(requireActivity())
        }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val xmlRes = when (rootKey) {
                "screen_display" -> R.xml.pref_display
                "screen_video" -> R.xml.pref_video
                "screen_rename" -> R.xml.pref_rename
                "screen_storage" -> R.xml.pref_storage
                "screen_advanced" -> R.xml.pref_advanced
                "screen_backup" -> R.xml.pref_backup
                "screen_about" -> R.xml.pref_about
                else -> R.xml.pref_main
            }
            setPreferencesFromResource(xmlRes, null)

            // Initialize settings helper
            settingsHelper = SettingsExportImportHelper(requireContext())

            // Handle language preference change
            findPreference<androidx.preference.ListPreference>("app_language")?.setOnPreferenceChangeListener { _, newValue ->
                val language = newValue as String
                LocaleHelper.setLanguage(requireContext(), language)

                // Update summary to show selected language
                val preference = findPreference<androidx.preference.ListPreference>("app_language")
                preference?.summary = LocaleHelper.getLanguageDisplayName(requireContext(), language)

                // Apply locale immediately - AppCompatDelegate handles recreation
                LocaleHelper.applyLocale(requireContext())

                true
            }

            // Open the Theme Pack picker (Mode + Pack are chosen there).
            findPreference<androidx.preference.Preference>("theme_pack")?.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), ThemePackActivity::class.java))
                true
            }

            // Handle Customize Action Bar click
            findPreference<androidx.preference.Preference>("customize_action_bar")?.setOnPreferenceClickListener {
                showCustomizeActionBarDialog()
                true
            }

            // Handle Export Settings click
            findPreference<androidx.preference.Preference>("export_settings")?.setOnPreferenceClickListener {
                exportSettings()
                true
            }

            // Handle Import Settings click
            findPreference<androidx.preference.Preference>("import_settings")?.setOnPreferenceClickListener {
                importSettings()
                true
            }
            
            // Handle rename history count preference change
            findPreference<androidx.preference.ListPreference>("rename_history_count")?.setOnPreferenceChangeListener { _, newValue ->
                val count = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("rename_history_count")
                preference?.summary = "$count items"
                true
            }
            
            // Handle rename default sort preference change
            findPreference<androidx.preference.ListPreference>("rename_default_sort")?.setOnPreferenceChangeListener { _, newValue ->
                val sortValue = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("rename_default_sort")
                preference?.summary = when (sortValue) {
                    "time_desc" -> getString(R.string.time_descending)
                    "time_asc" -> getString(R.string.time_ascending)
                    "text_asc" -> getString(R.string.text_ascending)
                    "text_desc" -> getString(R.string.text_descending)
                    "text_ignore_asc" -> getString(R.string.text_ignore_alphanum_ascending)
                    "text_ignore_desc" -> getString(R.string.text_ignore_alphanum_descending)
                    else -> getString(R.string.time_descending)
                }
                true
            }
            
            // Handle display settings preference changes
            setupDisplaySettingsListeners()

            // Handle video settings preference changes
            setupVideoSettingsListeners()

            // Handle trash settings preference changes
            setupTrashSettingsListeners()

            // Handle optional advanced full storage access mode
            setupAdvancedStorageAccessListener()
            setupExternalFolderGrantManagementListeners()

            // Set initial summaries
            updateLanguageSummary()
            updateThemeSummary()
            updateRenameSummary()
            updateDisplaySummary()
            updateVideoSettingsSummary()
            updateTrashSettingsSummary()
            updateAdvancedStorageAccessSummary()
            updateExternalFolderGrantSummary()
            updateAboutSummary()
        }

        override fun onResume() {
            super.onResume()
            updateAdvancedStorageAccessSummary()
            updateExternalFolderGrantSummary()
        }

        override fun onDisplayPreferenceDialog(preference: androidx.preference.Preference) {
            super.onDisplayPreferenceDialog(preference)
            parentFragmentManager.executePendingTransactions()
            applyRuntimeCustomColorsToPreferenceDialog()
            view?.post { applyRuntimeCustomColorsToPreferenceDialog() }
        }

        private fun applyRuntimeCustomColorsToPreferenceDialog() {
            val dialog = (
                parentFragmentManager.findFragmentByTag(PREFERENCE_DIALOG_FRAGMENT_TAG)
                    as? androidx.fragment.app.DialogFragment
                )?.dialog ?: return
            applyRuntimeCustomColors(dialog)
            dialog.window?.decorView?.post { applyRuntimeCustomColors(dialog) }
        }

        private fun applyRuntimeCustomColors(dialog: android.app.Dialog) {
            when (dialog) {
                is android.app.AlertDialog -> ThemeHelper.applyRuntimeCustomColors(dialog)
                is androidx.appcompat.app.AlertDialog -> ThemeHelper.applyRuntimeCustomColors(dialog)
            }
        }
        
        private fun updateThemeSummary() {
            val packPreference = findPreference<androidx.preference.Preference>("theme_pack") ?: return
            val ctx = requireContext()
            val pack = ThemeHelper.getCurrentPack(ctx)
            val packName = ctx.getString(pack.nameRes)
            val modeBadge = when {
                pack.isDarkOnly -> ctx.getString(R.string.pack_badge_dark_only)
                pack.isLightOnly -> ctx.getString(R.string.pack_badge_light_only)
                else -> {
                    val themePref = ThemeHelper.getCurrentTheme(ctx)
                    ThemeHelper.getThemeDisplayName(ctx, themePref)
                }
            }
            packPreference.summary = ctx.getString(R.string.theme_pack_summary_format, packName, modeBadge)
        }

        private fun updateAboutSummary() {
            val editionName = getEditionDisplayName()
            val versionName = BuildConfig.VERSION_NAME
            val appName = requireContext().applicationInfo.loadLabel(requireContext().packageManager)

            findPreference<androidx.preference.Preference>("screen_about")?.summary =
                getString(R.string.about_settings_summary_format, appName, editionName, versionName)
            findPreference<androidx.preference.Preference>("about_app_name")?.summary = appName
            findPreference<androidx.preference.Preference>("about_edition")?.summary = editionName
            findPreference<androidx.preference.Preference>("about_version")?.summary = versionName
            findPreference<androidx.preference.Preference>("about_build_type")?.summary = BuildConfig.BUILD_TYPE
            findPreference<androidx.preference.Preference>("about_capabilities")?.summary =
                if (BuildConfig.FLAVOR == "plus") {
                    getString(R.string.about_capabilities_plus)
                } else {
                    getString(R.string.about_capabilities_core)
                }
        }

        private fun getEditionDisplayName(): String {
            return when (BuildConfig.FLAVOR) {
                "plus" -> getString(R.string.app_edition_plus)
                else -> getString(R.string.app_edition_core)
            }
        }

        private fun updateLanguageSummary() {
            val languagePreference = findPreference<androidx.preference.ListPreference>("app_language")
            val currentLanguage = LocaleHelper.getCurrentLanguage(requireContext())
            languagePreference?.summary = LocaleHelper.getLanguageDisplayName(requireContext(), currentLanguage)
        }

        private fun updateRenameSummary() {
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())

            // Update history count summary
            val historyCount = prefs.getString("rename_history_count", "30")
            val historyCountPreference = findPreference<androidx.preference.ListPreference>("rename_history_count")
            historyCountPreference?.summary = "$historyCount items"

            // Update default sort summary
            val sortValue = prefs.getString("rename_default_sort", "time_desc")
            val sortPreference = findPreference<androidx.preference.ListPreference>("rename_default_sort")
            sortPreference?.summary = when (sortValue) {
                "time_desc" -> getString(R.string.time_descending)
                "time_asc" -> getString(R.string.time_ascending)
                "text_asc" -> getString(R.string.text_ascending)
                "text_desc" -> getString(R.string.text_descending)
                "text_ignore_asc" -> getString(R.string.text_ignore_alphanum_ascending)
                "text_ignore_desc" -> getString(R.string.text_ignore_alphanum_descending)
                else -> getString(R.string.time_descending)
            }
        }

        private fun setupDisplaySettingsListeners() {
            val positionsSupported = android.os.Build.VERSION.SDK_INT >= 30
            findPreference<androidx.preference.Preference>(REMEMBER_POSITIONS)?.isVisible = positionsSupported
            findPreference<androidx.preference.Preference>("clear_folder_positions")?.apply {
                isVisible = positionsSupported
                setOnPreferenceClickListener {
                    FolderPositionActions.confirmClear(requireContext())
                    true
                }
            }

            // Handle default sort order preference change
            findPreference<androidx.preference.ListPreference>("default_sort_order")?.setOnPreferenceChangeListener { _, newValue ->
                val sortValue = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("default_sort_order")
                preference?.summary = when (sortValue) {
                    "date_desc" -> getString(R.string.sort_by_date_desc)
                    "date_asc" -> getString(R.string.sort_by_date_asc)
                    "name_asc" -> getString(R.string.sort_by_name_asc)
                    "name_desc" -> getString(R.string.sort_by_name_desc)
                    "size_desc" -> getString(R.string.sort_by_size_desc)
                    "size_asc" -> getString(R.string.sort_by_size_asc)
                    else -> getString(R.string.sort_by_date_desc)
                }
                true
            }

            findPreference<androidx.preference.ListPreference>("default_group_by")?.setOnPreferenceChangeListener { _, newValue ->
                val groupBy = FolderGroupBy.fromPreference(newValue as String)
                val preference = findPreference<androidx.preference.ListPreference>("default_group_by")
                preference?.summary = groupByLabel(groupBy)
                true
            }

            // Handle default view mode preference change
            findPreference<androidx.preference.ListPreference>("default_view_mode")?.setOnPreferenceChangeListener { _, newValue ->
                val viewMode = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("default_view_mode")
                preference?.summary = when (viewMode) {
                    "grid" -> getString(R.string.thumbnail_view)
                    "list" -> getString(R.string.list_view)
                    "detailed" -> getString(R.string.detailed_view)
                    else -> getString(R.string.thumbnail_view)
                }
                true
            }

            // Handle filename max lines preference change
            findPreference<androidx.preference.ListPreference>("filename_max_lines")?.setOnPreferenceChangeListener { _, newValue ->
                val maxLines = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("filename_max_lines")
                preference?.summary = when (maxLines) {
                    "1" -> getString(R.string.filename_max_lines_1)
                    "2" -> getString(R.string.filename_max_lines_2)
                    "3" -> getString(R.string.filename_max_lines_3)
                    "0" -> getString(R.string.filename_max_lines_0)
                    else -> getString(R.string.filename_max_lines_1)
                }
                true
            }

            // Handle zoom max scale preference change
            findPreference<androidx.preference.ListPreference>("zoom_max_scale")?.setOnPreferenceChangeListener { _, newValue ->
                val maxScale = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("zoom_max_scale")
                preference?.summary = when (maxScale) {
                    "2" -> getString(R.string.zoom_scale_2x)
                    "3" -> getString(R.string.zoom_scale_3x)
                    "4" -> getString(R.string.zoom_scale_4x)
                    "5" -> getString(R.string.zoom_scale_5x)
                    "6" -> getString(R.string.zoom_scale_6x)
                    "8" -> getString(R.string.zoom_scale_8x)
                    "10" -> getString(R.string.zoom_scale_10x)
                    else -> getString(R.string.zoom_scale_3x)
                }
                true
            }
        }

        private fun groupByLabel(groupBy: FolderGroupBy): String {
            return when (groupBy) {
                FolderGroupBy.NONE -> getString(R.string.group_none)
                FolderGroupBy.DATE -> getString(R.string.group_date)
                FolderGroupBy.NAME -> getString(R.string.group_name)
                FolderGroupBy.SIZE -> getString(R.string.group_size)
                FolderGroupBy.TYPE -> getString(R.string.group_type)
            }
        }

        private fun setupVideoSettingsListeners() {
            val supported = android.os.Build.VERSION.SDK_INT >= 30
            findPreference<androidx.preference.ListPreference>(PLAYBACK_MODE)?.apply {
                isVisible = supported
                setOnPreferenceChangeListener { _, mode ->
                    when {
                        mode == value -> true
                        mode == PLAYBACK_OFF -> {
                            PlaybackHistoryActions.confirmClear(requireContext(), this)
                            false
                        }
                        playbackMode(requireContext()) == PLAYBACK_OFF -> {
                            PlaybackHistoryActions.enable(viewLifecycleOwner, this, mode as String)
                            false
                        }
                        else -> true
                    }
                }
            }
            findPreference<androidx.preference.Preference>("view_playback_history")?.apply {
                isVisible = supported
                setOnPreferenceClickListener {
                    startActivity(Intent(requireContext(), PlaybackHistoryActivity::class.java))
                    true
                }
            }
            findPreference<androidx.preference.Preference>("clear_playback_history")?.apply {
                isVisible = supported
                setOnPreferenceClickListener {
                    PlaybackHistoryActions.confirmClear(requireContext())
                    true
                }
            }

            // Handle video single tap preference change
            findPreference<androidx.preference.ListPreference>("video_single_tap_action")?.setOnPreferenceChangeListener { _, newValue ->
                val action = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("video_single_tap_action")
                preference?.summary = getVideoActionDisplayName(action)
                true
            }

            // Handle video double tap preference change
            findPreference<androidx.preference.ListPreference>("video_double_tap_action")?.setOnPreferenceChangeListener { _, newValue ->
                val action = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("video_double_tap_action")
                preference?.summary = getVideoActionDisplayName(action)
                true
            }

            // Handle video left side swipe up preference change
            findPreference<androidx.preference.ListPreference>("video_left_swipe_up_action")?.setOnPreferenceChangeListener { _, newValue ->
                val action = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("video_left_swipe_up_action")
                preference?.summary = getVideoActionDisplayName(action)
                true
            }

            // Handle video left side swipe down preference change
            findPreference<androidx.preference.ListPreference>("video_left_swipe_down_action")?.setOnPreferenceChangeListener { _, newValue ->
                val action = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("video_left_swipe_down_action")
                preference?.summary = getVideoActionDisplayName(action)
                true
            }

            // Handle video right side swipe up preference change
            findPreference<androidx.preference.ListPreference>("video_right_swipe_up_action")?.setOnPreferenceChangeListener { _, newValue ->
                val action = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("video_right_swipe_up_action")
                preference?.summary = getVideoActionDisplayName(action)
                true
            }

            // Handle video right side swipe down preference change
            findPreference<androidx.preference.ListPreference>("video_right_swipe_down_action")?.setOnPreferenceChangeListener { _, newValue ->
                val action = newValue as String
                val preference = findPreference<androidx.preference.ListPreference>("video_right_swipe_down_action")
                preference?.summary = getVideoActionDisplayName(action)
                true
            }
        }

        private fun getVideoActionDisplayName(action: String): String {
            return when (action) {
                "play_pause" -> getString(R.string.video_action_play_pause)
                "show_hide_ui" -> getString(R.string.video_action_show_hide_ui)
                "cycle_zoom" -> getString(R.string.video_action_cycle_zoom)
                "zoom_in_out" -> getString(R.string.video_action_zoom_in_out)
                "show_ui" -> getString(R.string.video_action_show_ui)
                "hide_ui" -> getString(R.string.video_action_hide_ui)
                "zoom_in" -> getString(R.string.video_action_zoom_in)
                "zoom_out" -> getString(R.string.video_action_zoom_out)
                "brightness_up" -> getString(R.string.video_action_brightness_up)
                "brightness_down" -> getString(R.string.video_action_brightness_down)
                "volume_up" -> getString(R.string.video_action_volume_up)
                "volume_down" -> getString(R.string.video_action_volume_down)
                else -> action
            }
        }

        private fun updateVideoSettingsSummary() {
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())

            // Update video single tap summary
            val singleTapAction = prefs.getString("video_single_tap_action", "show_hide_ui")
            val singleTapPreference = findPreference<androidx.preference.ListPreference>("video_single_tap_action")
            singleTapPreference?.summary = getVideoActionDisplayName(singleTapAction ?: "show_hide_ui")

            // Update video double tap summary
            val doubleTapAction = prefs.getString("video_double_tap_action", "play_pause")
            val doubleTapPreference = findPreference<androidx.preference.ListPreference>("video_double_tap_action")
            doubleTapPreference?.summary = getVideoActionDisplayName(doubleTapAction ?: "play_pause")

            // Update video left side swipe up summary
            val leftSwipeUpAction = prefs.getString("video_left_swipe_up_action", "show_ui")
            val leftSwipeUpPreference = findPreference<androidx.preference.ListPreference>("video_left_swipe_up_action")
            leftSwipeUpPreference?.summary = getVideoActionDisplayName(leftSwipeUpAction ?: "show_ui")

            // Update video left side swipe down summary
            val leftSwipeDownAction = prefs.getString("video_left_swipe_down_action", "hide_ui")
            val leftSwipeDownPreference = findPreference<androidx.preference.ListPreference>("video_left_swipe_down_action")
            leftSwipeDownPreference?.summary = getVideoActionDisplayName(leftSwipeDownAction ?: "hide_ui")

            // Update video right side swipe up summary
            val rightSwipeUpAction = prefs.getString("video_right_swipe_up_action", "brightness_up")
            val rightSwipeUpPreference = findPreference<androidx.preference.ListPreference>("video_right_swipe_up_action")
            rightSwipeUpPreference?.summary = getVideoActionDisplayName(rightSwipeUpAction ?: "brightness_up")

            // Update video right side swipe down summary
            val rightSwipeDownAction = prefs.getString("video_right_swipe_down_action", "brightness_down")
            val rightSwipeDownPreference = findPreference<androidx.preference.ListPreference>("video_right_swipe_down_action")
            rightSwipeDownPreference?.summary = getVideoActionDisplayName(rightSwipeDownAction ?: "brightness_down")
        }

        private fun setupTrashSettingsListeners() {
            findPreference<androidx.preference.ListPreference>(TrashBinStore.TRASH_RETENTION_DAYS_KEY)?.setOnPreferenceChangeListener { _, newValue ->
                val retentionDays = (newValue as String).toIntOrNull() ?: TrashBinStore.TRASH_RETENTION_DEFAULT_DAYS
                val preference = findPreference<androidx.preference.ListPreference>(TrashBinStore.TRASH_RETENTION_DAYS_KEY)
                preference?.summary = getTrashRetentionSummary(retentionDays)
                true
            }
        }

        private fun setupAdvancedStorageAccessListener() {
            findPreference<androidx.preference.Preference>(StorageAccessPreferences.KEY_ADVANCED_FULL_STORAGE_MODE)
                ?.setOnPreferenceClickListener {
                    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return@setOnPreferenceClickListener true
                    if (!openAdvancedAllFilesSettings()) {
                        showToast(getString(R.string.advanced_full_storage_open_failed))
                    }
                    true
                }
        }

        private fun setupExternalFolderGrantManagementListeners() {
            findPreference<androidx.preference.Preference>(StorageAccessPreferences.KEY_MANAGE_EXTERNAL_FOLDER_GRANTS)
                ?.setOnPreferenceClickListener {
                    showExternalFolderGrantManagementDialog()
                    true
                }

            findPreference<androidx.preference.Preference>(StorageAccessPreferences.KEY_RESET_EXTERNAL_FOLDER_GRANTS)
                ?.setOnPreferenceClickListener {
                    showResetExternalFolderGrantsConfirmation()
                    true
                }
        }

        private fun updateTrashSettingsSummary() {
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
            val retentionDays = prefs.getString(
                TrashBinStore.TRASH_RETENTION_DAYS_KEY,
                TrashBinStore.TRASH_RETENTION_DEFAULT_DAYS.toString()
            )?.toIntOrNull() ?: TrashBinStore.TRASH_RETENTION_DEFAULT_DAYS

            val preference = findPreference<androidx.preference.ListPreference>(TrashBinStore.TRASH_RETENTION_DAYS_KEY)
            preference?.summary = getTrashRetentionSummary(retentionDays)
        }

        private fun updateAdvancedStorageAccessSummary() {
            val preference =
                findPreference<androidx.preference.Preference>(StorageAccessPreferences.KEY_ADVANCED_FULL_STORAGE_MODE)
                    ?: return

            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
                preference.isVisible = false
                return
            }

            val granted = android.os.Environment.isExternalStorageManager()
            preference.summary = if (granted) {
                getString(R.string.advanced_full_storage_mode_summary_enabled)
            } else {
                getString(R.string.advanced_full_storage_mode_summary_permission_missing)
            }
        }

        private fun updateExternalFolderGrantSummary() {
            val preference =
                findPreference<androidx.preference.Preference>(StorageAccessPreferences.KEY_MANAGE_EXTERNAL_FOLDER_GRANTS)
                    ?: return
            val mappingCount = ExternalFolderGrantStore.getAllMappings(requireContext()).size
            val persistedTreeGrantCount = getPersistedTreePermissions().size
            preference.summary = if (mappingCount == 0 && persistedTreeGrantCount == 0) {
                getString(R.string.manage_external_folder_grants_summary_none)
            } else {
                getString(
                    R.string.manage_external_folder_grants_summary_format,
                    mappingCount,
                    persistedTreeGrantCount
                )
            }
        }

        private fun openAdvancedAllFilesSettings(): Boolean {
            return try {
                val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = android.net.Uri.parse("package:${requireContext().packageName}")
                }
                startActivity(intent)
                true
            } catch (_: Exception) {
                try {
                    startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        private fun showExternalFolderGrantManagementDialog() {
            val context = requireContext()
            val mappings = ExternalFolderGrantStore.getAllMappings(context)
            val persistedTreePermissions = getPersistedTreePermissions()
            val dialogView = android.view.LayoutInflater.from(context)
                .inflate(R.layout.dialog_manage_folder_grants, null)
            val summaryTextView =
                dialogView.findViewById<android.widget.TextView>(R.id.manageFolderGrantsSummaryTextView)
            val mappingsTextView =
                dialogView.findViewById<android.widget.TextView>(R.id.manageFolderGrantsMappingsTextView)
            val persistedTextView =
                dialogView.findViewById<android.widget.TextView>(R.id.manageFolderGrantsPersistedTextView)
            summaryTextView.text = getString(
                R.string.manage_external_folder_grants_dialog_summary_format,
                mappings.size,
                persistedTreePermissions.size
            )
            mappingsTextView.text = formatMappingsForDialog(mappings)
            persistedTextView.text = formatPersistedPermissionsForDialog(persistedTreePermissions)

            android.app.AlertDialog.Builder(context)
                .setTitle(R.string.manage_external_folder_grants_dialog_title)
                .setView(dialogView)
                .setPositiveButton(R.string.close, null)
                .showThemed()
        }

        private fun showResetExternalFolderGrantsConfirmation() {
            val baseMessage = getString(R.string.reset_external_folder_grants_confirm_message)
            val shouldWarn = !isExternalFolderAccessPromptEnabled() && !isFullStorageAccessGranted()
            val message = if (shouldWarn) {
                "$baseMessage\n\n${getString(R.string.reset_external_folder_grants_warning_access_disabled)}"
            } else {
                baseMessage
            }
            android.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.reset_external_folder_grants_confirm_title)
                .setMessage(message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok) { _, _ ->
                    resetExternalFolderGrants()
                }
                .showThemed()
        }

        private fun isExternalFolderAccessPromptEnabled(): Boolean {
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
            return prefs.getBoolean(StorageAccessPreferences.KEY_EXTERNAL_FOLDER_ACCESS_PROMPT_ENABLED, true)
        }

        private fun isFullStorageAccessGranted(): Boolean {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
                return true
            }
            return android.os.Environment.isExternalStorageManager()
        }

        private fun resetExternalFolderGrants() {
            val context = requireContext()
            val contentResolver = context.contentResolver
            val persistedTreePermissions = getPersistedTreePermissions()

            var revokedCount = 0
            persistedTreePermissions.forEach { permission ->
                val uri = permission.uri
                try {
                    contentResolver.releasePersistableUriPermission(
                        uri,
                        buildPersistablePermissionFlags(permission)
                    )
                    revokedCount++
                } catch (e: Exception) {
                    android.util.Log.w(
                        "SettingsFragment",
                        "Failed to revoke persisted tree permission: $uri",
                        e
                    )
                }
            }

            val removedMappingsCount = ExternalFolderGrantStore.clearAllMappings(context)
            updateExternalFolderGrantSummary()
            showToast(
                getString(
                    R.string.reset_external_folder_grants_done,
                    removedMappingsCount,
                    revokedCount
                )
            )
        }

        private fun getPersistedTreePermissions(): List<android.content.UriPermission> {
            return requireContext()
                .contentResolver
                .persistedUriPermissions
                .filter { permission ->
                    android.provider.DocumentsContract.isTreeUri(permission.uri)
                }
                .sortedBy { permission ->
                    formatTreeUriForDisplay(permission.uri)
                }
        }

        private fun buildPersistablePermissionFlags(permission: android.content.UriPermission): Int {
            var flags = 0
            if (permission.isReadPermission) {
                flags = flags or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            if (permission.isWritePermission) {
                flags = flags or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            }
            if (flags == 0) {
                flags =
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            }
            return flags
        }

        private fun formatMappingsForDialog(mappings: List<ExternalFolderGrantStore.GrantMapping>): String {
            if (mappings.isEmpty()) {
                return getString(R.string.manage_external_folder_grants_dialog_none)
            }
            val parentLabel = getString(R.string.manage_external_folder_grants_item_parent)
            val treeLabel = getString(R.string.manage_external_folder_grants_item_tree)
            return buildString {
                mappings.forEachIndexed { index, mapping ->
                    if (index > 0) append("\n\n")
                    append(index + 1)
                    append(". ")
                    append(parentLabel)
                    append(": ")
                    append(formatDocumentIdForDisplay(mapping.authority, mapping.parentDocumentId))
                    append('\n')
                    append("   ")
                    append(treeLabel)
                    append(": ")
                    append(mapping.treeUri?.let { formatTreeUriForDisplay(it) } ?: getString(R.string.unknown_value))
                }
            }
        }

        private fun formatPersistedPermissionsForDialog(
            permissions: List<android.content.UriPermission>
        ): String {
            if (permissions.isEmpty()) {
                return getString(R.string.manage_external_folder_grants_dialog_none)
            }
            val folderLabel = getString(R.string.manage_external_folder_grants_item_folder)
            return buildString {
                permissions.forEachIndexed { index, permission ->
                    if (index > 0) append('\n')
                    append(index + 1)
                    append(". ")
                    append(folderLabel)
                    append(": ")
                    append(formatTreeUriForDisplay(permission.uri))
                }
            }
        }

        private fun formatTreeUriForDisplay(treeUri: android.net.Uri): String {
            val authority = treeUri.authority ?: return treeUri.toString()
            val treeDocumentId = try {
                android.provider.DocumentsContract.getTreeDocumentId(treeUri)
            } catch (_: Exception) {
                null
            } ?: return treeUri.toString()
            return formatDocumentIdForDisplay(authority, treeDocumentId)
        }

        private fun formatDocumentIdForDisplay(authority: String, documentId: String): String {
            if (authority == "com.android.externalstorage.documents") {
                val volume = documentId.substringBefore(':', "")
                val relativePath = documentId.substringAfter(':', "").trim('/')

                if (volume.equals("primary", ignoreCase = true)) {
                    val rootLabel = getString(R.string.storage_internal_label)
                    return if (relativePath.isBlank()) rootLabel else "$rootLabel/$relativePath"
                }

                if (volume.isNotBlank()) {
                    val rootLabel = getString(R.string.storage_external_label_format, volume)
                    return if (relativePath.isBlank()) rootLabel else "$rootLabel/$relativePath"
                }
            }
            return "$authority:$documentId"
        }

        private fun getTrashRetentionSummary(retentionDays: Int): String {
            return if (retentionDays <= 0) {
                getString(R.string.trash_retention_days_summary_disabled)
            } else {
                getString(R.string.trash_retention_days_summary_format, retentionDays)
            }
        }

        private fun updateDisplaySummary() {
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())

            // Update default sort order summary
            val sortOrder = prefs.getString("default_sort_order", "date_desc")
            val sortOrderPreference = findPreference<androidx.preference.ListPreference>("default_sort_order")
            sortOrderPreference?.summary = when (sortOrder) {
                "date_desc" -> getString(R.string.sort_by_date_desc)
                "date_asc" -> getString(R.string.sort_by_date_asc)
                "name_asc" -> getString(R.string.sort_by_name_asc)
                "name_desc" -> getString(R.string.sort_by_name_desc)
                "size_desc" -> getString(R.string.sort_by_size_desc)
                "size_asc" -> getString(R.string.sort_by_size_asc)
                else -> getString(R.string.sort_by_date_desc)
            }

            val groupBy = FolderGroupBy.fromPreference(prefs.getString("default_group_by", "date"))
            val groupByPreference = findPreference<androidx.preference.ListPreference>("default_group_by")
            groupByPreference?.summary = groupByLabel(groupBy)

            // Update default view mode summary
            val viewMode = prefs.getString("default_view_mode", "grid")
            val viewModePreference = findPreference<androidx.preference.ListPreference>("default_view_mode")
            viewModePreference?.summary = when (viewMode) {
                "grid" -> getString(R.string.thumbnail_view)
                "list" -> getString(R.string.list_view)
                "detailed" -> getString(R.string.detailed_view)
                else -> getString(R.string.thumbnail_view)
            }

            // Update filename max lines summary
            val maxLines = prefs.getString("filename_max_lines", "1")
            val maxLinesPreference = findPreference<androidx.preference.ListPreference>("filename_max_lines")
            maxLinesPreference?.summary = when (maxLines) {
                "1" -> getString(R.string.filename_max_lines_1)
                "2" -> getString(R.string.filename_max_lines_2)
                "3" -> getString(R.string.filename_max_lines_3)
                "0" -> getString(R.string.filename_max_lines_0)
                else -> getString(R.string.filename_max_lines_1)
            }

            // Update zoom max scale summary
            val zoomMaxScale = prefs.getString("zoom_max_scale", "3")
            val zoomMaxScalePreference = findPreference<androidx.preference.ListPreference>("zoom_max_scale")
            zoomMaxScalePreference?.summary = when (zoomMaxScale) {
                "2" -> getString(R.string.zoom_scale_2x)
                "3" -> getString(R.string.zoom_scale_3x)
                "4" -> getString(R.string.zoom_scale_4x)
                "5" -> getString(R.string.zoom_scale_5x)
                "6" -> getString(R.string.zoom_scale_6x)
                "8" -> getString(R.string.zoom_scale_8x)
                "10" -> getString(R.string.zoom_scale_10x)
                else -> getString(R.string.zoom_scale_3x)
            }
        }

        private fun showCustomizeActionBarDialog() {
            val ctx = requireContext()
            val inflater = android.view.LayoutInflater.from(ctx)
            val container = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(24, 24, 24, 0)
            }

            // Preferences for order/visibility
            val prefs = ctx.getSharedPreferences(ActionBarPreferences.PREFS_NAME, android.content.Context.MODE_PRIVATE)

            data class Item(val key: String, val label: String)
            val labelMap = mapOf(
                "delete" to getString(R.string.delete),
                //"share" to getString(R.string.share),
                //"edit" to getString(R.string.edit),
                "rename" to getString(R.string.rename),
                ActionBarPreferences.ACTION_FAVORITE to getString(R.string.favorites_title),
                "rotate_screen" to getString(R.string.rotate_screen),
                "properties" to getString(R.string.properties),
                ActionBarPreferences.ACTION_SCAN_QR to getString(R.string.scan_qr_code),
                //"rotate_photo" to getString(R.string.rotate),
                //"copy" to getString(R.string.copy),
                //"move" to getString(R.string.move),
                "reload_video" to getString(R.string.reload_video),
            )

            val iconMap = mapOf(
                "delete" to R.drawable.ic_delete,
                //"share" to R.drawable.ic_share,
                //"edit" to R.drawable.ic_edit,
                "rename" to R.drawable.ic_rename,
                ActionBarPreferences.ACTION_FAVORITE to R.drawable.ic_star_border,
                "rotate_screen" to R.drawable.ic_rotate_right,
                "properties" to R.drawable.ic_info,
                ActionBarPreferences.ACTION_SCAN_QR to R.drawable.ic_qr_code,
                //"rotate_photo" to R.drawable.ic_rotate_right,
                //"copy" to R.drawable.ic_copy,
                //"move" to R.drawable.ic_move,
                "reload_video" to R.drawable.ic_refresh,
            )

            // Load stored preferences and filter out items not in labelMap
            val order = ActionBarPreferences.resolveOrder(
                prefs.getString(ActionBarPreferences.KEY_ORDER, null),
                labelMap.keys
            ).toMutableList()
            // Existing visible set stays filtered to supported keys.
            val visibleSet = ActionBarPreferences.visible(prefs.getString(ActionBarPreferences.KEY_VISIBLE, null))
                .filterTo(mutableSetOf()) { it in labelMap }

            val items = order.map { Item(it, labelMap[it] ?: it) }.toMutableList()

            // RecyclerView with drag handle
            val recyclerView = androidx.recyclerview.widget.RecyclerView(ctx)
            recyclerView.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(ctx)

            lateinit var touchHelper: androidx.recyclerview.widget.ItemTouchHelper
            class ActionAdapter : androidx.recyclerview.widget.RecyclerView.Adapter<ActionAdapter.VH>() {
                inner class VH(view: android.view.View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view) {
                    val check: android.widget.CheckBox = view.findViewById(R.id.checkbox)
                    val handle: android.widget.ImageView = view.findViewById(R.id.dragHandle)
                    val icon: android.widget.ImageView = view.findViewById(R.id.actionIcon)
                }
                override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
                    val v = inflater.inflate(R.layout.item_action_bar_option, parent, false)
                    return VH(v)
                }
                override fun getItemCount() = items.size
                override fun onBindViewHolder(holder: VH, position: Int) {
                    val item = items[position]
                    holder.check.text = item.label
                    holder.check.setOnCheckedChangeListener(null)
                    holder.check.isChecked = visibleSet.contains(item.key)
                    holder.check.setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) visibleSet.add(item.key) else visibleSet.remove(item.key)
                    }
                    // Set action icon
                    iconMap[item.key]?.let { iconRes ->
                        holder.icon.setImageResource(iconRes)
                    }
                    holder.handle.setOnTouchListener { _, event ->
                        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
                        false
                    }
                }
                fun moveItem(from: Int, to: Int) {
                    if (from == to) return
                    val it = items.removeAt(from)
                    items.add(to, it)
                    notifyItemMoved(from, to)
                }
            }

            val adapter = ActionAdapter()
            recyclerView.adapter = adapter

            val callback = object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
                androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN, 0
            ) {
                override fun onMove(rv: androidx.recyclerview.widget.RecyclerView, vh: androidx.recyclerview.widget.RecyclerView.ViewHolder, target: androidx.recyclerview.widget.RecyclerView.ViewHolder): Boolean {
                    adapter.moveItem(vh.adapterPosition, target.adapterPosition)
                    return true
                }
                override fun onSwiped(viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder, direction: Int) {}
                override fun isLongPressDragEnabled(): Boolean = false
            }
            val ith = androidx.recyclerview.widget.ItemTouchHelper(callback)
            touchHelper = ith
            ith.attachToRecyclerView(recyclerView)

            container.addView(recyclerView, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                0, 1f
            ))

            // Bottom controls
            val controls = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                setPadding(0, 16, 0, 0)
                gravity = android.view.Gravity.END
            }
            val cancelBtn = android.widget.Button(ctx).apply { text = getString(R.string.cancel) }
            val saveBtn = android.widget.Button(ctx).apply { text = getString(R.string.done) }
            controls.addView(cancelBtn)
            controls.addView(saveBtn)
            container.addView(controls)

            val dialog = android.app.AlertDialog.Builder(ctx)
                .setTitle(R.string.customize_action_bar)
                .setView(container)
                .create()

            cancelBtn.setOnClickListener { dialog.dismiss() }
            saveBtn.setOnClickListener {
                val newOrder = items.map { it.key }
                val newVisible = visibleSet.toList()
                prefs.edit()
                    .putString(ActionBarPreferences.KEY_ORDER, newOrder.joinToString(","))
                    .putString(ActionBarPreferences.KEY_VISIBLE, newVisible.joinToString(","))
                    .apply()
                dialog.dismiss()
            }

            dialog.show()
            ThemeHelper.applyRuntimeCustomColors(dialog)
        }

        private fun exportSettings() {
            try {
                val defaultFilename = settingsHelper.generateDefaultFilename()
                exportFileLauncher.launch(defaultFilename)
            } catch (e: Exception) {
                android.util.Log.e("SettingsFragment", "Failed to launch export file picker", e)
                showToast(getString(R.string.export_failed))
            }
        }

        private fun importSettings() {
            try {
                importFileLauncher.launch(arrayOf("application/json", "*/*"))
            } catch (e: Exception) {
                android.util.Log.e("SettingsFragment", "Failed to launch import file picker", e)
                showToast(getString(R.string.import_failed))
            }
        }

        private fun exportToUri(uri: android.net.Uri) {
            try {
                requireContext().contentResolver.openOutputStream(uri)?.use { outputStream ->
                    val success = settingsHelper.exportSettings(outputStream)
                    if (success) {
                        showToast(getString(R.string.export_success))
                    } else {
                        showToast(getString(R.string.export_failed))
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("SettingsFragment", "Failed to export settings", e)
                showToast(getString(R.string.export_failed))
            }
        }

        private fun importFromUri(uri: android.net.Uri) {
            try {
                requireContext().contentResolver.openInputStream(uri)?.use { inputStream ->
                    val (importedCount, skippedCount) = settingsHelper.importSettings(inputStream)

                    // Show result message
                    val message = if (skippedCount > 0) {
                        getString(R.string.settings_imported_count, importedCount, skippedCount)
                    } else {
                        getString(R.string.import_success)
                    }
                    showToast(message)

                    // Refresh UI to show updated settings
                    updateLanguageSummary()
                    updateThemeSummary()
                    updateRenameSummary()
                    updateDisplaySummary()
                    updateVideoSettingsSummary()
                    updateTrashSettingsSummary()
                    updateAdvancedStorageAccessSummary()
                    updateExternalFolderGrantSummary()

                    // Recreate activity to apply theme changes if any
                    activity?.recreate()
                }
            } catch (e: IllegalArgumentException) {
                android.util.Log.e("SettingsFragment", "Invalid settings file", e)
                showToast(getString(R.string.invalid_settings_file))
            } catch (e: Exception) {
                android.util.Log.e("SettingsFragment", "Failed to import settings", e)
                showToast(getString(R.string.import_failed))
            }
        }

        private fun showToast(message: String) {
            android.widget.Toast.makeText(requireContext(), message, android.widget.Toast.LENGTH_LONG).show()
        }

        private fun android.app.AlertDialog.Builder.showThemed(): android.app.AlertDialog {
            val dialog = create()
            dialog.show()
            ThemeHelper.applyRuntimeCustomColors(dialog)
            return dialog
        }

        private companion object {
            private const val PREFERENCE_DIALOG_FRAGMENT_TAG = "androidx.preference.PreferenceFragment.DIALOG"
        }
    }
}
