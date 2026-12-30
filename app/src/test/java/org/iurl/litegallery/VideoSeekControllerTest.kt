package org.iurl.litegallery

import org.iurl.litegallery.VideoSeekController.Companion.positionAt
import org.iurl.litegallery.VideoSeekController.Companion.progressAt
import org.iurl.litegallery.VideoSeekController.Companion.progressFor
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoSeekControllerTest {
    @Test fun progressRowClampsTimeLabelsAndPaddingToEndpoints() {
        assertEquals(0, progressAt(45f, 100, 400))
        assertEquals(250, progressAt(200f, 100, 400))
        assertEquals(1000, progressAt(550f, 100, 400))
    }

    @Test fun nonKeyframeTargetsUseThousandthsOfTheDuration() {
        assertEquals(12_330L, positionAt(411, 30_000L))
        assertEquals(411, progressFor(12_330L, 30_000L))
    }

    @Test fun longVideosDoNotOverflowIntMilliseconds() {
        assertEquals(4_500_000_000L, positionAt(750, 6_000_000_000L))
        assertEquals(750, progressFor(4_500_000_000L, 6_000_000_000L))
    }

    @Test fun invalidDurationsAndOutOfRangePositionsAreSafe() {
        assertEquals(0, progressFor(11L, 0L))
        assertEquals(0, progressFor(-1L, 10L))
        assertEquals(1000, progressFor(11L, 10L))
        assertEquals(0L, positionAt(600, -1L))
        assertEquals(0L, positionAt(-1, 10L))
        assertEquals(10L, positionAt(1001, 10L))
    }
}
