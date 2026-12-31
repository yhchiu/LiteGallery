package org.iurl.litegallery

import android.app.AlertDialog
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.chip.Chip
import org.iurl.litegallery.databinding.SearchFilterChipsBinding
import org.iurl.litegallery.theme.CustomThemeApplier
import java.text.DateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

object SearchFilterUi {
    private const val KB = 1024L
    private const val MB = 1024L * 1024L
    private const val GB = 1024L * 1024L * 1024L

    private val RANGE_LT_1_MB = 1L until MB
    private val RANGE_1_TO_10_MB = MB until (10L * MB)
    private val RANGE_10_TO_100_MB = (10L * MB) until (100L * MB)
    private val RANGE_GT_100_MB = (100L * MB)..Long.MAX_VALUE

    // The stub forwards later visibility changes to the inflated button.
    internal fun bindClearButton(stub: ViewStub, clear: () -> Unit) {
        stub.setOnInflateListener { _, button ->
            CustomThemeApplier.applyInflatedView(button)
            button.setOnClickListener { clear() }
        }
    }

    internal fun inflateChips(
        activity: AppCompatActivity,
        stub: ViewStub,
        current: () -> SearchFilterState,
        change: (SearchFilterState) -> Unit,
        clear: () -> Unit
    ): SearchFilterChipsBinding {
        val chips = SearchFilterChipsBinding.bind(stub.inflate())
        CustomThemeApplier.applyInflatedView(chips.root)
        chips.searchTypeChip.setOnClickListener {
            val filters = current()
            val next = when (filters.typeFilter) {
                MediaTypeFilter.ALL -> MediaTypeFilter.IMAGES
                MediaTypeFilter.IMAGES -> MediaTypeFilter.VIDEOS
                MediaTypeFilter.VIDEOS -> MediaTypeFilter.ALL
            }
            change(filters.withType(next))
        }
        chips.searchDateChip.setOnClickListener {
            showDateRangeDialog(activity, current().dateRange, current().dateZoneId) { range ->
                change(current().copy(dateRange = range, dateZoneId = range?.let { ZoneId.systemDefault().id }))
            }
        }
        chips.searchSizeChip.setOnClickListener {
            showSizeRangeDialog(activity, current().sizeRangeBytes) { range ->
                change(current().copy(sizeRangeBytes = range))
            }
        }
        chips.searchClearChip.setOnClickListener { clear() }
        return chips
    }

    internal fun updateChips(chips: SearchFilterChipsBinding, state: SearchFilterState, canClear: Boolean) {
        val context = chips.root.context
        chips.searchTypeChip.setText(when (state.typeFilter) {
            MediaTypeFilter.ALL -> R.string.search_chip_type_all
            MediaTypeFilter.IMAGES -> R.string.search_chip_type_images
            MediaTypeFilter.VIDEOS -> R.string.search_chip_type_videos
        })
        chips.searchDateChip.text = formatDateRange(context, state.dateRange, state.dateZoneId)
        chips.searchSizeChip.text = formatSizeRange(context, state.sizeRangeBytes)
        chips.searchClearChip.visibility = if (canClear) View.VISIBLE else View.GONE
    }

    /** Inflate extra controls only when the search bar is expanded. */
    fun insertChip(before: View, onClick: () -> Unit): Chip {
        val row = before.parent as ViewGroup
        val chip = LayoutInflater.from(before.context).inflate(R.layout.item_search_chip, row, false) as Chip
        CustomThemeApplier.applyInflatedView(chip)
        row.addView(chip, row.indexOfChild(before))
        chip.setOnClickListener { onClick() }
        return chip
    }

    fun moreLabel(context: Context, details: SearchDetails): String =
        if (details.count == 0) context.getString(R.string.search_more)
        else context.getString(R.string.search_more_count, details.count)

    fun showDetails(
        activity: AppCompatActivity,
        current: SearchDetails,
        folders: List<MediaFolder>? = null,
        metadataAvailable: Boolean = true,
        onApply: (SearchDetails) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (20 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset / 2, inset, 0)
        }
        fun label(title: Int) = TextView(activity).apply {
            setText(title)
            setPadding(0, (10 * resources.displayMetrics.density).toInt(), 0, 0)
            container.addView(this)
        }
        fun choices(title: Int, values: List<String>, selected: Int): Spinner {
            val caption = label(title)
            return Spinner(activity).apply {
                id = View.generateViewId()
                caption.labelFor = id
                adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, values).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                setSelection(selected.coerceAtLeast(0))
                minimumHeight = (48 * resources.displayMetrics.density).toInt()
                container.addView(this)
            }
        }
        // Preserve a detached or inaccessible scope when editing another filter.
        val paths = folders?.map { it.path }.orEmpty()
        val unavailable = current.folderPath != null && current.folderPath !in paths
        val folder = if (paths.isNotEmpty() || (folders != null && unavailable)) {
            val labels = listOf(activity.getString(R.string.search_all_folders)) + paths
            choices(R.string.search_folder_scope,
                if (unavailable) labels + activity.getString(R.string.saved_search_folder_missing) else labels,
                if (unavailable) labels.size else paths.indexOf(current.folderPath) + 1)
        } else null
        val caption = label(R.string.search_extension)
        val extension = EditText(activity).apply {
            id = View.generateViewId()
            caption.labelFor = id
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setHint(R.string.search_extension_hint)
            setText(current.extension)
            container.addView(this)
        }
        val megapixels = listOf(0, 2, 8, 12, 24, 48)
        val lengths = listOf(R.string.search_any, R.string.search_video_short,
            R.string.search_video_medium, R.string.search_video_long)
        val directions = listOf(R.string.search_any, R.string.search_landscape,
            R.string.search_portrait, R.string.search_square)
        val length = if (metadataAvailable) choices(R.string.search_video_length,
            lengths.map { activity.getString(it) }, current.length.ordinal) else null
        val pixels = if (metadataAvailable) choices(R.string.search_min_resolution,
            megapixels.map { if (it == 0) activity.getString(R.string.search_any) else "$it MP" },
            megapixels.indexOf(current.minimumMegapixels)) else null
        val orientation = if (metadataAvailable) choices(R.string.search_orientation,
            directions.map { activity.getString(it) }, current.orientation.ordinal) else null
        if (!metadataAvailable) label(R.string.search_unverified)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.search_more)
            .setView(ScrollView(activity).apply { addView(container) })
            .setPositiveButton(R.string.ok, null)
            .setNeutralButton(R.string.search_clear_filters) { _, _ -> onApply(SearchDetails()) }
            .setNegativeButton(R.string.cancel, null)
            .showThemed()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val ext = extension.text.toString().trim().removePrefix(".")
            if (!ext.all { it.isLetterOrDigit() }) {
                extension.error = activity.getString(R.string.search_bad_extension)
                return@setOnClickListener
            }
            onApply(SearchDetails(
                folderPath = when (val position = folder?.selectedItemPosition) {
                    null -> current.folderPath
                    0 -> null
                    else -> paths.getOrNull(position - 1) ?: current.folderPath
                },
                extension = ext,
                length = VideoLength.entries[length?.selectedItemPosition ?: 0],
                minimumMegapixels = megapixels[pixels?.selectedItemPosition ?: 0],
                orientation = MediaOrientation.entries[orientation?.selectedItemPosition ?: 0]
            ))
            dialog.dismiss()
        }
    }

    fun formatDateRange(context: Context, range: TimeRange?, zoneId: String? = null): String {
        if (range == null) return context.getString(R.string.search_chip_date_any)
        val formatter = DateFormat.getDateInstance(DateFormat.SHORT)
        if (zoneId != null) formatter.timeZone = java.util.TimeZone.getTimeZone(zoneId)
        val start = formatter.format(Date(range.startMsInclusive))
        val end = formatter.format(Date(range.endMsExclusive - 1L))
        return context.getString(R.string.search_chip_date_format, start, end)
    }

    fun formatSizeRange(context: Context, range: LongRange?): String {
        return when (range) {
            null -> context.getString(R.string.search_chip_size_any)
            RANGE_LT_1_MB -> context.getString(R.string.search_chip_size_lt_1mb)
            RANGE_1_TO_10_MB -> context.getString(R.string.search_chip_size_1_10mb)
            RANGE_10_TO_100_MB -> context.getString(R.string.search_chip_size_10_100mb)
            RANGE_GT_100_MB -> context.getString(R.string.search_chip_size_gt_100mb)
            else -> {
                val min = FormatterCompat.formatShortFileSize(context, range.first)
                val max = FormatterCompat.formatShortFileSize(context, range.last)
                "$min - $max"
            }
        }
    }

    fun showDateRangeDialog(
        activity: AppCompatActivity,
        currentRange: TimeRange?,
        currentZoneId: String?,
        onRangeSelected: (TimeRange?) -> Unit
    ) {
        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now(zoneId)
        val quickRanges = listOf(
            null,
            SearchDateRangeConverter.localDateRangeToTimeRange(today, today, zoneId),
            SearchDateRangeConverter.localDateRangeToTimeRange(today.minusDays(6L), today, zoneId),
            SearchDateRangeConverter.localDateRangeToTimeRange(today.minusDays(29L), today, zoneId),
            SearchDateRangeConverter.localDateRangeToTimeRange(LocalDate.of(today.year, 1, 1), today, zoneId),
            SearchDateRangeConverter.localDateRangeToTimeRange(
                LocalDate.of(today.year - 1, 1, 1),
                LocalDate.of(today.year - 1, 12, 31),
                zoneId
            )
        )
        val labels = arrayOf(
            activity.getString(R.string.search_chip_date_any),
            activity.getString(R.string.search_date_today),
            activity.getString(R.string.search_date_last_7_days),
            activity.getString(R.string.search_date_last_30_days),
            activity.getString(R.string.search_date_this_year),
            activity.getString(R.string.search_date_last_year),
            activity.getString(R.string.search_date_custom)
        )
        val checked = quickRanges.indexOf(currentRange).takeIf { it >= 0 } ?: labels.lastIndex

        AlertDialog.Builder(activity)
            .setTitle(R.string.search_date_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                if (which < quickRanges.size) {
                    onRangeSelected(quickRanges[which])
                    dialog.dismiss()
                } else {
                    dialog.dismiss()
                    showCustomDateRangePicker(activity, currentRange, currentZoneId, onRangeSelected)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showThemed()
    }

    fun showSizeRangeDialog(
        activity: AppCompatActivity,
        currentRange: LongRange?,
        onRangeSelected: (LongRange?) -> Unit
    ) {
        val labels = arrayOf(
            activity.getString(R.string.search_chip_size_any),
            activity.getString(R.string.search_chip_size_lt_1mb),
            activity.getString(R.string.search_chip_size_1_10mb),
            activity.getString(R.string.search_chip_size_10_100mb),
            activity.getString(R.string.search_chip_size_gt_100mb),
            activity.getString(R.string.search_chip_size_custom)
        )
        val checked = when (currentRange) {
            null -> 0
            RANGE_LT_1_MB -> 1
            RANGE_1_TO_10_MB -> 2
            RANGE_10_TO_100_MB -> 3
            RANGE_GT_100_MB -> 4
            else -> 5
        }

        AlertDialog.Builder(activity)
            .setTitle(R.string.search_size_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                when (which) {
                    0 -> {
                        onRangeSelected(null)
                        dialog.dismiss()
                    }
                    1 -> {
                        onRangeSelected(RANGE_LT_1_MB)
                        dialog.dismiss()
                    }
                    2 -> {
                        onRangeSelected(RANGE_1_TO_10_MB)
                        dialog.dismiss()
                    }
                    3 -> {
                        onRangeSelected(RANGE_10_TO_100_MB)
                        dialog.dismiss()
                    }
                    4 -> {
                        onRangeSelected(RANGE_GT_100_MB)
                        dialog.dismiss()
                    }
                    5 -> {
                        dialog.dismiss()
                        showCustomSizeDialog(activity, onRangeSelected)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showThemed()
    }

    private fun showCustomDateRangePicker(
        activity: AppCompatActivity,
        currentRange: TimeRange?,
        currentZoneId: String?,
        onRangeSelected: (TimeRange?) -> Unit
    ) {
        val zoneId = ZoneId.systemDefault()
        val startEditText = EditText(activity).apply {
            hint = activity.getString(R.string.search_date_format_hint)
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            installDateSlashFormatter()
        }
        val endEditText = EditText(activity).apply {
            hint = activity.getString(R.string.search_date_format_hint)
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            installDateSlashFormatter()
        }

        currentRange?.let { range ->
            val displayZone = currentZoneId?.let(ZoneId::of) ?: zoneId
            startEditText.setText(SearchDateRangeConverter.localMsToInputDateText(range.startMsInclusive, displayZone))
            endEditText.setText(SearchDateRangeConverter.localMsToInputDateText(range.endMsExclusive - 1L, displayZone))
        }

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            addView(dateInputLabel(activity, R.string.search_date_start_label), matchWidthParams())
            addView(startEditText, matchWidthParams())
            addView(dateInputLabel(activity, R.string.search_date_end_label), dateLabelWithTopMargin(activity))
            addView(endEditText, matchWidthParams())
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.search_date_title)
            .setView(content)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            ThemeHelper.applyRuntimeCustomColors(dialog)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val range = SearchDateRangeConverter.inputTextToTimeRangeOrNull(
                    startEditText.text?.toString(),
                    endEditText.text?.toString(),
                    zoneId
                )
                if (range == null) {
                    Toast.makeText(activity, R.string.search_date_invalid, Toast.LENGTH_SHORT).show()
                } else {
                    onRangeSelected(range)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun showCustomSizeDialog(
        activity: AppCompatActivity,
        onRangeSelected: (LongRange?) -> Unit
    ) {
        val minEditText = EditText(activity).apply {
            hint = activity.getString(R.string.search_size_min)
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val maxEditText = EditText(activity).apply {
            hint = activity.getString(R.string.search_size_max)
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val unitSpinner = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                arrayOf("KB", "MB", "GB")
            )
            setSelection(1)
        }

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            addView(minEditText, matchWidthParams())
            addView(maxEditText, matchWidthParams())
            addView(unitSpinner, matchWidthParams())
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.search_size_custom_title)
            .setView(content)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            ThemeHelper.applyRuntimeCustomColors(dialog)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val multiplier = when (unitSpinner.selectedItemPosition) {
                    0 -> KB
                    1 -> MB
                    else -> GB
                }
                val range = parseCustomRange(minEditText.text?.toString(), maxEditText.text?.toString(), multiplier)
                if (range == null) {
                    Toast.makeText(activity, R.string.search_size_invalid, Toast.LENGTH_SHORT).show()
                } else {
                    onRangeSelected(range)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun parseCustomRange(minText: String?, maxText: String?, multiplier: Long): LongRange? {
        val minValue = minText?.trim()?.toLongOrNull() ?: return null
        val maxValue = maxText?.trim()?.toLongOrNull() ?: return null
        if (minValue < 0L || maxValue < 0L || maxValue < minValue) return null
        if (minValue > Long.MAX_VALUE / multiplier || maxValue > Long.MAX_VALUE / multiplier) return null
        val minBytes = minValue * multiplier
        val maxBytes = maxValue * multiplier
        if (maxBytes < minBytes) return null
        return minBytes..maxBytes
    }

    private fun matchWidthParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    private fun dateLabelWithTopMargin(context: Context): LinearLayout.LayoutParams =
        matchWidthParams().apply {
            topMargin = (12 * context.resources.displayMetrics.density).toInt()
        }

    private fun dateInputLabel(context: Context, labelResId: Int): TextView =
        TextView(context).apply {
            text = context.getString(labelResId)
        }

    private fun EditText.installDateSlashFormatter() {
        addTextChangedListener(object : TextWatcher {
            private var formatting = false
            private var deletingTrailingSeparator = false

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                val previous = s?.toString().orEmpty()
                deletingTrailingSeparator = count > after &&
                    count == 1 &&
                    after == 0 &&
                    start == previous.length - 1 &&
                    previous.getOrNull(start) == '/'
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (formatting) return
                val currentText = s?.toString().orEmpty()
                val formatted = if (deletingTrailingSeparator) {
                    SearchDateRangeConverter.formatInputDateDigits(currentText.filter(Char::isDigit).dropLast(1))
                } else {
                    SearchDateRangeConverter.formatInputDateDigits(currentText)
                }
                if (s?.toString() == formatted) return

                formatting = true
                setText(formatted)
                setSelection(formatted.length)
                formatting = false
            }
        })
    }

    private fun AlertDialog.Builder.showThemed(): AlertDialog {
        val dialog = create()
        dialog.show()
        ThemeHelper.applyRuntimeCustomColors(dialog)
        return dialog
    }

    private object FormatterCompat {
        fun formatShortFileSize(context: Context, bytes: Long): String =
            android.text.format.Formatter.formatShortFileSize(context, bytes)
    }
}
