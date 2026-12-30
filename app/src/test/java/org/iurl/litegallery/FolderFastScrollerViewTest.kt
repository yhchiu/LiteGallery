package org.iurl.litegallery

import android.app.Activity
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "mdpi")
class FolderFastScrollerViewTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get().apply {
        setTheme(R.style.Theme_LiteGallery_Pack_FirstLight_NoActionBar)
    }
    private val moves = mutableListOf<Float>()
    private var stops = 0
    private val thumb = FolderFastScrollerView(activity).apply {
        layout(0, 0, 320, 640)
        setPadding(0, 10, 0, 20)
        setScrollMetrics(0, 100_000, 500)
        setDragListener(object : FolderFastScrollerView.DragListener {
            override fun onDragMoved(fraction: Float) { moves.add(fraction) }
            override fun onDragStopped() { stops++ }
        })
        show()
    }

    private fun touch(action: Int, y: Float) {
        val event = MotionEvent.obtain(0, 10, action, 306f, y, 0)
        try { assertTrue(thumb.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    @Test
    fun offCenterGrabReachesBothDrawnEndsAndIgnoresFeedback() {
        // 4dp track inset, 48dp thumb, grab 41px below the top.
        val start = 10f + 4 + 41
        val end = 640f - 20 - 4 - 48 + 41
        touch(MotionEvent.ACTION_DOWN, start)
        touch(MotionEvent.ACTION_MOVE, start)
        touch(MotionEvent.ACTION_MOVE, (start + end) / 2)
        thumb.setScrollMetrics(80, 800, 500)
        touch(MotionEvent.ACTION_MOVE, (start + end) / 2)
        touch(MotionEvent.ACTION_MOVE, end)
        touch(MotionEvent.ACTION_MOVE, end + 50)
        touch(MotionEvent.ACTION_MOVE, start)
        touch(MotionEvent.ACTION_UP, start)
        assertEquals(listOf(0.5f, 1f, 0f), moves)
        assertEquals(1, stops)
    }

    @Test
    fun releaseAppliesFinalCoordinateButCancelDoesNot() {
        touch(MotionEvent.ACTION_DOWN, 38f)
        touch(MotionEvent.ACTION_CANCEL, 592f)
        assertTrue(moves.isEmpty())
        touch(MotionEvent.ACTION_DOWN, 38f)
        touch(MotionEvent.ACTION_MOVE, 300f)
        touch(MotionEvent.ACTION_UP, 592f)
        assertEquals(1f, moves.last())
        assertEquals(2, stops)
    }
}
