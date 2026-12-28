package com.rinwave.media3.usershader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The comparison must not miss what an optimization can break. */
class PictureDifferenceTest {
    private val picture = FloatArray(4 * 6) { it / 24f }

    private fun changed(index: Int, value: Float) =
        PictureDifference(picture, picture.copyOf().also { it[index] = value }, width = 3, tolerance = 0.002f)

    @Test fun `the same picture is identical`() {
        val difference = PictureDifference(picture, picture.copyOf(), width = 3, tolerance = 0f)
        assertEquals(0f to 0, difference.max to difference.wrong)
        assertEquals("identical", "$difference")
    }

    @Test fun `one wrong channel is found with its position`() {
        val difference = changed(4 * 4 + 1, 9f)
        assertEquals(1, difference.wrong)
        assertEquals("(1, 1)", Regex("\\(.*\\)").find("$difference")!!.value)
    }

    @Test fun `alpha counts too`() = assertEquals(1, changed(3, 1f).wrong)

    @Test fun `a small step is within the tolerance but still reported`() {
        val difference = changed(0, 0.001f)
        assertEquals(0, difference.wrong)
        assertEquals(0.001f, difference.max)
    }

    @Test fun `NaN and infinity are wrong`() {
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY)) {
            val difference = changed(0, value)
            assertEquals(Float.POSITIVE_INFINITY to 1, difference.max to difference.wrong)
        }
    }

    @Test fun `pictures of different sizes are rejected`() {
        assertFailsWith<IllegalArgumentException> { PictureDifference(picture, FloatArray(4), width = 1, tolerance = 0f) }
    }
}
