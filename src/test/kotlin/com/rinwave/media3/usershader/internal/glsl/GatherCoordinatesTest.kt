package com.rinwave.media3.usershader.internal.glsl

import kotlin.test.Test
import kotlin.test.assertEquals

/** A gather exactly between texels may round either way, so its position moves a little inwards. */
class GatherCoordinatesTest {
    private fun nudged(sampler: String) = " + 0.015625 / vec2(textureSize($sampler, 0))"

    @Test fun `every kind of gather is moved`() {
        for (name in listOf("textureGather", "textureGatherOffset", "textureGatherOffsets")) {
            assertEquals("vec4 v = $name(a_raw, (p)${nudged("a_raw")}, o);", GatherCoordinates.nudge("vec4 v = $name(a_raw, p, o);"))
        }
    }

    @Test fun `the whole position is moved`() {
        assertEquals(
            "textureGather(s, (q ? f(a, b) : vec2(c[1], 2.0))${nudged("s")})",
            GatherCoordinates.nudge("textureGather(s, q ? f(a, b) : vec2(c[1], 2.0))"),
        )
        assertEquals("#define g(o) textureGather(s, (pos + o)${nudged("s")}, 0)", GatherCoordinates.nudge("#define g(o) textureGather(s, pos + o, 0)"))
    }

    @Test fun `other text stays`() {
        for (source in listOf("texture(s, p)", "// textureGather\nfoo(s, p)", "textureGather(s, p", "my_textureGather(s, p)")) {
            assertEquals(source, GatherCoordinates.nudge(source))
        }
    }
}
