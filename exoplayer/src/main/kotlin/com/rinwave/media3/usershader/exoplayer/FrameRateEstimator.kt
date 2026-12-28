package com.rinwave.media3.usershader.exoplayer

/** Finds the frame rate from timestamps, for containers such as Matroska that may not tell it. */
internal class FrameRateEstimator {
    private var first = 0L
    private var last = 0L
    private var gaps = 0
    private var shortest = 0L
    private var longest = 0L

    /** Gives a rate after [GAPS] similar gaps. Lost frames and seeks make the gaps differ. */
    fun add(timeUs: Long): Double? {
        val gap = timeUs - last
        last = timeUs
        if (gaps == 0) {
            shortest = Long.MAX_VALUE
            longest = 0
        }
        shortest = minOf(shortest, gap)
        longest = maxOf(longest, gap)
        if (gap <= 0 || longest * 2 > shortest * 3) {
            first = timeUs
            gaps = 0
            return null
        }
        if (gaps++ == 0) first = timeUs - gap
        if (gaps < GAPS) return null
        gaps = 0
        return GAPS * 1e6 / (timeUs - first)
    }

    internal companion object {
        const val GAPS = 48
    }
}
