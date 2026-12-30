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
        val gold = ink(0xFFFFD54F.toInt())
        val star = PathParser.createPathFromPathData(
            "M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 " +
                "9.19,8.63 2,9.24l5.46,4.73L5.82,21z"
        )
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val row = tag as? MediaItemSkeleton ?: return
        info.contentDescription = "$contentDescription · ${row.name}"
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
        if (isActivated) {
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
