package com.rinwave.media3.usershader

import kotlin.math.abs

/** How far two RGBA float pictures of the same size are apart. NaN and infinity are equal only to themselves. */
internal class PictureDifference(before: FloatArray, after: FloatArray, private val width: Int, tolerance: Float) {
    /** The largest difference of a channel, infinite where only one picture has a number. */
    val max: Float

    /** Pixels with a channel beyond the tolerance. */
    val wrong: Int
    private val worst: Int

    init {
        require(before.size == after.size) { "${before.size / 4} pixels before, ${after.size / 4} after" }
        var max = 0f
        var worst = 0
        var wrong = 0
        for (pixel in 0 until before.size / 4) {
            val step = (pixel * 4 until pixel * 4 + 4).maxOf { step(before[it], after[it]) }
            if (step > tolerance) wrong++
            if (step > max) {
                max = step
                worst = pixel
            }
        }
        this.max = max
        this.worst = worst
        this.wrong = wrong
    }

    override fun toString() = if (max == 0f) "identical" else "max $max at (${worst % width}, ${worst / width}), $wrong pixels wrong"

    companion object {
        fun step(before: Float, after: Float): Float =
            if (before.compareTo(after) == 0) 0f else abs(before - after).let { if (it.isNaN()) Float.POSITIVE_INFINITY else it }
    }
}
