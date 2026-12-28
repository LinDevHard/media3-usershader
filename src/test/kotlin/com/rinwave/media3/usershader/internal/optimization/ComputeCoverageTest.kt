package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ComputeCoverageTest {
    private val same = ComputeLayout(8, 8, 8, 8)
    private val doubled = ComputeLayout(16, 16, 8, 8)

    private fun complete(hook: String, layout: ComputeLayout = same, globals: String = "") =
        ComputeCoverage.isComplete("$globals\nvoid hook() {\n$hook\n}\n", layout)

    private fun store(position: String) = "imageStore(out_image, $position, vec4(1.0));"

    @Test fun oneStorePerPixelIsComplete() {
        assertTrue(complete(store("ivec2(gl_GlobalInvocationID)")))
        assertTrue(complete("ivec2 p = ivec2(gl_GlobalInvocationID.xy);\n" + store("p")))
        assertTrue(complete(store("ivec2(gl_WorkGroupID.xy * gl_WorkGroupSize.xy + gl_LocalInvocationID.xy)")))
    }

    @Test fun severalStoresMustFillTheWholeBlock() {
        val corners = listOf("0, 0", "1, 0", "0, 1", "1, 1")
        fun stores(offsets: List<String>) = offsets.joinToString("\n") { store("base + ivec2($it)") }
        val base = "ivec2 base = ivec2(gl_GlobalInvocationID) * 2;\n"
        assertTrue(complete(base + stores(corners), doubled))
        assertFalse(complete(base + stores(corners.dropLast(1)), doubled))
        assertFalse(complete(base + stores(corners.dropLast(1) + "0, 0"), doubled))
    }

    @Test fun componentsMayBeWrittenApart() {
        val wide = ComputeLayout(16, 8, 8, 8)
        val both = store("ivec2(p.x * 2 + 0, p.y)") + store("ivec2(p.x * 2 + 1, p.y)")
        assertTrue(complete("ivec2 p = ivec2(gl_GlobalInvocationID.xy);\n$both", wide))
    }

    @Test fun constantsOfTheShaderAreUsed() {
        val globals = "const ivec2 size = ivec2(gl_WorkGroupSize);"
        assertTrue(complete(store("ivec2(gl_WorkGroupID) * size + ivec2(gl_LocalInvocationID)"), globals = globals))
    }

    @Test fun stridesAndOffsetsThatMissPixelsAreIncomplete() {
        assertFalse(complete(store("ivec2(gl_GlobalInvocationID) + ivec2(1, 0)")))
        assertFalse(complete(store("ivec2(gl_GlobalInvocationID.yx)")))
        assertFalse(complete(store("ivec2(gl_LocalInvocationID)")))
        assertFalse(complete(store("ivec2(gl_GlobalInvocationID)"), doubled))
        assertFalse(complete(store("ivec2(gl_GlobalInvocationID) / 2")))
    }

    @Test fun storesThatMayNotRunDoNotCount() {
        val plain = store("ivec2(gl_GlobalInvocationID)")
        assertFalse(complete("if (x) $plain"))
        assertFalse(complete("if (x) { $plain }"))
        assertFalse(complete("if (x) y = 1; else $plain"))
        assertFalse(complete("for (int i = 0; i < n; i++) $plain"))
        assertFalse(complete("if (x) return;\n$plain"))
        assertFalse(complete("#ifdef FAST\n$plain\n#endif"))
        assertFalse(complete("// $plain"))
        assertFalse(complete("/* #endif */\n#if 0\n/* #endif */\n$plain\n#endif"))
        assertFalse(ComputeCoverage.isComplete("void helper() { $plain }\nvoid hook() { helper(); }", same))
    }

    @Test fun plainBlocksAreFollowed() {
        val plain = store("ivec2(gl_GlobalInvocationID)")
        assertTrue(complete("barrier();\n{\n{ $plain }\n}"))
        assertFalse(complete("barrier();\n{\nif (x) { $plain }\n}"))
        assertFalse(complete("switch (x) { case 0: { $plain } }"))
    }

    @Test fun macrosThatHideControlFlowAreNotTrusted() {
        val plain = store("ivec2(gl_GlobalInvocationID)")
        assertFalse(complete("STOP\n$plain", globals = "#define STOP if (x) return;"))
        assertFalse(complete("WHEN\n$plain }", globals = "#define WHEN if (x) {"))
        assertFalse(complete(plain, globals = "#define gl_GlobalInvocationID uvec3(0u)"))
        assertTrue(complete(plain, globals = "#define V4 vec4\n#define T(x) intBitsToFloat(x)"))
    }

    @Test fun changedOrShadowedPositionsAreNotTrusted() {
        val start = "ivec2 p = ivec2(gl_GlobalInvocationID);\n"
        assertFalse(complete(start + "p += 1;\n" + store("p")))
        assertFalse(complete(start + "p.x = 0;\n" + store("p")))
        assertFalse(complete(start + "++p.y;\n" + store("p")))
        assertFalse(complete(start + "p.y--;\n" + store("p")))
        assertFalse(complete(start + "move(p);\n" + store("p"), globals = "void move(inout ivec2 v) { v = ivec2(0); }"))
        assertFalse(complete("{ $start }\n" + store("p"), globals = "ivec2 p;"))
        assertFalse(complete(store("unknown")))
    }

    @Test fun macrosThatMayChangeAPositionAreNotTrusted() {
        val start = "ivec2 p = ivec2(gl_GlobalInvocationID);\n"
        fun refused(change: String, vararg macros: String) =
            assertFalse(complete("$start$change;\n" + store("p"), globals = macros.joinToString("\n") { "#define $it" }), change)
        refused("SWAP(p)", "SWAP(v) v.x ^= 2")
        refused("SWAP(p)", "SWAP(v) \\\n v.x ^= 2")
        refused("NEXT(p)", "NEXT(v) ++v.x")
        refused("OUTER(p)", "INNER(v) v.x ^= 2", "OUTER(v) INNER(v)")
        refused("CALL(SWAP, p)", "SWAP(v) v.x ^= 2", "CALL(f, v) f(v)")
        refused("MOVE", "MOVE p.x ^= 2")
        refused("p.x XOR 2", "XOR ^=")
        refused("ALIAS.x ^= 2", "ALIAS p")
        refused("SAME(p).x ^= 2", "SAME(v) v")
        refused("FIRST(p, 1).x ^= 2", "FIRST(a, b) a")
        refused("SAME(p.x)++", "SAME(v) v")
        refused("++SAME(p.x)", "SAME(v) v")
        refused("p FIELD ^= 2", "FIELD .x")
        refused("(p CLOSE.x ^= 2", "CLOSE )")
        refused("JOIN(p, ).x ^= 2", "JOIN(a, b) a##b")
        refused("p.MEMBER", "MEMBER x ^= 2")
        refused("OF_P x ^= 2", "OF_P p.")
        refused("GET(p, x ^= 2)", "GET(v, c) v.c")
        refused("PUT(p.)", "PUT(v) v x ^= 2")
        // Macros that read it or write another variable are fine.
        val globals = "#define HALF(v) (float(v.x) * 0.5)\n#define AT(x, y) read(p + ivec2(x, y))\n#define ADD(v) sum += v; sum.x++"
        assertTrue(complete("${start}vec2 sum = vec2(0.0); sum += HALF(p) + AT(0, 1); ADD(HALF(p));\n" + store("p"), globals = globals))
    }

    @Test fun parenthesesAndOutputArgumentsDoNotHideAChange() {
        val start = "ivec2 p = ivec2(gl_GlobalInvocationID);\n"
        for (change in listOf("(p) += 1", "(p).x ^= 2", "((p.x))++", "++(p.x)", "p.x <<= 1", "p[0] = 1")) {
            assertFalse(complete("$start$change;\n" + store("p")), change)
        }
        assertFalse(complete(start + "move(p);\n" + store("p"), globals = "#define REF inout\nvoid move(REF ivec2 v) { v = ivec2(0); }"))
        assertTrue(complete("${start}int i = 0; if (p.x > 1) ++i; if (p.y > 1) i++; i = p.x << 1;\n" + store("p")))
    }

    @Test fun storesMayNotBeMacros() {
        val plain = store("ivec2(gl_GlobalInvocationID)")
        assertFalse(complete(plain, globals = "#define imageStore(a, b, c)"))
        assertFalse(complete(plain, globals = "#define out_image other"))
    }

    @Test fun networksWriteEveryPixel() {
        for (name in listOf("ArtCNN_C4F16.glsl", "CuNNy-2x12-DS.glsl", "CuNNy-fast-DS.glsl")) {
            val source = checkNotNull(javaClass.getResource("/usershader/$name")).readText()
            val passes = UserShaderParser.parse(source).passes.filter { it.compute != null }
            assertTrue(passes.isNotEmpty(), name)
            assertEquals(emptyList(), passes.filterNot { ComputeCoverage.isComplete(it.body, it.compute!!) }.map { it.desc }, name)
        }
    }
}
