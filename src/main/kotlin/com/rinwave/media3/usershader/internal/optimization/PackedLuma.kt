package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.glsl.GlslTokens
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Token
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.OnRefused
import com.rinwave.media3.usershader.internal.graph.PlannedPass
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.ShaderStages
import com.rinwave.media3.usershader.internal.graph.SyntheticPasses
import com.rinwave.media3.usershader.internal.parser.UserShaderPass

/**
 * Keeps the four pixels that a luma doubler computes per invocation in the channels of one texel.
 *
 * CuNNy and RAVU-Lite end with a compute pass that stores a 2x2 block as four RGBA16F texels and uses only their
 * red channel. The target gets a quarter of the size, and `<merge-planes>` picks the channel. The
 * values do not change. Returns null, and gives [onRefused] the reason, unless the source proves that:
 *
 * - every invocation writes exactly its own 2x2 block, in four stores next to each other;
 * - nothing in the pass depends on the size of the target;
 * - only `<merge-planes>` reads the result.
 *
 * The smaller target can still cost memory when the graph has a free one of the full size, so the
 * caller compares both plans.
 */
internal fun GraphPlan.packedLuma(onRefused: OnRefused = { _, _ -> }): GraphPlan? {
    fun refuse(pass: PlannedPass?, reason: String): Nothing? = null.also { onRefused(pass, reason) }
    val merge = passes.indexOfLast { SyntheticPasses.isPlaneMerge(it.pass) }
    if (merge < 0) return refuse(null, "the graph does not process luma on its own")
    fun PlannedPass.slot(name: String) = ShaderGraphPlanner.canonicalStage(name, stage)
    val writer = (0 until merge).lastOrNull { passes[it].run { slot(pass.save) } == ShaderStages.LUMA }
        ?: return refuse(null, "no pass writes luma")
    val step = passes[writer]
    if ((writer + 1 until passes.size).any { i -> i != merge && passes[i].run { pass.binds.any { slot(it) == ShaderStages.LUMA } } }) {
        return refuse(step, "another pass reads its result")
    }
    val target = passes[merge]
    if (step.second != null || step.outWidth != target.outWidth || step.outHeight != target.outHeight) {
        return refuse(step, "it does not write one texture of the output size")
    }
    if (step.outWidth % 2 != 0 || step.outHeight % 2 != 0) return refuse(step, "its size is odd")
    val packed = PackedLuma.pack(step.pass) { onRefused(step, it) } ?: return null
    return copy(
        passes = passes.toMutableList().also {
            it[writer] = step.copy(pass = packed, outWidth = step.outWidth / 2, outHeight = step.outHeight / 2)
            it[merge] = target.copy(pass = target.pass.copy(body = SyntheticPasses.unpackingMerge(target.pass)))
        },
    )
}

internal object PackedLuma {
    private val assignments = setOf("=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=", "++", "--")

    /** [pass] with one store of four values instead of four stores, or null when that may change them. */
    fun pack(pass: UserShaderPass, onRefused: (String) -> Unit = {}): UserShaderPass? {
        fun refuse(reason: String): Nothing? = null.also { onRefused(reason) }
        val layout = pass.compute ?: return refuse("it is not a compute pass")
        val stores = ComputeCoverage.quadStores(pass.body, layout)
            ?: return refuse("its stores may not fill exactly one 2x2 block per invocation")
        val macros = mutableMapOf<String, MutableList<GlslTokens.Macro>>()
        val tokens = GlslTokens.tokenize(stores.source, macros)
        // The new store uses these names.
        if (listOf("ivec2", "gl_GlobalInvocationID").any { it in macros }) return refuse("a macro replaces a name that packing needs")
        if ("##" in stores.source || tokens.count { it.text == "out_image" } != 4) {
            return refuse("it uses out_image outside of four plain stores")
        }
        // These read the size of `out_image`. A shader may call its own variables `local_pos`.
        val sized = (pass.binds + UserShaderParser.HOOKED + pass.hooks).flatMap { listOf("${it}_pos", "${it}_texOff") } + "imageSize"
        (tokens.map { it.text } + macros.values.flatten().flatMap { it.body }).firstOrNull { it in sized }
            ?.let { return refuse("$it depends on the size of the target") }

        val values = arrayOfNulls<String>(4)
        var next = tokens.indexOfFirst { it.start == stores.starts.first() }
        val from = tokens[next].start
        for ((k, start) in stores.starts.withIndex()) {
            // The stores follow each other, so moving a value past the others cannot change it.
            if (tokens.getOrNull(next)?.start != start) return refuse("something stands between its stores")
            val value = redValue(tokens, next, macros, pass.binds)
                ?: return refuse("a stored value is not a plain vec4 without side effects")
            values[stores.channels[k]] = stores.source.substring(tokens[value.first].start, tokens[value.last + 1].start).trim()
            val close = GlslTokens.closing(tokens, next + 1)
            if (tokens.getOrNull(close + 1)?.text != ";") return refuse("a store is part of a larger statement")
            next = close + 2
        }
        val end = tokens[next - 1].start + 1
        // A directive between the stores is not a token.
        if ('#' in stores.source.substring(from, end)) return refuse("a directive stands between its stores")
        // Exactly one value per channel, because the four stores fill the block.
        val list = values.map { it ?: return refuse("two stores write the same pixel") }.joinToString(",\n        ")
        val store = "imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), vec4(\n        $list));"
        return pass.copy(
            body = stores.source.replaceRange(from, end, store),
            compute = layout.copy(blockWidth = layout.threadsWidth, blockHeight = layout.threadsHeight),
        )
    }

    /** The tokens of `x` in `imageStore(out_image, position, vec4(x, y, z, w))` at [at]. */
    private fun redValue(
        tokens: List<Token>, at: Int, macros: Map<String, List<GlslTokens.Macro>>, binds: List<String>,
    ): IntRange? {
        val close = GlslTokens.closing(tokens, at + 1)
        val constructor = GlslTokens.expressionEnd(tokens, at + 4) + 1
        if ("vec4" in macros || tokens.getOrNull(constructor)?.text != "vec4" || tokens.getOrNull(constructor + 1)?.text != "(") return null
        if (GlslTokens.closing(tokens, constructor + 1) + 1 != close) return null
        // Four arguments are four scalars.
        val ends = mutableListOf<Int>()
        var i = constructor + 2
        while (i < close) {
            i = GlslTokens.expressionEnd(tokens, i)
            ends += i++
        }
        if (ends.size != 4) return null
        for (k in at + 2 until close) {
            val text = tokens[k].text
            if (text in assignments || text in macros && !GlslTokens.isType(text, macros)) return null
            // A function of the shader could change what the next value reads.
            val called = tokens[k].isName && tokens.getOrNull(k + 1)?.text == "("
            if (called && !GlslTokens.isType(text, macros) && binds.none { text == "${it}_tex" }) return null
        }
        return (constructor + 2 until ends[0]).takeIf { !it.isEmpty() }
    }
}
