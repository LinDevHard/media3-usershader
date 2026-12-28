package com.rinwave.media3.usershader.internal.adaptive

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** Counts times in steps of 5 %, so sessions can be added up without keeping every sample. */
internal class TimeHistogram(counts: Map<Int, Long> = emptyMap()) {
    private val counts = counts.toSortedMap()
    val total: Long get() = counts.values.sum()

    fun add(ns: Long) {
        val index = (ln(ns.coerceAtLeast(MIN_NS) / MIN_NS.toDouble()) / ln(STEP)).toInt()
        counts[index] = (counts[index] ?: 0) + 1
    }

    operator fun plus(other: TimeHistogram): TimeHistogram {
        val sum = counts.toMutableMap()
        for ((index, count) in other.counts) sum[index] = (sum[index] ?: 0) + count
        // Older samples lose weight, so the numbers follow a device that ages.
        val result = TimeHistogram(sum)
        return if (result.total <= MAX_SAMPLES) result else TimeHistogram(sum.mapValues { it.value / 2 }.filterValues { it > 0 })
    }

    /** Within 2.5 %. Null without samples. */
    fun percentile(share: Double): Long? {
        val wanted = total * share
        var seen = 0L
        for ((index, count) in counts) {
            seen += count
            if (seen >= wanted) return (MIN_NS * STEP.pow(index) * sqrt(STEP)).toLong()
        }
        return null
    }

    override fun toString(): String = counts.entries.joinToString(",") { "${it.key}:${it.value}" }

    companion object {
        private const val MIN_NS = 10_000L
        private const val STEP = 1.05

        /** About an hour at 24 fps. */
        const val MAX_SAMPLES = 100_000L

        /** Reads what [toString] wrote, or gives null. */
        fun parse(text: String): TimeHistogram? {
            val counts = text.split(',').associate { entry ->
                val index = entry.substringBefore(':').toIntOrNull() ?: return null
                val count = entry.substringAfter(':', "").toLongOrNull() ?: return null
                if (index < 0 || count <= 0) return null
                index to count
            }
            return TimeHistogram(counts)
        }
    }
}
