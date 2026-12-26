package com.rinwave.media3.usershader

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

    @Test fun networksWriteEveryPixel() {
        for (name in listOf("ArtCNN_C4F16.glsl", "CuNNy-2x12-DS.glsl", "CuNNy-fast-DS.glsl")) {
            val source = checkNotNull(javaClass.getResource("/usershader/$name")).readText()
            val passes = UserShaderParser.parse(source).passes.filter { it.compute != null }
            assertTrue(passes.isNotEmpty(), name)
            assertEquals(emptyList(), passes.filterNot { ComputeCoverage.isComplete(it.body, it.compute!!) }.map { it.desc }, name)
        }
    }
}
