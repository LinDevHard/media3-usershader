package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.optimization.merged
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TargetChannelsTest {
    private val any = "vec4 hook() { return HOOKED_texOff(1); }"

    private fun pass(body: String, save: String = "MAIN", binds: String = "HOOKED", extra: String = "") =
        "//!HOOK MAIN\n${binds.split(' ').joinToString("") { "//!BIND $it\n" }}//!SAVE $save\n$extra$body\n"

    private fun plan(source: String, w: Int = 64, h: Int = 32): Pair<GraphPlan, ShaderDocument> {
        val document = UserShaderParser.parse(source)
        return ShaderGraphPlanner.plan(document, w, h, w * 2, h * 2, RuntimeCapabilities.ES31) to document
    }

    private fun channels(source: String): List<Int> = plan(source).let { (plan, document) ->
        plan.neededChannels(document).take(plan.passes.size)
    }

    /** What a pass with [body] needs of the texture `A`. */
    private fun read(body: String, extra: String = "", header: String = "") =
        channels(header + pass(any, "A") + pass(body, binds = "HOOKED A", extra = extra)).first()

    private fun hook(value: String, globals: String = "") = "$globals\nvec4 hook() { return vec4($value); }"

    @Test fun countsTheChannelsThatReadersUse() {
        for ((value, expected) in mapOf(
            "A_tex(A_pos).x" to 1,
            "A_texOff(vec2(1, 0)).r" to 1,
            "float(A_texOff(0))" to 1,
            "(A_texOff(0)).x" to 1,
            "2.0 * ((A_texOff(0)))[0]" to 1,
            "texelFetch(A_raw, ivec2(3), 0).xxx, 1.0" to 1,
            "textureLod(A, A_pos, 0.0).x" to 1,
            "A_gather(A_pos, 0)" to 1,
            "textureGather(A_raw, A_pos)" to 1,
            "A_size, A_pt" to 1,
            "vec2(textureSize(A_raw, 0)), 0.0, 1.0" to 1,
            "A_texOff(0).xy, A_texOff(1).yx" to 2,
            "A_texOff(0).x + A_texOff(1).g" to 2,
            "vec2(A_texOff(0)), 0.0, 1.0" to 2,
            "A_gather(A_pos, 1)" to 2,
            "A_texOff(0).xyz, 1.0" to 4,
            "A_texOff(0).a" to 4,
            "A_texOff(0)" to 4,
            "length(A_texOff(0))" to 4,
            "A_texOff(0) * 2.0" to 4,
            "A_gather(A_pos, 2)" to 4,
        )) assertEquals(expected, read(hook(value)), value)
    }

    @Test fun keepsAllChannelsWhenTheSourceIsUnclear() {
        for ((body, why) in mapOf(
            hook("f(A_raw)", "vec4 f(sampler2D s) { return texture(s, vec2(0.5)); }") to "a sampler argument",
            hook("L(A_pos).x", "#define L A_tex") to "an alias",
            hook("L(x)", "#define L(x) A_tex(A_pos).x") to "a swizzle that is a macro parameter",
            hook("A_tex(A_pos).x", "#define x w") to "a swizzle that is a macro",
            hook("float(A_tex(A_pos))", "#define float") to "a constructor that is a macro",
            hook("A_tex(A_pos END + vec4(1).x", "#define END )") to "a bracket in a macro",
            hook("A_tex(A_pos).x", "#define A_tex(p) texture(A_raw, p).wwww") to "a replaced function",
            hook("P(A).x", "#define P(n) n##_tex(n##_pos)") to "a pasted name",
            hook("A_gather(A_pos, c)", "const int c = 3;") to "an unknown component",
            "vec4 hook() { return A_tex(A_pos)\n#ifdef Q\n.xxxx\n#endif\n; }" to "a directive before the swizzle",
        )) assertEquals(4, read(body), why)
        val parameter = "//!PARAM x\n//!TYPE DEFINE\nw\n\n"
        assertEquals(4, read(hook("A_tex(A_pos).x"), header = parameter))
    }

    @Test fun readsMacros() {
        assertEquals(1, read(hook("L(1)", "#define L(o) (A_texOff(o).x)")))
        assertEquals(2, read(hook("L(1), L(2)", "#define L(o) \\\n  A_texOff(o).xy")))
        assertEquals(4, read(hook("L(1)", "#define L(o) (A_texOff(o))")))
    }

    @Test fun everyReaderCountsUntilTheNextWrite() {
        val x = hook("A_texOff(0).x")
        val all = hook("A_texOff(0)")
        assertEquals(4, channels(pass(any, "A") + pass(x, "B", "A") + pass(all, "C", "A") + pass(x, binds = "A B C"))[0])
        assertEquals(listOf(1, 4), channels(pass(any, "A") + pass(x, "A", "A") + pass(all, binds = "A")).take(2))
        // The hook has two names.
        assertEquals(4, channels(pass(any) + pass("vec4 hook() { return vec4(HOOKED_texOff(0).x) + MAIN_texOff(0); }"))[0])
        // The present pass shows all colours.
        assertEquals(listOf(4), channels(pass(hook("HOOKED_texOff(0).x"))))
    }

    @Test fun constantsThatTheFormatAddsNeedNoChannel() {
        fun written(body: String) = channels(pass(body, "A") + pass(hook("A_texOff(0)"), binds = "A"))[0]
        for ((value, expected) in mapOf(
            "HOOKED_texOff(0).r, 0.0, 0.0, 1.0" to 1, "f(vec2(1, 2)), 0, 0, 1" to 1,
            "HOOKED_texOff(0).rg, 0.0, 1.0" to 2, "0.5, 0.25, 0., 1." to 2,
            "0.5, 0.0, 0.0, 0.0" to 4, "0.5, 0.0, 0.1, 1.0" to 4, "HOOKED_texOff(0).rgb, 1.0" to 4, "0.0, 1.0" to 4,
        )) assertEquals(expected, written(hook(value, "float f(vec2 v) { return v.x; }")), value)
        assertEquals(4, written("vec4 hook() { if (HOOKED_pos.x > 0.5) return HOOKED_texOff(0); return vec4(1.0, 0.0, 0.0, 1.0); }"))
        assertEquals(4, written("vec4 hook() { if (HOOKED_pos.x > 0.5) discard; return vec4(1.0, 0.0, 0.0, 1.0); }"))
        assertEquals(4, written("vec4 hook() { return vec4(0.5, 0.0, 0.0,\n#ifdef Q\n 0.0\n#else\n 1.0\n#endif\n); }"))
    }

    /** Whatever branch or macro the driver takes, no channel that it writes may be missing. */
    @Test fun everyDeclarationOfTheHookCounts() {
        fun written(body: String) = channels(pass(body, "A") + pass(hook("A_texOff(0)"), binds = "A"))[0]
        val red = "return vec4(1.0, 0.0, 0.0, 1.0);"
        val green = "return vec4(0.0, 1.0, 0.0, 1.0);"
        val blue = "return vec4(0.0, 0.0, 1.0, 1.0);"
        fun branches(first: String, second: String) = "#ifdef GL_ES\n$first\n#else\n$second\n#endif\n"
        for ((body, why) in mapOf(
            "#define COLOR vec4\n" + branches("COLOR hook() { $green }", "vec4 hook() { $red }") to "a macro as the type",
            "#define NAME hook\n" + branches("vec4 NAME() { $blue }", "vec4 hook() { $red }") to "a macro as the name",
            "#define HEAD vec4 hook()\n" + branches("HEAD { $blue }", "vec4 hook() { $red }") to "a macro as the head",
            "#define BODY(x) { x }\n" + branches("vec4 hook() BODY($blue)", "vec4 hook() { $red }") to "a macro as the body",
            branches("vec4 hook()", "vec4 hook(void)") + "{ $blue }\n" + "vec4 other() { $red }" to "two heads of one body",
            branches("vec4 hook() { $blue }", "vec4 hook() { $red }") to "a wide branch",
            "vec4 hook() {\n" + branches("if (HOOKED_pos.x > 2.0) {", "} {") + "$red }\n$blue }" to "branches with different brackets",
            "vec4 hook() {\n" + branches("{", "{ }") + "$red\n" + branches("}", "") + "$blue }" to "a bracket that only one branch opens",
            "vec4 hook() { if (HOOKED_pos.x > 2.0) $red retu\\\nrn vec4(0.0, 0.0, 1.0, 1.0); }" to "a name on two lines",
        )) assertEquals(4, written(body), why)
        // Branches that are clear still save memory.
        assertEquals(1, written(branches("vec4 hook() { $red }", "vec4 hook() { return vec4(0.5, 0.0, 0.0, 1.0); }")))
        assertEquals(2, written(branches("vec4 hook() { $green }", "vec4 hook() { $red }")))
        assertEquals(2, written("vec4 hook() {\n" + branches(green, "if (HOOKED_pos.x > 0.5) { $red }") + "$red }"))
    }

    @Test fun computeTargetsStayWide() {
        val compute = "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), vec4(1.0, 0.0, 0.0, 1.0)); }"
        assertEquals(4, channels(pass(compute, "A", extra = "//!COMPUTE 8 8\n") + pass(hook("A_texOff(0).x"), binds = "A"))[0])
    }

    @Test fun planesTakeOneAndTwoChannels() {
        val source = File("src/test/resources/usershader/FSRCNNX_x2_8-0-4-1.glsl").readText()
        val (plan, document) = plan(source, 1920, 1080)
        for (graph in listOf(plan, plan.merged())) {
            val layout = graph.targetLayout(document, narrow = true, direct = true)
            fun of(save: String) = graph.passes.indices.filter { graph.passes[it].pass.run { save == this.save || desc.startsWith(save) } }.map { layout.channels[it] }
            val planes = of("<extract-luma>") to of("<extract-chroma>")
            // With merged passes, a later one needs the wide texture that luma leaves behind.
            assertEquals(listOf(if (graph === plan) 1 else 4) to listOf(2), planes)
            // The upscaled luma, just before the planes are merged. Merging needs no texture for it.
            if (graph === plan) assertEquals(1, layout.channels[graph.passes.size - 2])
            fun bytes(layout: TargetLayout) = graph.estimateMemory(layout.slots, document, emptySet(), true, layout.channels).targetBytes
            val wide = graph.targetLayout(document, narrow = false, direct = true)
            assertTrue(bytes(layout) < bytes(wide))
            assertTrue(graph.estimateTraffic(true, layout.channels).bytesPerFrame < graph.estimateTraffic(true).bytesPerFrame)
        }
    }

    private fun step(save: String, binds: List<String> = listOf("HOOKED")) =
        PlannedPass(UserShaderParser.parse(pass(any)).passes.single().copy(save = save, binds = binds), "MAIN", "MAIN", 64, 32)

    @Test fun onlyTheSameFormatSharesATexture() {
        val chain = GraphPlan(listOf(step("MAIN"), step("MAIN"), step("A"), step("MAIN", listOf("A", "HOOKED"))), 64, 32, emptyList())
        val needed = intArrayOf(4, 4, 1, 4, 4, 4, 4, 4)
        assertContentEquals(intArrayOf(0, 1, 2, 0), chain.targetSlots(needed))
        assertEquals(1, needed[2])
        assertEquals(2, TargetLayout(intArrayOf(0, 1, 1, 3), intArrayOf(1, 2, 2, 4)).narrowCount((0..3).toList()))
    }

    @Test fun neverPlansMoreMemory() {
        for (file in File("src/test/resources").walk().filter { it.extension == "glsl" }) {
            val (plan, document) = plan(file.readText(), 1280, 720)
            for (graph in listOf(plan, plan.merged())) for (direct in listOf(false, graph.canRenderDirectly())) {
                fun bytes(narrow: Boolean) = graph.targetMemory(document, emptySet(), narrow, direct).targetBytes
                assertTrue(bytes(true) <= bytes(false), file.name)
            }
        }
    }
}
