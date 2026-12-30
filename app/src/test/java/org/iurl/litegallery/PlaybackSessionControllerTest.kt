package org.iurl.litegallery

import org.junit.Assert.*
import org.junit.Test

class PlaybackSessionControllerTest {
    private val saved = PlaybackProgress(5_000, 15_001, false)

    @Test
    fun resumeRequiresAnUnfinishedKnownLengthAndRoomBeforeTheEnd() {
        assertEquals(5_000L, saved.resumeAt(15_001))
        assertNull(saved.copy(positionMs = 4_999).resumeAt(15_001))
        assertNull(saved.copy(durationMs = 15_000).resumeAt(15_000))
        assertNull(saved.copy(durationMs = 6_000).resumeAt(6_000))
        assertNull(saved.copy(completed = true).resumeAt(15_001))
        assertNull(saved.resumeAt(30_000))
        assertNull(saved.resumeAt(-1))
        assertFalse(saved.copy(positionMs = 0).valid)
        assertFalse(saved.copy(positionMs = 20_000).valid)
    }

    @Test
    fun preloadingSeekingAndRestoringWithoutPlaybackNeverWrite() {
        val session = PlaybackSessionController()
        session.firstFrame()
        assertEquals(5_000L, session.offer(saved, 15_001))
        assertNull(session.offer(saved, 15_001))
        session.userInput()
        assertFalse(session.canResume())
        assertNull(session.pause(5_000, 15_001))
        assertNull(session.ended(15_001))
        assertNull(session.close(5_000, 15_001))
    }

    @Test
    fun inputOrPlaybackWinsOverLateReadsAndOldCallbacksCannotAffectANewBinding() {
        val first = PlaybackSessionController()
        first.firstFrame()
        first.userInput()
        assertNull(first.offer(saved, 15_001))
        first.playing()
        assertEquals(saved, first.close(5_000, 15_001))
        val next = PlaybackSessionController()
        first.playing()
        assertNull(first.ended(15_001))
        assertNull(first.pause(5_000, 15_001))
        assertNull(next.pause(7_000, 15_001))
        next.firstFrame()
        next.playing()
        assertNull(next.offer(saved, 15_001))
    }

    @Test
    fun readyBeforeFirstFrameCannotSeekOrConsumeThePendingOffer() {
        val waiting = PlaybackSessionController()
        assertNull(waiting.offer(saved, 15_001))
        waiting.firstFrame()
        assertEquals(5_000L, waiting.offer(saved, 15_001))
        waiting.firstFrame()
        assertNull(waiting.offer(saved, 15_001))

        val interrupted = PlaybackSessionController()
        assertNull(interrupted.offer(saved, 15_001))
        interrupted.userInput()
        interrupted.firstFrame()
        assertNull(interrupted.offer(saved, 15_001))
    }

    @Test
    fun aPauseAndSubsequentDetachProduceOneValidCheckpoint() {
        val session = PlaybackSessionController()
        session.playing()
        assertNull(session.pause(0, 0))
        assertNull(session.pause(25_000, 15_001))
        assertEquals(saved, session.pause(5_000, 15_001))
        assertNull(session.pause(5_000, 15_001))
        assertNull(session.close(5_000, 15_001))
    }

    @Test
    fun completionSurvivesSeekToZeroAndReplayMustActuallyStart() {
        val session = PlaybackSessionController()
        session.playing()
        assertEquals(PlaybackProgress(15_001, 15_001, true), session.ended(15_001))
        assertNull(session.ended(15_001))
        assertNull(session.pause(0, 15_001))
        session.userInput()
        assertNull(session.pause(5_000, 15_001))
        session.playing()
        assertEquals(saved, session.pause(5_000, 15_001))
    }
}
