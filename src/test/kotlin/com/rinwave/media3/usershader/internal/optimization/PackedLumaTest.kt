package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.canRenderDirectly
import com.rinwave.media3.usershader.internal.graph.estimateMemory
import com.rinwave.media3.usershader.internal.graph.estimateTraffic
import com.rinwave.media3.usershader.internal.graph.targetSlots
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import kotlin.test.*

class PackedLumaTest {
    private fun asset(name: String) = checkNotNull(javaClass.getResource("/usershader/$name")).readText()
    private fun plan(source: String, w: Int = 1280, h: Int = 720) = ShaderGraphPlanner.plan(
        UserShaderParser.parse(source), w, h, w * 2, h * 2, RuntimeCapabilities.ES31, emptyMap(),
    )
    private fun bytes(plan: GraphPlan) =
        plan.estimateMemory(plan.targetSlots(), ShaderDocument.EMPTY, emptySet(), plan.canRenderDirectly()).targetBytes

    private val corners = listOf("0, 0", "1, 0", "0, 1", "1, 1")
    private fun store(corner: String, value: String) = "imageStore(out_image, opos + ivec2($corner), vec4($value, 0.0, 0.0, 1.0));"
    private val stores = corners.mapIndexed { i, corner -> store(corner, "r0[$i] + LUMA_tex(at).r") }

    private fun doubler(
        lines: List<String> = stores, before: String = "", globals: String = "", layout: String = "16 16 8 8",
        after: String = "",
    ) = """
        //!DESC out
        //!HOOK LUMA
        //!COMPUTE $layout
        //!BIND LUMA
        //!WIDTH LUMA.w 2 *
        //!HEIGHT LUMA.h 2 *
        $globals
        void hook() {
            ivec2 pos = ivec2(gl_GlobalInvocationID.xy);
            ivec2 opos = pos * ivec2(2, 2);
            vec2 at = (vec2(pos) + 0.5) * LUMA_pt;
            vec4 r0 = LUMA_tex(at);
            $before
    """.trimIndent() + "\n" + lines.joinToString("\n") + "\n}\n" + after

    @Test fun cunnyKeepsFourPixelsPerTexel() {
        for (name in listOf("CuNNy-2x12-DS.glsl", "CuNNy-fast-DS.glsl")) for ((w, h) in listOf(1280 to 720, 161 to 91)) {
            val original = plan(asset(name), w, h)
            val packed = assertNotNull(original.packedLuma(), name)
            assertEquals(original.passes.map { it.pass.desc }, packed.passes.map { it.pass.desc })
            val writer = packed.passes[packed.passes.size - 2]
            assertEquals(w to h, writer.outWidth to writer.outHeight)
            assertEquals(ComputeLayout(8, 8, 8, 8), writer.pass.compute)
            assertTrue(ComputeCoverage.isComplete(writer.pass.body, writer.pass.compute!!))
            assertEquals(1, Regex("imageStore").findAll(writer.pass.body).count())
            assertTrue(packed.canRenderDirectly())
            // One luma target of the full size less, one of the input size more.
            assertEquals(3L * 8 * w * h, original.estimateTraffic(true).writeBytes - packed.estimateTraffic(true).writeBytes)
        }
        val original = plan(asset("CuNNy-2x12-DS.glsl"))
        assertEquals(82_944_000L to 60_825_600L, bytes(original) to bytes(original.packedLuma()!!))
    }

    @Test fun eachPixelGetsItsChannelInAnyOrder() {
        for (order in listOf(listOf(0, 1, 2, 3), listOf(3, 1, 0, 2))) {
            val packed = assertNotNull(plan(doubler(order.map { stores[it] })).packedLuma())
            val body = packed.passes.first { it.pass.desc == "out" }.pass.body
            val channels = Regex("""r0\[(\d)]""").findAll(body).map { it.groupValues[1].toInt() }.toList()
            assertEquals(listOf(0, 1, 2, 3), channels)
            assertContains(packed.passes.last().pass.body, "[2 * (int(gl_FragCoord.y) & 1) + (int(gl_FragCoord.x) & 1)]")
        }
    }

    @Test fun staysUnpackedWithoutProof() {
        assertNotNull(plan(doubler()).packedLuma())
        fun refused(why: String, source: String) {
            val reasons = refusals(plan(source))
            assertEquals("out", reasons.single().first, "$why: $reasons")
        }
        refused("missing pixel", doubler(stores.take(3)))
        refused("same pixel twice", doubler(stores.take(3) + stores[0]))
        refused("fifth store", doubler(stores + stores[0]))
        refused("conditional store", doubler(stores.take(3) + "if (r0.x > 0.5) ${stores[3]}"))
        refused("statement between", doubler(listOf(stores[0], "r0 = r0.wzyx;") + stores.drop(1)))
        refused("directive between", doubler(listOf(stores[0], "#define X 1") + stores.drop(1)))
        refused("assignment in a value", doubler(stores.take(3) + store("1, 1", "r0.x += 1.0")))
        refused("increment in a value", doubler(stores.take(3) + store("1, 1", "r0.x++")))
        refused("own function", doubler(stores.take(3) + store("1, 1", "next()"), globals = "float g = 0.0; float next() { g += 1.0; return g; }"))
        refused("macro in a value", doubler(stores.take(3) + store("1, 1", "V"), globals = "#define V 1.0"))
        refused("position from the target", doubler(before = "r0 += LUMA_tex(LUMA_pos);"))
        refused("offset from the target", doubler(before = "r0 += LUMA_texOff(1);"))
        refused("position of the hook", doubler(before = "r0 += HOOKED_tex(HOOKED_pos);"))
        refused("position in a macro", doubler(before = "r0 += P;", globals = "#define P LUMA_tex(LUMA_pos)"))
        refused("size of the target", doubler(before = "r0.x += float(imageSize(out_image).x);"))
        refused("one thread per pixel", doubler(layout = "16 16 16 16"))
        refused("whole vector", doubler(corners.map { "imageStore(out_image, opos + ivec2($it), r0);" }))
    }

    /** The passes and reasons that keep [plan] unpacked. */
    private fun refusals(plan: GraphPlan): List<Pair<String?, String>> {
        val refusals = mutableListOf<Pair<String?, String>>()
        assertNull(plan.packedLuma { pass, reason -> refusals += pass?.pass?.desc to reason })
        return refusals
    }

    @Test fun refusalNamesTheReason() {
        fun reason(source: String) = refusals(plan(source)).single().second
        assertEquals("LUMA_pos depends on the size of the target", reason(doubler(before = "r0 += LUMA_tex(LUMA_pos);")))
        assertEquals("something stands between its stores", reason(doubler(listOf(stores[0], "r0 = r0.wzyx;") + stores.drop(1))))
        assertEquals("its stores may not fill exactly one 2x2 block per invocation", reason(doubler(stores.take(3))))
        val reader = "\n//!DESC reader\n//!HOOK LUMA\n//!BIND HOOKED\n//!BIND LUMA\n//!SAVE X\nvec4 hook() { return LUMA_tex(LUMA_pos); }\n"
        assertEquals("another pass reads its result", reason(doubler(after = reader)))
        assertEquals("the graph does not process luma on its own", reason(asset("Anime4K_Upscale_CNN_x2_S.glsl")))
        plan(doubler()).packedLuma { _, reason -> fail(reason) }
    }

    /** Every version compiles, so the fallback for driver errors would not catch a wrong picture. */
    @Test fun staysUnpackedWhenThePositionMayChange() {
        fun refused(before: String, globals: String) =
            assertNull(plan(doubler(before = before, globals = globals)).packedLuma(), "$globals / $before")
        refused("TILE_SWAP(opos);", "#define TILE_SWAP(p) p.x ^= 2")
        refused("TILE_SWAP(pos);", "#define TILE_SWAP(p) p.x ^= 2")
        refused("TILE_SWAP;", "#define TILE_SWAP opos.x ^= 2")
        refused("SAME(opos).x ^= 2;", "#define SAME(p) p")
        refused("(opos).x ^= 2;", "")
        refused("swap(opos);", "void swap(inout ivec2 p) { p.x ^= 2; }")
        refused("swap(opos);", "#define REF inout\nvoid swap(REF ivec2 p) { p.x ^= 2; }")
        // Reading the position through a macro changes nothing.
        assertNotNull(plan(doubler(before = "r0.x += HALF(opos);", globals = "#define HALF(p) (float(p.x) * 0.5)")).packedLuma())
    }

    @Test fun ownVariablesMayEndLikeOurs() {
        assertNotNull(plan(doubler(before = "int local_pos = pos.x; r0.x += float(local_pos);")).packedLuma())
        val packed = assertNotNull(plan(asset("ravu-lite-r3.hook")).packedLuma())
        val writer = packed.passes[packed.passes.size - 2]
        assertEquals(ComputeLayout(32, 8, 32, 8), writer.pass.compute)
        // Its channels go down first, then right.
        val channels = Regex("""res\[(\d)]""").findAll(writer.pass.body.substringAfter("imageStore")).map { it.groupValues[1].toInt() }
        assertEquals(listOf(0, 2, 1, 3), channels.toList())
    }

    @Test fun staysUnpackedWhenSomeoneElseReadsLuma() {
        fun reader(hook: String) = "\n//!DESC reader\n//!HOOK $hook\n//!BIND HOOKED\n//!BIND LUMA\nvec4 hook() { return LUMA_tex(LUMA_pos); }\n"
        assertNull(plan(doubler(after = reader("LUMA"))).packedLuma())
        assertNull(plan(doubler(after = reader("CHROMA"))).packedLuma())
        assertNull(plan(doubler(after = reader("MAIN"))).packedLuma())
    }

    @Test fun otherGraphsStayAsTheyAre() {
        for (name in listOf("FSRCNNX_x2_8-0-4-1.glsl", "ArtCNN_C4F16.glsl", "KrigBilateral.glsl", "adaptive-sharpen.glsl", "Anime4K_Upscale_CNN_x2_S.glsl")) {
            assertNull(plan(asset(name)).packedLuma(), name)
        }
    }

    @Test fun mergeReadsLumaWithoutFiltering() {
        val body = plan(doubler()).passes.last().pass.body
        assertContains(body, "texelFetch(LUMA_raw, ivec2(gl_FragCoord.xy), 0).x")
        assertFalse("LUMA_tex(" in body)
    }
}
