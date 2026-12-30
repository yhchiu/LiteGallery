package org.iurl.litegallery

import kotlin.math.abs

/** One pointer stream has one owner. A second finger takes over until the last finger leaves. */
internal class ViewerGestureController(private val slop: Int, private val verticalSwipes: Boolean) {
    enum class Mode { IDLE, PENDING, PAGER, PAN, VERTICAL, SCALE }

    var mode = Mode.IDLE
        private set
    var startX = 0f
        private set
    private var startY = 0f
    var dx = 0f
        private set
    var dy = 0f
        private set

    fun down(x: Float, y: Float) {
        startX = x
        startY = y
        mode = Mode.PENDING
    }

    fun scale() {
        if (mode != Mode.IDLE) mode = Mode.SCALE
    }

    fun move(x: Float, y: Float, zoomed: Boolean): Mode {
        if (mode == Mode.IDLE || mode == Mode.SCALE || mode == Mode.PAGER) return mode
        dx = x - startX
        dy = y - startY
        if (mode == Mode.PENDING) {
            if (abs(dx) <= slop && abs(dy) <= slop) return mode
            mode = when {
                zoomed -> Mode.PAN
                verticalSwipes && abs(dy) > abs(dx) -> Mode.VERTICAL
                else -> Mode.PAGER
            }
        }
        // Panning needs an incremental translation. Vertical adjustments use the original
        // distance even when the configured action changes the zoom level mid-gesture.
        if (mode == Mode.PAN) {
            startX = x
            startY = y
        }
        return mode
    }

    fun end() {
        mode = Mode.IDLE
    }
}
