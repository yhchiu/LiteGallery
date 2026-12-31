package org.iurl.litegallery

import android.app.AlertDialog
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** Both categories produce ordinary, saveable local search filters. */
internal object MediaCategories {
    fun minimum(value: Long, unit: Long = 1024L * 1024): LongRange? {
        if (unit <= 0L || value <= 0L || value > Long.MAX_VALUE / unit) return null
        return (value * unit)..Long.MAX_VALUE
    }

    fun largeFiles(owner: AppCompatActivity, apply: (LongRange) -> Unit) {
        val input = EditText(owner).apply {
            setHint(R.string.large_files_custom)
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
        }
        val panel = panel(owner)
        val dialog = AlertDialog.Builder(owner)
            .setTitle(R.string.large_files)
            .setMessage(R.string.large_files_help)
            .setView(ScrollView(owner).apply { addView(panel) })
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        for (value in listOf(100L, 1024L)) {
            val range = checkNotNull(minimum(value))
            panel.addView(Button(owner).apply {
                text = SearchFilterUi.formatSizeRange(owner, range)
                setOnClickListener {
                    dialog.dismiss()
                    apply(range)
                }
            })
        }
        panel.addView(input)
        dialog.show()
        ThemeHelper.applyRuntimeCustomColors(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val range = input.text.toString().toLongOrNull()?.let { minimum(it) }
            if (range == null) input.error = owner.getString(R.string.search_size_invalid)
            else {
                dialog.dismiss()
                apply(range)
            }
        }
    }

    fun range(month: YearMonth, zone: ZoneId): TimeRange =
        checkNotNull(SearchDateRangeConverter.localDateRangeToTimeRange(month.atDay(1), month.atEndOfMonth(), zone))

    // A whole calendar month uses day sections, including when reopened in another time zone.
    fun monthZone(filters: SearchFilterState): ZoneId? {
        val current = filters.dateRange ?: return null
        val zone = ZoneId.of(filters.dateZoneId ?: return null)
        val month = YearMonth.from(Instant.ofEpochMilli(current.startMsInclusive).atZone(zone))
        return zone.takeIf { current == range(month, zone) }
    }

    fun month(
        owner: AppCompatActivity, current: TimeRange? = null, currentZone: String? = null, apply: (TimeRange) -> Unit
    ) {
        val initial = current?.let {
            YearMonth.from(Instant.ofEpochMilli(it.startMsInclusive).atZone(
                currentZone?.let(ZoneId::of) ?: ZoneId.systemDefault()))
        } ?: YearMonth.now()
        fun picker(label: Int, min: Int, max: Int, chosen: Int) = NumberPicker(owner).apply {
            contentDescription = owner.getString(label)
            minValue = min
            maxValue = max
            value = chosen.coerceIn(min, max)
            wrapSelectorWheel = false
        }
        val year = picker(R.string.modified_year, 1970, 9999, initial.year)
        val month = picker(R.string.modified_month_number, 1, 12, initial.monthValue)
        val panel = panel(owner)
        fun row() = LinearLayout(owner).also { panel.addView(it) }
        fun weight() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        fun selected(): YearMonth {
            panel.clearFocus()
            return YearMonth.of(year.value, month.value)
        }
        fun step(text: Int, increment: Long) = Button(owner).apply {
            setText(text)
            setOnClickListener {
                val next = selected().plusMonths(increment)
                if (next.year in year.minValue..year.maxValue) {
                    year.value = next.year
                    month.value = next.monthValue
                }
            }
        }
        row().apply {
            // Translations can wrap on just one side. Baseline alignment clips the taller button.
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
            addView(step(R.string.modified_previous, -1), weight())
            addView(step(R.string.modified_next, 1), weight())
        }
        row().apply {
            gravity = Gravity.CENTER
            addView(year, weight())
            addView(month, weight())
        }
        val dialog = AlertDialog.Builder(owner)
            .setTitle(R.string.modified_timeline)
            .setView(ScrollView(owner).apply { addView(panel) })
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ -> apply(range(selected(), ZoneId.systemDefault())) }
            .show()
        ThemeHelper.applyRuntimeCustomColors(dialog)
    }

    private fun panel(owner: AppCompatActivity) = LinearLayout(owner).apply {
        orientation = LinearLayout.VERTICAL
        val padding = (20 * resources.displayMetrics.density).toInt()
        setPadding(padding, 0, padding, 0)
    }
}
