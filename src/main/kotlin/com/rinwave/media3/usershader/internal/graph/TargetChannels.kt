package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.glsl.GlslTokens
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Token
import com.rinwave.media3.usershader.internal.parser.UserShaderPass

/** Where every write of a graph goes. Both arrays are indexed like the result of [targetSlots]. */
internal class TargetLayout(val slots: IntArray, val channels: IntArray) {
    /** Textures that hold less than four channels. */
    fun narrowCount(writes: Collection<Int>): Int = writes.filter { channels[it] < 4 }.distinctBy { slots[it] }.size
}

/**
 * Plans the targets, with `R16F` and `RG16F` instead of `RGBA16F` where [narrow] and the source allow it. A narrow
 * texture cannot be reused for a wide result, so a target goes back to `RGBA16F` where the graph would otherwise
 * need more memory than before. Without [reuse] every write has a texture of its own.
 */
internal fun GraphPlan.targetLayout(document: ShaderDocument, narrow: Boolean, direct: Boolean, reuse: Boolean = true): TargetLayout {
    val complete = completeWrites()
    val reusable = if (reuse) complete else complete.map { false }
    val plain = TargetLayout(targetSlots(complete = reusable), wideChannels())
    if (!narrow) return plain
    fun bytes(layout: TargetLayout) = estimateMemory(layout.slots, document, emptySet(), direct, layout.channels).targetBytes
    val limit = bytes(plain)
    val channels = neededChannels(document, complete)
    var best = TargetLayout(targetSlots(channels, reusable), channels)
    while (bytes(best) > limit) {
        best = channels.indices.filter { best.channels[it] < 4 }.map { write ->
            val wider = best.channels.copyOf().also { it[write] = 4 }
            TargetLayout(targetSlots(wider, reusable), wider)
        }.minByOrNull(::bytes)?.takeIf { bytes(it) < bytes(best) } ?: return plain
    }
    return best
}

internal fun GraphPlan.wideChannels() = IntArray(2 * passes.size) { 4 }

/**
 * How many channels of each write have to be stored: 1, 2 or 4. Two proofs count, and everything
 * else keeps four channels:
 *
 * - no pass that reads the texture uses more, by a swizzle, an index or a constructor such as `float(...)`;
 * - the writer returns `vec4(x, 0.0, 0.0, 1.0)` or `vec4(x, y, 0.0, 1.0)`. OpenGL ES gives the same
 *   constants for the channels that a texture does not have.
 *
 * Compute passes write through an image, and ES 3.1 has no `r16f` or `rg16f` images.
 */
internal fun GraphPlan.neededChannels(document: ShaderDocument, complete: List<Boolean> = completeWrites()): IntArray {
    val count = passes.size
    val read = IntArray(2 * count)
    val writers = mutableMapOf<String, Int>()
    for ((index, step) in passes.withIndex()) {
        if (step.stage == ShaderStages.POST && ShaderStages.POST !in writers) {
            writers[ShaderStages.MAIN]?.let { writers[ShaderStages.POST] = it }
        }
        fun slot(name: String) = ShaderGraphPlanner.canonicalStage(name, step.stage)
        val reader by lazy(LazyThreadSafetyMode.NONE) { TargetChannels.reader(step.pass, document) }
        for (name in step.pass.binds.map(::slot).distinct()) {
            val writer = writers[name] ?: continue
            // Its target is wide anyway.
            if (read[writer] == 4 || passes[writer % count].pass.compute != null) continue
            val symbols = (step.pass.binds + UserShaderParser.HOOKED + step.hook).distinct().filter { slot(it) == name }
            read[writer] = maxOf(read[writer], reader?.read(symbols) ?: 4)
        }
        writers[slot(step.pass.save)] = index
        step.second?.let { writers[slot(it.save)] = count + index }
    }
    (writers[presentSlot] ?: writers[ShaderStages.MAIN])?.let { read[it] = 4 }

    return IntArray(2 * count) { write ->
        val step = passes[write % count]
        if (step.pass.compute != null) return@IntArray 4
        val needed = if (read[write] <= 2) read[write] else {
            // Unwritten pixels would not hold the constants.
            if (complete[write % count]) TargetChannels.written(step.writer(write >= count), document) else 4
        }
        if (needed <= 2) needed.coerceAtLeast(1) else 4
    }
}

/** The pass as written whose result goes to the first or the [second] target. */
private fun PlannedPass.writer(second: Boolean): UserShaderPass {
    val save = if (second) checkNotNull(this.second).save else pass.save
    fun slot(name: String) = ShaderGraphPlanner.canonicalStage(name, stage)
    return parts.lastOrNull { slot(it.pass.save) == slot(save) }?.pass ?: pass
}

internal object TargetChannels {
    private val swizzles = listOf("xyzw", "rgba", "stpq")
    private val constructors = mapOf("float" to 1, "vec2" to 2, "vec3" to 3)
    private val sampling = setOf(
        "texture", "textureLod", "textureGrad", "textureOffset", "textureLodOffset", "textureGradOffset", "texelFetch", "texelFetchOffset",
    )
    private val zero = Regex("""0(\.0*)?|\.0+""")
    private val one = Regex("""1(\.0*)?""")
    private val brackets = mapOf(")" to "(", "]" to "[", "}" to "{")
    private val condition = Regex("""#\s*(if|elif|else|endif)""")

    /** A body and its macros, or null for source that the token rules below could misread. */
    fun reader(pass: UserShaderPass, document: ShaderDocument): Source? {
        if ("##" in pass.body) return null
        val macros = mutableMapOf<String, MutableList<GlslTokens.Macro>>()
        val tokens = GlslTokens.tokenize(pass.body, macros)
        // The next line continues this one, maybe in the middle of a name.
        if (tokens.any { it.text == "\\" }) return null
        val parameters = pass.parameters ?: document.params
        // A bracket inside a macro would hide where a call ends.
        if (macros.values.flatten().any { !balanced(it.body) }) return null
        if (parameters.any { parameter -> parameter.default.any { !it.isLetterOrDigit() && it !in "+-._ " } }) return null
        return Source(pass.body, tokens, macros.values.flatten(), parameters.map { it.default }.toSet(),
            macros.keys + parameters.flatMap { it.optionNames + it.name })
    }

    private fun balanced(body: List<String>): Boolean {
        val open = ArrayDeque<String>()
        for (text in body) {
            if (text in brackets.values) open.addLast(text)
            if (text in brackets && open.removeLastOrNull() != brackets[text]) return false
        }
        return open.isEmpty()
    }

    /** Names in [replaced] may mean something else once the preprocessor ran, such as one of [values]. */
    class Source(
        val text: String, val tokens: List<Token>, val macros: List<GlslTokens.Macro>, private val values: Set<String>, val replaced: Set<String>,
    ) {
        private val code = listOf(Reader(text, tokens, replaced)) +
            macros.map { macro -> Reader("", macro.body.map { Token(it, 0) }, replaced + macro.parameters) }

        /** The channels up to the last one that the pass can use of the texture that it calls [symbols]. */
        fun read(symbols: List<String>): Int {
            val names = symbols.flatMap { symbol -> listOf("", "_raw", "_tex", "_texOff", "_gather").map { symbol + it } }
            if (names.any { it in replaced || it in values }) return 4
            return code.maxOf { it.channels(symbols) }
        }
    }

    /** One stretch of code, see [Source]. */
    private class Reader(private val text: String, private val tokens: List<Token>, private val replaced: Set<String>) {
        private fun at(i: Int): String? = tokens.getOrNull(i)?.text

        fun channels(symbols: List<String>): Int {
            val samplers = symbols.flatMap { listOf(it, "${it}_raw") }.toSet()
            val reads = symbols.flatMap { listOf("${it}_tex", "${it}_texOff") }.toSet()
            val gathers = symbols.map { "${it}_gather" }.toSet()
            var most = 0
            for ((i, token) in tokens.withIndex()) {
                val used = when (token.text) {
                    in samplers -> sampled(i)
                    in reads -> if (at(i + 1) == "(") used(i, GlslTokens.closing(tokens, i + 1)) else 4
                    in gathers -> if (at(i + 1) == "(") gathered(i + 1, positional = 1) else 4
                    else -> 0
                }
                if (used == 4) return 4
                most = maxOf(most, used)
            }
            return most
        }

        /** The sampler at [i] has to be the first argument of a built-in function. */
        private fun sampled(i: Int): Int {
            val function = at(i - 2)
            if (at(i - 1) != "(" || at(i + 1) != "," || function in replaced) return 4
            return when (function) {
                in sampling -> used(i - 2, GlslTokens.closing(tokens, i - 1))
                "textureSize" -> 0
                "textureGather" -> gathered(i - 1, positional = 2)
                else -> 4
            }
        }

        /** The component is a literal after [positional] arguments, or missing and then the first channel. */
        private fun gathered(open: Int, positional: Int): Int {
            val close = GlslTokens.closing(tokens, open)
            if (!plain(open, close)) return 4
            var i = open
            repeat(positional) { i = GlslTokens.expressionEnd(tokens, i + 1) }
            if (i == close) return 1
            if (i + 2 != close) return 4
            return component(at(i + 1))
        }

        /** What becomes of the vector that the tokens from [first] to [last] compute. */
        private fun used(first: Int, last: Int): Int {
            var from = first
            var to = last
            while (true) {
                val channels = when (at(to + 1)) {
                    "." -> swizzle(at(to + 2)).also { to += 2 }
                    "[" -> if (at(to + 3) == "]") component(at(to + 2)).also { to += 3 } else 4
                    ")" -> {
                        val before = at(from - 2)
                        if (at(from - 1) != "(") return 4
                        from--
                        to++
                        if (before in constructors && before !in replaced) {
                            constructors.getValue(before!!).also { from-- }
                        } else if (before == null || before == ")" || before == "]" || tokens[from - 1].isName) {
                            4
                        } else {
                            continue
                        }
                    }
                    else -> 4
                }
                return if (plain(from, to)) channels else 4
            }
        }

        private fun swizzle(name: String?): Int {
            if (name == null || name in replaced) return 4
            val set = swizzles.find { set -> name.all { it in set } } ?: return 4
            return name.maxOf { set.indexOf(it) } + 1
        }

        private fun component(literal: String?): Int = literal?.toIntOrNull()?.takeIf { it in 0..3 }?.plus(1) ?: 4

        /** A directive is not a token, but code after it may belong to another branch. */
        private fun plain(from: Int, to: Int) = '#' !in text.substring(tokens[from].start, tokens[to].start)
    }

    /**
     * Whether every branch of the preprocessor closes the brackets that it opens, and no others. Only then a
     * bracket has the same partner whatever is compiled. Conditions in comments can only make this false.
     */
    private fun balancedBranches(source: Source): Boolean {
        val conditions = ArrayDeque<Int>()
        var depth = 0
        var next = 0
        fun readUntil(offset: Int): Boolean {
            while (next < source.tokens.size && source.tokens[next].start < offset) {
                val text = source.tokens[next++].text
                if (text in brackets.values) depth++
                if (text in brackets && --depth < (conditions.lastOrNull() ?: 0)) return false
            }
            return true
        }
        for (directive in condition.findAll(source.text)) {
            if (!readUntil(directive.range.first)) return false
            val kind = directive.groupValues[1]
            if (kind == "if") {
                conditions.addLast(depth)
            } else {
                if (conditions.lastOrNull() != depth) return false
                if (kind == "endif") conditions.removeLast()
            }
        }
        return readUntil(source.text.length) && conditions.isEmpty() && depth == 0
    }

    /**
     * The channels that [pass] fills with something else than what a texture without them returns. The preprocessor
     * does not run here, so every `hook` in the source has to be a definition that is understood, in all branches.
     */
    fun written(pass: UserShaderPass, document: ShaderDocument): Int {
        val source = reader(pass, document) ?: return 4
        val tokens = source.tokens
        if (listOf("vec4", "hook", "return").any { it in source.replaced }) return 4
        if (source.macros.any { "return" in it.body || "hook" in it.body } || !balancedBranches(source)) return 4
        fun at(i: Int) = tokens.getOrNull(i)?.text
        val hooks = tokens.indices.filter { at(it) == "hook" }.map { i ->
            if (at(i - 1) != "vec4" || at(i + 1) != "(") return 4
            (GlslTokens.closing(tokens, i + 1) + 1).also { if (at(it) != "{") return 4 }
        }
        var most = 0
        for (open in hooks) {
            for (i in open..GlslTokens.closing(tokens, open)) if (at(i) == "return") {
                val end = if (at(i + 1) == "vec4" && at(i + 2) == "(") GlslTokens.closing(tokens, i + 2) else return 4
                if (at(end + 1) != ";" || '#' in source.text.substring(tokens[i].start, tokens[end].start)) return 4
                most = maxOf(most, constructed(tokens, i + 2, end))
            }
        }
        return if (most == 0) 4 else most
    }

    /** `x, 0, 0, 1`, `x, y, 0, 1` or `xy, 0, 1`. GLSL rejects arguments that do not fit, so four are scalars. */
    private fun constructed(tokens: List<Token>, open: Int, close: Int): Int {
        val arguments = mutableListOf<String>()
        var i = open + 1
        while (i < close) {
            val end = GlslTokens.expressionEnd(tokens, i)
            // Only literals matter, and those are one token.
            arguments += if (end == i + 1) tokens[i].text else ""
            i = end + 1
        }
        if (arguments.size !in 3..4 || !one.matches(arguments.last()) || !zero.matches(arguments[arguments.size - 2])) return 4
        return if (arguments.size == 4 && zero.matches(arguments[1])) 1 else 2
    }
}
