package com.rinwave.media3.usershader.internal.adaptive

/**
 * Remembers what was left out under load, and when it may be tried again. The latest step down is
 * undone first. A return that ends in another overload doubles the wait, and after [MAX_FAILURES]
 * of them the lighter choice stays for the rest of the session. GL thread only.
 */
internal class QualityRecovery<T>(private val firstWaitNs: Long = WAIT_NS) {
    private val steps = ArrayDeque<Set<T>>()
    private var failures = 0
    private var returned = false

    val leftOut: Set<T> get() = steps.flatten().toSet()

    /** How long the lighter choice must run with room to spare, or null when nothing may return. */
    val waitNs: Long? get() = if (steps.isEmpty() || failures >= MAX_FAILURES) null else firstWaitNs shl failures

    fun stepDown(items: Set<T>) {
        if (returned) failures++
        returned = false
        steps.addLast(items)
    }

    /** Allows again what the latest step left out. */
    fun undoStep() {
        steps.removeLast()
    }

    /** After [undoStep], when something heavier runs now. From here on an overload counts as a failure. */
    fun switchedUp() {
        returned = true
    }

    /** Allows everything again, because the earlier overloads say nothing about a longer frame time. */
    fun forget() {
        steps.clear()
        failures = 0
        returned = false
    }

    internal companion object {
        const val WAIT_NS = 90_000_000_000
        const val MAX_FAILURES = 3
    }
}
