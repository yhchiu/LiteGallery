package org.iurl.litegallery

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import androidx.core.graphics.PathParser

/** A 48dp target. The grid shares the two small glyphs instead of inflating a drawable stack per cell. */
class FavoriteOptionsView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private companion object {
        fun ink(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val backgroundInk = ink(0x80000000.toInt())
        val pressedInk = ink(0xD0000000.toInt())
        val dots = ink(Color.WHITE)
        val blue = ink(0xFF1455AD.toInt())
        val ring = ink(Color.WHITE).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
        }
        val gold = ink(0xFFFFD54F.toInt())
        val star = PathParser.createPathFromPathData(
            "M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 " +
                "9.19,8.63 2,9.24l5.46,4.73L5.82,21z"
        )
    }

    // Reuse the same touch target. No extra view or drawable on an unselected grid.
    internal var checked: Boolean? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun performClick(): Boolean {
        if (checked != null) return (parent as? View)?.performClick() == true
        return super.performClick()
    }

    override fun getAccessibilityClassName(): CharSequence =
        if (checked == null) Button::class.java.name else android.widget.CheckBox::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val row = tag as? MediaItemSkeleton ?: return
        val selected = checked
        if (selected == null) {
            info.contentDescription = "$contentDescription · ${row.name}"
        } else {
            info.isCheckable = true
            info.isChecked = selected
            info.contentDescription = context.getString(
                if (selected) R.string.media_deselect_item else R.string.media_select_item, row.name
            )
        }
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val scale = minOf(width, height) / 48f
        val save = canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        canvas.drawCircle(0f, 0f, if (isFocused) 17f else 14f, if (isPressed || isFocused) pressedInk else backgroundInk)
        if (checked != null) {
            if (checked == true) {
                canvas.drawCircle(0f, 0f, 11f, blue)
                canvas.drawLine(-5f, 0f, -1f, 4f, ring)
                canvas.drawLine(-1f, 4f, 6f, -4f, ring)
            }
            canvas.drawCircle(0f, 0f, 11f, ring)
        } else if (isActivated) {
            canvas.translate(-12f, -12f)
            canvas.drawPath(star, gold)
        } else {
            canvas.drawCircle(0f, -6f, 2f, dots)
            canvas.drawCircle(0f, 0f, 2f, dots)
            canvas.drawCircle(0f, 6f, 2f, dots)
        }
        canvas.restoreToCount(save)
    }
}
