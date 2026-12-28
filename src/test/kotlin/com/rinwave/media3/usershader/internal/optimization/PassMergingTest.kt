package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.gl.stages
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.estimateMemory
import com.rinwave.media3.usershader.internal.graph.estimateTraffic
import com.rinwave.media3.usershader.internal.graph.targetSlots
import kotlin.test.*

class PassMergingTest {
    private fun plan(source: String, w: Int = 640, h: Int = 360) = ShaderGraphPlanner.plan(
        UserShaderParser.parse(source), w, h, w * 2, h * 2, RuntimeCapabilities.ES31, emptyMap(),
    )
    private fun asset(name: String) = checkNotNull(javaClass.getResource("/usershader/$name")).readText()
    private fun pass(body: String, save: String = "MAIN", binds: String = "HOOKED", more: String = "") =
        "//!HOOK MAIN\n${binds.split(' ').joinToString("\n") { "//!BIND $it" }}\n//!SAVE $save\n//!DESC $save\n$more\n$body\n"
    private fun hook(expression: String) = "vec4 hook() { return $expression; }"
    private fun names(plan: GraphPlan) = plan.passes.map { it.pass.desc }
    private fun merged(vararg passes: String) = plan(passes.joinToString("\n")).merged()

    private fun refusals(vararg passes: String): List<Pair<String?, String>> = buildList {
        plan(passes.joinToString("\n")).merged { pass, reason -> add(pass?.pass?.desc to reason) }
    }

    private val left = pass(hook("HOOKED_texOff(vec2(-1, 0))"), "A")
    private val right = pass(hook("HOOKED_texOff(vec2(1, 0))"), "B")
    private val blend = pass(hook("A_texOff(vec2(0, 1)) + B_texOff(vec2(0, 1))"), binds = "A B")

    @Test fun neighboursWithTheSameInputShareADraw() {
        val plan = merged(left, right, blend)
        assertEquals(listOf("A + B", "MAIN"), names(plan))
        val pair = plan.passes[0]
        assertEquals("A" to "B", pair.pass.save to pair.second?.save)
        assertEquals(listOf("HOOKED"), pair.pass.binds)
        assertEquals(listOf("A", "B"), pair.parts.map { it.pass.desc })
        assertNull(plan.passes[1].second)
    }

    @Test fun pointwiseReadBecomesAValue() {
        for (read in listOf("A_tex(A_pos)", "A_texOff(0)", "A_texOff( vec2(0.0, 0.0) )", "A_tex( A_pos ) * A_size.x * A_pt.y")) {
            val plan = merged(left, pass(hook("$read * 2.0"), binds = "A"))
            assertEquals(listOf("A + MAIN"), names(plan), read)
            assertEquals("MAIN", plan.passes[0].pass.save)
            assertNull(plan.passes[0].second)
            assertFalse(Regex("""\bA_""").containsMatchIn(plan.passes[0].pass.body), plan.passes[0].pass.body)
        }
    }

    @Test fun inPlaceChainReadsTheNewValueAndTheOldPicture() {
        val plan = merged(pass(hook("HOOKED_texOff(1)")), pass(hook("HOOKED_tex(HOOKED_pos).bgra")))
        assertEquals(1, plan.passes.size)
        assertEquals(listOf("HOOKED"), plan.passes[0].pass.binds)
        assertEquals(1, Regex("HOOKED_tex").findAll(plan.passes[0].pass.body).count())
    }

    @Test fun macrosThatReadInPlaceAreFollowed() {
        val body = "#define g (max(A_tex(A_pos), 0.0)) // A_tex(p)\n" + hook("g")
        assertEquals(1, merged(left, pass(body, binds = "A")).passes.size)
    }

    @Test fun valueStaysATextureWhenSomeoneElseReadsIt() {
        val plan = merged(left, pass(hook("A_texOff(0) + 1.0"), "B", "A"), blend)
        assertEquals("A" to "B", plan.passes[0].pass.save to plan.passes[0].second?.save)
        assertEquals(2, plan.passes.size)
    }

    @Test fun heavyPassesStaySeparate() {
        fun sum(reads: Int) = "#define go(x) (max(HOOKED_texOff(vec2(x, 1)), 0.0))\n" + hook((1..reads).joinToString(" + ") { "go($it)" })
        val passes = { second: Int -> plan(listOf(pass(sum(25), "A"), pass(sum(second), "B"), blend).joinToString("\n")) }
        assertEquals(2, passes(25).merged().passes.size)
        assertEquals(3, passes(26).merged().passes.size)
        assertEquals(2, passes(26).merged(PassMerging.fastReads("Adreno (TM) 730")).passes.size)
        assertEquals(3, passes(48).merged(PassMerging.fastReads("Adreno (TM) 730")).passes.size)
        assertEquals(3, passes(26).merged(PassMerging.fastReads("Mali-G715")).passes.size)
    }

    @Test fun passesThatKeepManyTexelsStaySeparate() {
        fun keep(texels: Int) = "vec4 hook() {\n" + (1..texels).joinToString("\n") { "vec4 s$it = HOOKED_texOff(vec2($it, 1));" } +
            "\nreturn ${(1..texels).joinToString(" + ") { "s$it" }};\n}"
        assertEquals(2, merged(pass(keep(8), "A"), pass(keep(8), "B"), blend).passes.size)
        assertEquals(3, merged(pass(keep(8), "A"), pass(keep(9), "B"), blend).passes.size)
    }

    @Test fun staysSeparateWithoutProof() {
        fun apart(why: String, vararg passes: String) =
            assertEquals(passes.size, merged(*passes).passes.size, why)
        fun chain(why: String, body: String) = apart(why, left, pass(body, binds = "A"))
        chain("neighbour", hook("A_texOff(1)"))
        chain("position in a variable", "vec4 hook() { vec2 p = A_pos; return A_tex(p); }")
        chain("raw sampler", hook("texelFetch(A_raw, ivec2(0), 0)"))
        chain("sampler name", hook("texture(A, A_pos)"))
        chain("gather", hook("A_gather(A_pos, 0)"))
        chain("derivative", hook("fwidth(A_texOff(0))"))
        chain("discard", "vec4 hook() { if (A_texOff(0).r > 0.5) discard; return vec4(1.0); }")
        chain("random", hook("A_texOff(0) * random"))
        chain("extension", "#extension GL_OES_foo : enable\n" + hook("A_texOff(0)"))
        chain("pasting", "#define g(n) n##_texOff(0)\n" + hook("g(A)"))
        chain("own uniform", "uniform float x;\n" + hook("A_texOff(0) * x"))
        apart("size", left, pass(hook("HOOKED_texOff(1)"), "B", more = "//!WIDTH HOOKED.w 2 /"), blend)
        apart("offset", left, pass(hook("A_texOff(0)"), binds = "A", more = "//!OFFSET 0.5 0.5"))
        val table = "//!TEXTURE L\n//!SIZE 1 1\n//!FORMAT rgba8\n//!FILTER NEAREST\n00000000\n"
        assertEquals(3, merged(left, pass(hook("L_tex(vec2(0.5))"), "B", "L"), blend, table).passes.size, "nothing shared")
    }

    @Test fun everySeparatePassHasItsReason() {
        assertEquals(listOf<Pair<String?, String>>("MAIN" to "it may read A at other pixels than its own"), refusals(left, right, blend))
        assertEquals("it may read A at other pixels than its own", refusals(left, pass(hook("A_texOff(1)"), binds = "A")).single().second)
        assertEquals("their sizes differ", refusals(left, pass(hook("HOOKED_texOff(1)"), "B", more = "//!WIDTH HOOKED.w 2 /"), blend).first().second)
        val doubled = plan(asset("FSRCNNX_x2_8-0-4-1.glsl"))
        var refused = 0
        assertEquals(doubled.merged { _, _ -> refused++ }.passes.size - 1, refused)
        val chain = List(5) { pass(hook("HOOKED_texOff(0) * 0.5")) }.toTypedArray()
        assertEquals(listOf("a draw takes at most 4 passes"), refusals(*chain).map { it.second })
    }

    @Test fun atMostTwoOutputs() {
        val third = pass(hook("HOOKED_texOff(2)"), "C")
        val end = pass(hook("A_texOff(1) + B_texOff(1) + C_texOff(1)"), binds = "A B C")
        assertEquals(listOf("A + B", "C", "MAIN"), names(merged(left, right, third, end)))
    }

    @Test fun helpersAndMacrosOfEachPassStayItsOwn() {
        fun body(n: Int) = "#define K $n.0\n#define g(a) (HOOKED_texOff(a) * K)\nconst vec3 w = vec3($n.0);\nfloat f(vec4 v) { return dot(v.rgb, w); }\n" +
            hook("vec4(f(g($n)), 0.0, 0.0, 1.0)")
        val pair = merged(pass(body(1), "A"), pass(body(2), "B"), blend).passes[0]
        assertEquals(2, pair.parts.size)
        for (name in listOf("K", "g", "w", "f", "hook")) for (part in 0..1) assertContains(pair.pass.body, "mg${part}_$name")
        assertEquals(1, Regex("""\bhook\s*\(""").findAll(pair.pass.body).count())
        assertFalse(Regex("""#define (K|g)\b""").containsMatchIn(pair.pass.body))
        assertContains(pair.pass.body, "v.rgb")
    }

    @Test fun bothOutputsAreDeclared() {
        val doc = UserShaderParser.parse(listOf(left, right, blend).joinToString("\n"))
        val pair = plan(listOf(left, right, blend).joinToString("\n")).merged().passes[0]
        val source = pair.stages(doc, RuntimeCapabilities.ES31, emptyMap()).last().text
        assertContains(source, "layout(location = 0) out vec4 frag_out;")
        assertContains(source, "layout(location = 1) out vec4 frag_second;")
        assertTrue(source.indexOf("frag_out = hook();") < source.indexOf("frag_second = "))
    }

    @Test fun fsrcnnxMergesAsMeasured() {
        val names = names(plan(asset("FSRCNNX_x2_8-0-4-1.glsl")).merged())
        assertEquals(
            listOf(
                "<extract-luma>", "<extract-chroma>", "feature map 1 + feature map 2", "mapping 1_1 + mapping 1_2",
                "mapping 2_1 + mapping 2_2", "mapping 3_1 + mapping 3_2",
                "mapping 4_1 + mapping 4_2 + sub-band residuals 1 + sub-band residuals 2",
                "sub-pixel convolution 1", "aggregation + <merge-planes>",
            ), names,
        )
    }

    /** Pictures of these prove nothing about merging. A device test needs a shader that does merge. */
    @Test fun otherAssetsHaveNothingToMerge() {
        for (name in listOf("Anime4K_Upscale_CNN_x2_S.glsl", "KrigBilateral.glsl", "SSimSuperRes.glsl", "ravu-r3.hook")) {
            val plan = plan(asset(name))
            var refused = 0
            assertEquals(plan, plan.merged { _, _ -> refused++ }, name)
            assertEquals(plan.passes.size - 1, refused, name)
        }
    }

    @Test fun splittingRestoresTheOriginalPasses() {
        val original = plan(asset("FSRCNNX_x2_8-0-4-1.glsl"))
        var plan = original.merged()
        while (true) plan = plan.split(plan.passes.firstOrNull { it.parts.isNotEmpty() } ?: break)
        assertEquals(original, plan)
    }

    @Test fun computePassesAreLeftAlone() {
        for (name in listOf("CuNNy-2x12-DS.glsl", "nnedi3-nns32-win8x4.hook")) {
            assertTrue(plan(asset(name)).merged().passes.none { step -> step.parts.any { it.pass.compute != null } }, name)
        }
    }

    @Test fun targetsOfAPairNeverAliasItsInputsOrEachOther() {
        val original = plan(asset("FSRCNNX_x2_8-0-4-1.glsl"))
        val plan = original.merged()
        val slots = plan.targetSlots()
        val n = plan.passes.size
        assertEquals(2 * n, slots.size)
        val writers = mutableMapOf<String, Int>()
        for ((i, step) in plan.passes.withIndex()) {
            val own = listOfNotNull(slots[i], step.second?.let { slots[n + i] })
            assertEquals(own.distinct(), own)
            val read = step.pass.binds.mapNotNull { writers[ShaderGraphPlanner.canonicalStage(it, step.stage)] }
            assertTrue(own.none { it in read }, step.pass.desc)
            writers[ShaderGraphPlanner.canonicalStage(step.pass.save, step.stage)] = slots[i]
            step.second?.let { writers[ShaderGraphPlanner.canonicalStage(it.save, step.stage)] = slots[n + i] }
        }
        assertTrue(plan.estimateTraffic().bytesPerFrame < original.estimateTraffic().bytesPerFrame)
        val document = UserShaderParser.parse(asset("FSRCNNX_x2_8-0-4-1.glsl"))
        assertTrue(
            plan.estimateMemory(slots, document, emptySet()).targetBytes <=
                original.estimateMemory(original.targetSlots(), document, emptySet()).targetBytes,
        )
    }
}
