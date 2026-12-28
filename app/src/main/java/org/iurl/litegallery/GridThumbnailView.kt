package org.iurl.litegallery

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.roundToInt

/** The grid uses the same circular radius on all corners in every theme pack. */
class GridThumbnailView(context: Context, attrs: AttributeSet? = null) : AppCompatImageView(context, attrs) {
    private val radius: Float

    init {
        val shape = context.obtainStyledAttributes(
            null, CORNER_SIZE, com.google.android.material.R.attr.shapeAppearanceMediumComponent, 0
        )
        radius = try {
            shape.getDimension(0, 0f)
        } finally {
            shape.recycle()
        }
        // Clip the view itself, including the placeholder, without a separate mask layer per cell.
        if (radius > 0f) {
            outlineProvider = roundedOutline
            clipToOutline = true
        }
    }

    internal fun setSelectionStroke(color: Int?, width: Float) {
        if (color == null) {
            if (foreground != null) foreground = null
            return
        }
        foreground = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = radius
            setStroke(width.roundToInt(), color)
        }
    }

    private companion object {
        val CORNER_SIZE = intArrayOf(com.google.android.material.R.attr.cornerSize)
        val roundedOutline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, (view as GridThumbnailView).radius)
            }
        }
    }
}
