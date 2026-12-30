package org.iurl.litegallery

internal data class PlaybackProgress(val positionMs: Long, val durationMs: Long, val completed: Boolean) {
    val valid get() = durationMs > 0 && positionMs in 1..durationMs &&
        (!completed || positionMs == durationMs)

    fun resumeAt(actualDurationMs: Long): Long? = positionMs.takeIf {
        valid && !completed && actualDurationMs == durationMs &&
            positionMs >= 5_000 && durationMs - positionMs > 10_000
    }
}

/** One instance per active player binding. Main thread only. A rebind retires the old instance. */
internal class PlaybackSessionController {
    private var closed = false
    private var interacted = false
    private var offered = false
    private var rendered = false
    private var played = false
    private var dirty = false

    fun userInput() {
        interacted = true
    }

    // Only isPlaying=true counts. A prepared frame, playWhenReady or a seek is insufficient.
    fun playing() {
        if (closed) return
        userInput()
        played = true
        dirty = true
    }

    fun firstFrame() {
        rendered = true
    }

    fun offer(saved: PlaybackProgress, durationMs: Long): Long? {
        if (!rendered || offered || !canResume()) return null
        offered = true
        return saved.resumeAt(durationMs)
    }

    fun canResume() = !closed && !interacted

    fun pause(positionMs: Long, durationMs: Long): PlaybackProgress? {
        if (closed || !dirty) return null
        val progress = PlaybackProgress(positionMs, durationMs, false)
        if (!progress.valid) return null
        dirty = false
        return progress
    }

    // Called before the shared player seeks to zero. Only real playback can start a replay.
    fun ended(durationMs: Long): PlaybackProgress? {
        if (closed || !played) return null
        played = false
        dirty = false
        return PlaybackProgress(durationMs, durationMs, true).takeIf { it.valid }
    }

    fun close(positionMs: Long, durationMs: Long): PlaybackProgress? {
        val last = pause(positionMs, durationMs)
        closed = true
        return last
    }
}
