package com.rinwave.media3.usershader.internal.adaptive

/** What one session adds to the stored profile of a shader. */
internal class PlaybackDelta(
    val times: TimeHistogram,
    /** The highest thermal status of the whole session so far, or null before Android 10. */
    val thermalStatus: Int?,
    /** Whether the session has ended without an overload. */
    val succeeded: Boolean,
)

/**
 * Collects GPU times of the running shader once the device has played for [warmUpNs], because
 * before that they resemble the cold measurement. A pause starts the warm-up over, and
 * another shader does not. GL thread only.
 */
internal class PlaybackRecorder(private val warmUpNs: Long = WARM_UP_NS) {
    private class Run {
        var times = TimeHistogram()
        var thermalStatus: Int? = null
        var measured = false
        var overloaded = false
    }

    private val runs = mutableMapOf<String, Run>()
    private var run: Run? = null
    private var playingSince: Long? = null
    private var lastFrame = 0L
    private var flushed: Long? = null
    private var thermalStatus: Int? = null

    /** From here on [key] runs. Null stands for the original frames. */
    fun switchTo(key: String?) {
        run = key?.let { runs.getOrPut(it, ::Run) }
    }

    fun frame(now: Long) {
        if (playingSince == null || now - lastFrame > LoadMonitor.GAP_NS) playingSince = now
        lastFrame = now
        if (flushed == null) flushed = now
    }

    fun thermal(status: Int?) {
        thermalStatus = status
    }

    fun sample(gpuTimeNs: Long, now: Long) {
        val run = run ?: return
        val since = playingSince ?: return
        if (now - since < warmUpNs) return
        run.times.add(gpuTimeNs)
        run.measured = true
        run.thermalStatus = listOfNotNull(run.thermalStatus, thermalStatus).maxOrNull()
    }

    /** The running shader could not keep up. */
    fun overloaded() {
        run?.overloaded = true
    }

    /** New samples, once a minute, so that little is lost when Android ends the process. */
    fun due(now: Long): Map<String, PlaybackDelta> {
        if (now - (flushed ?: return emptyMap()) < FLUSH_NS) return emptyMap()
        flushed = now
        return take(ended = false)
    }

    /** The rest, when the player is released. */
    fun finish(): Map<String, PlaybackDelta> = take(ended = true).also {
        runs.clear()
        run = null
    }

    private fun take(ended: Boolean): Map<String, PlaybackDelta> = buildMap {
        for ((key, run) in runs) {
            val succeeded = ended && run.measured && !run.overloaded
            if (run.times.total == 0L && !succeeded) continue
            put(key, PlaybackDelta(run.times, run.thermalStatus, succeeded))
            run.times = TimeHistogram()
        }
    }

    internal companion object {
        const val WARM_UP_NS = 30_000_000_000
        const val FLUSH_NS = 60_000_000_000
    }
}
