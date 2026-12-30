package org.iurl.litegallery

import org.iurl.litegallery.ViewerGestureController.Mode
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerGestureControllerTest {
    private val video = ViewerGestureController(slop = 8, verticalSwipes = true)

    @Test fun smallMovesStayPendingAndDoNotShiftOrigin() {
        video.down(50f, 200f)
        assertEquals(Mode.PENDING, video.move(58f, 192f, zoomed = false))
        assertEquals(Mode.VERTICAL, video.move(58f, 191f, zoomed = false))
        assertEquals(50f, video.startX)
        assertEquals(-9f, video.dy)
    }

    @Test fun horizontalAndDiagonalMovesStayWithThePager() {
        video.down(50f, 80f)
        assertEquals(Mode.PAGER, video.move(40f, 70f, zoomed = false))
        assertEquals(Mode.PAGER, video.move(50f, 20f, zoomed = false))
    }

    @Test fun verticalZoomKeepsItsOriginalDistanceInsteadOfSwitchingToPan() {
        video.down(50f, 100f)
        assertEquals(Mode.VERTICAL, video.move(55f, 80f, zoomed = false))
        assertEquals(Mode.VERTICAL, video.move(90f, 40f, zoomed = true))
        assertEquals(-60f, video.dy)
    }

    @Test fun panOnlyAppliesNewMovement() {
        video.down(10f, 30f)
        assertEquals(Mode.PAN, video.move(15f, 50f, zoomed = true))
        assertEquals(20f, video.dy)
        assertEquals(Mode.PAN, video.move(13f, 52f, zoomed = true))
        assertEquals(-2f, video.dx)
        assertEquals(2f, video.dy)
    }

    @Test fun pinchToFitCannotTurnIntoAPageSwipeOrVolumeChangeOnLastPointer() {
        video.down(150f, 100f)
        video.scale()
        assertEquals(Mode.SCALE, video.move(0f, 120f, zoomed = true))
        assertEquals(Mode.SCALE, video.move(0f, 350f, zoomed = false))
        video.end()
        video.down(150f, 100f)
        assertEquals(Mode.PAGER, video.move(0f, 120f, zoomed = false))
    }

    @Test fun cancelDropsRemainingMovesAndAllowsTheNextGesture() {
        video.down(50f, 80f)
        assertEquals(Mode.VERTICAL, video.move(48f, 55f, zoomed = false))
        video.scale()
        video.end()
        assertEquals(Mode.IDLE, video.move(50f, 20f, zoomed = false))
        video.down(50f, 50f)
        assertEquals(Mode.PAN, video.move(50f, 10f, zoomed = true))
    }

    @Test fun photoOnlyPansWhenZoomed() {
        val photo = ViewerGestureController(slop = 8, verticalSwipes = false)
        photo.down(50f, 100f)
        assertEquals(Mode.PAGER, photo.move(50f, 80f, zoomed = false))
        photo.end()
        photo.down(50f, 100f)
        assertEquals(Mode.PAN, photo.move(50f, 80f, zoomed = true))
    }
}
