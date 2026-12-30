package org.iurl.litegallery

import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import org.iurl.litegallery.ViewerGestureController.Mode

/** Keep Android's tap and pinch detectors in sync, including pointer changes and cancellation. */
internal class ViewerTouchHandler(
    private val view: View,
    scaleListener: ScaleGestureDetector.OnScaleGestureListener,
    tapListener: GestureDetector.OnGestureListener,
    private val pan: Pan,
    private val vertical: Vertical? = null,
    private val endVertical: (() -> Unit)? = null
) {
    fun interface Pan { operator fun invoke(dx: Float, dy: Float) }
    fun interface Vertical { operator fun invoke(startX: Float, dy: Float, first: Boolean) }

    private val gestures = ViewerGestureController(
        ViewConfiguration.get(view.context).scaledTouchSlop, vertical != null
    )
    private val scale = ScaleGestureDetector(view.context, scaleListener)
    private val taps = GestureDetector(view.context, tapListener)

    fun handle(event: MotionEvent, zoomed: Boolean): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            gestures.down(event.x, event.y)
            if (zoomed) view.parent?.requestDisallowInterceptTouchEvent(true)
        }
        scale.onTouchEvent(event)
        taps.onTouchEvent(event)
        if ((event.pointerCount > 1 || scale.isInProgress) && gestures.mode != Mode.SCALE) {
            // Block ViewPager2 before Android's scale threshold has been crossed.
            view.parent?.requestDisallowInterceptTouchEvent(true)
            if (gestures.mode == Mode.VERTICAL) endVertical?.invoke()
            gestures.scale()
        }
        when (action) {
            MotionEvent.ACTION_MOVE -> {
                val first = gestures.mode == Mode.PENDING
                when (gestures.move(event.x, event.y, zoomed)) {
                    Mode.PAN -> pan(gestures.dx, gestures.dy)
                    Mode.VERTICAL -> {
                        if (first) view.parent?.requestDisallowInterceptTouchEvent(true)
                        vertical?.invoke(gestures.startX, gestures.dy, first)
                    }
                    else -> Unit
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (gestures.mode == Mode.VERTICAL) endVertical?.invoke()
                gestures.end()
                view.parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
}
