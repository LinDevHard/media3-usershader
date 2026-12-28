package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Adreno can corrupt workgroup arrays above 24 KB, so larger ones are stored in half precision. */
class SharedMemoryTest {
    private val group = ComputeLayout(8, 8, 8, 8)
    private fun fit(source: String, limit: Int = 1024) = SharedMemory.fit(source, group, limit)

    @Test fun `arrays within the limit stay`() {
        val source = "shared vec4 a[64];\nvoid f() { a[0] = vec4(1.0); }"
        assertEquals(source, fit(source))
    }

    @Test fun `a larger vec4 array is packed`() {
        assertEquals(
            "shared highp uvec2 a[8][16];\nhighp uvec2 us_pack(highp vec4 v) { return uvec2(packHalf2x16(v.xy), packHalf2x16(v.zw)); }\n" +
                "highp vec4 us_unpack(highp uvec2 v) { return vec4(unpackHalf2x16(v.x), unpackHalf2x16(v.y)); }\n" +
                "\nvoid f(int i) { a[i][i + 1] = us_pack(vec4( vec4(i, 0, 0, 1))); vec4 b = vec4(us_unpack(a[1][a_(i)])) * 2.0; }",
            fit("shared vec4 a[8][16];\nvoid f(int i) { a[i][i + 1] = vec4(i, 0, 0, 1); vec4 b = a[1][a_(i)] * 2.0; }"),
        )
    }

    @Test fun `sizes come from constants and macros`() {
        val head = "#define N 8\n#define T vec4\nconst ivec2 wg = ivec2(gl_WorkGroupSize);\nconst ivec2 size = wg + ivec2(3, 3) - 1;\n"
        // 8 * 10 * 10 * 16 bytes.
        val source = "${head}shared T a[N][size.y][size.x];\nvoid f() { T b = a[0][0][0]; }"
        assertEquals(source, fit(source, 12800))
        assertTrue("T(us_unpack(a[0][0][0]))" in fit(source, 12799))
    }

    /** Only the optional translator accepts these types, and it makes them 32-bit. */
    @Test fun `explicit half types count as full ones`() {
        val source = "#define V4 f16vec4\nshared V4 a[65];\nshared float16_t b[4];\nvoid f() { a[0] = V4(1.0); V4 c = a[1]; }"
        assertEquals(source, fit(source, 1056))
        val packed = fit(source, 1055)
        assertTrue("a[0] = us_pack(vec4( V4(1.0)))" in packed, packed)
        assertTrue("V4 c = V4(us_unpack(a[1]));" in packed, packed)
    }

    @Test fun `an array that cannot be packed stays`() {
        for (body in listOf("a[0].x = 1.0;", "a[0] += vec4(1.0);", "vec4 b[65] = a;", "g(a);")) {
            val source = "shared vec4 a[65];\nvoid f() { $body }"
            assertEquals(source, fit(source))
        }
        for (source in listOf(
            "shared float a[257];\nvoid f() { a[0] = 1.0; }",
            "shared vec4 a[200];\nvoid f() { a[0] = vec4(1.0); }",
        )) assertEquals(source, fit(source))
    }

    @Test fun `an unknown size is left to the driver`() {
        val source = "shared vec4 a[f(3)];\nvoid g() { a[0].x = 1.0; }"
        assertEquals(source, fit(source))
    }

    @Test fun `only Adreno has the limit`() {
        assertEquals(24576, SharedMemory.reliableBytes("Adreno (TM) 730"))
        assertEquals(Int.MAX_VALUE, SharedMemory.reliableBytes("Mali-G715"))
    }

    @Test fun `ArtCNN C4F16 fits as it is`() {
        val document = UserShaderParser.parse(
            javaClass.getResourceAsStream("/usershader/ArtCNN_C4F16.glsl")!!.bufferedReader().use { it.readText() },
        )
        for (pass in document.passes) {
            fun shader(limit: Int) = ShaderPreamble.computeShader(pass, document = document, sharedMemoryLimit = limit)
            assertEquals(shader(Int.MAX_VALUE), shader(24576), pass.desc)
            if ("inp[4]" in pass.body) assertTrue("V4(us_unpack(inp[0]" in shader(16000), pass.desc)
        }
    }
}
