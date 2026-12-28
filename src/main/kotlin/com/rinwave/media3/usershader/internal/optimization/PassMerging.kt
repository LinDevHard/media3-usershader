package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.glsl.GlslTokens
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.OnRefused
import com.rinwave.media3.usershader.internal.graph.PlannedPass
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.ShaderStages

/** The second texture that a merged pass writes: its name and the variable with its value. */
internal data class SecondOutput(val save: String, val value: String)

/**
 * Draws neighbouring fragment passes at once, which saves reads and writes of intermediate textures:
 *
 * - Passes that read the same textures write two targets in one draw.
 * - A pass that reads an earlier one only at its own pixel gets the value directly. The texture
 *   between them is not needed if nobody else reads it.
 *
 * On FSRCNNX x2 8-0-4-1 this saves about 15 % on Mali-G715 and 25 % on Adreno 730. A pass stays
 * separate unless its source proves that the merged one computes the same. Heavy passes stay
 * separate too, because a shader that runs out of registers loses more than merging saves.
 * [onRefused] gets every pass that is not drawn together with the one before it.
 */
internal fun GraphPlan.merged(maxReads: Int = PassMerging.READS, onRefused: OnRefused = { _, _ -> }): GraphPlan {
    val merging = PassMerging(this, maxReads)
    val result = mutableListOf<PlannedPass>()
    var index = 0
    while (index < passes.size) {
        merging.refusal = null
        val length = (minOf(PassMerging.MAX_PASSES, passes.size - index) downTo 2)
            .firstOrNull { merging.merge(index, it)?.also(result::add) != null }
        if (length == null) result += passes[index]
        index += length ?: 1
        // The last attempt that failed was one pass longer than what is drawn now.
        if (index < passes.size) onRefused(passes[index], merging.refusal ?: "a draw takes at most ${PassMerging.MAX_PASSES} passes")
    }
    return copy(passes = result)
}

/** Puts back the passes that [step] was made of. */
internal fun GraphPlan.split(step: PlannedPass): GraphPlan =
    copy(passes = passes.flatMap { if (it === step) it.parts else listOf(it) })

internal class PassMerging(plan: GraphPlan, private val maxReads: Int) {
    private val passes = plan.passes
    /** For every pass, the pass that wrote each slot it reads. */
    private val producers = mutableListOf<Map<String, Int>>()
    private val lastUse = IntArray(passes.size) { -1 }
    private val sources = arrayOfNulls<Source>(passes.size)
    /** What [member] found, by first pass and pass. A longer run repeats the shorter ones. */
    private val members = mutableMapOf<Pair<Int, Int>, Member?>()
    private val textureReads = mutableMapOf<String, Boolean>()
    /** Why the latest [merge] that returned null did so. */
    var refusal: String? = null
    private val eligible = passes.map { !unsupported.containsMatchIn(it.pass.body) }

    init {
        val writers = mutableMapOf<String, Int>()
        for ((index, step) in passes.withIndex()) {
            if (step.stage == ShaderStages.POST && ShaderStages.POST !in writers) {
                writers[ShaderStages.MAIN]?.let { writers[ShaderStages.POST] = it }
            }
            val read = step.pass.binds.map { slot(it, step) }.mapNotNull { name -> writers[name]?.let { name to it } }.toMap()
            producers += read
            read.values.forEach { lastUse[it] = index }
            writers[slot(step.pass.save, step)] = index
        }
        (writers[plan.presentSlot] ?: writers[ShaderStages.MAIN])?.let { lastUse[it] = passes.size }
    }

    private fun slot(name: String, step: PlannedPass) = ShaderGraphPlanner.canonicalStage(name, step.stage)

    private fun refuse(reason: String): Nothing? = null.also { refusal = reason }

    /** The passes from [first] on as one, or null. */
    fun merge(first: Int, count: Int): PlannedPass? {
        val run = first until first + count
        val lead = passes[first]
        run.firstNotNullOfOrNull { obstacle(it, lead) }?.let { return refuse(it) }
        val outputs = run.filter { lastUse[it] >= first + count }
        if (outputs.size > MAX_OUTPUTS) return refuse("together they write more than $MAX_OUTPUTS textures that others read")
        // An unread pass would run for nothing, but then it is not worth a rule of its own.
        if (outputs.isEmpty() || run.any { lastUse[it] < 0 }) return refuse("nothing reads one of the results")

        val binds = linkedSetOf<String>()
        val slots = mutableSetOf<String>()
        val body = StringBuilder()
        var reads = 0
        var kept = 0
        for (i in run) body.append("vec4 ${value(i - first)};\n")
        for (i in run) {
            val step = passes[i]
            val inner = producers[i].filterValues { it >= first }
            val outer = step.pass.binds.filter { slot(it, step) !in inner }
            if (i > first && inner.isEmpty() && outer.none { slot(it, step) in slots }) return refuse("they share no input")
            // A missing member is looked for again, which also repeats its reason.
            val member = members.getOrPut(first to i) { member(i, first, inner) } ?: return null
            reads += member.source.work.reads
            kept += member.source.work.kept
            if (reads > maxReads) return refuse("together they read $reads texels, more than $maxReads")
            if (kept > MAX_KEPT) return refuse("together they keep $kept texels in variables, more than $MAX_KEPT")
            binds += outer
            slots += outer.map { slot(it, step) }
            body.append(member.isolated ?: return refuse("its names cannot be told apart safely")).append('\n')
        }
        if (binds.size > MAX_TEXTURES) return refuse("together they read more than $MAX_TEXTURES textures")
        body.append("vec4 hook() {\n")
        for (i in run) body.append("  ${value(i - first)} = mg${i - first}_hook();\n")
        body.append("  return ${value(outputs[0] - first)};\n}\n")
        return lead.copy(
            pass = lead.pass.copy(
                desc = run.joinToString(" + ") { passes[it].pass.desc },
                binds = binds.toList(),
                save = passes[outputs[0]].pass.save,
                body = body.toString(),
            ),
            second = outputs.getOrNull(1)?.let { SecondOutput(passes[it].pass.save, value(it - first)) },
            parts = run.map { passes[it] },
        )
    }

    /** [reads] of textures, macros included, and how many of them are [kept] in variables. */
    private class Work(val reads: Int, val kept: Int)

    private inner class Source(val text: String) {
        private val macros = mutableMapOf<String, MutableList<GlslTokens.Macro>>()
        private val tokens = GlslTokens.tokenize(text, macros)

        val work: Work by lazy {
            val costs = mutableMapOf<String, Int>()
            fun cost(name: String): Int = if (textureReads.getOrPut(name) { read.matches(name) }) 1 else costs[name] ?: macros[name]?.let { variants ->
                costs[name] = 0 // for a macro that names itself
                variants.maxOf { macro -> macro.names.sumOf(::cost) }.also { costs[name] = it }
            } ?: 0
            Work(
                reads = tokens.sumOf { cost(it.text) },
                kept = tokens.indices.count { i ->
                    tokens[i].text == "=" && (i + 1 until GlslTokens.expressionEnd(tokens, i + 1)).any { cost(tokens[it].text) > 0 }
                },
            )
        }

        /** Every global name and macro of the pass, or null when renaming them is not certain to work. */
        val declared: Set<String>? by lazy { declarations() }

        private fun declarations(): Set<String>? {
            val names = macros.keys.toMutableSet()
            if (names.any { it in runtimeNames }) return null
            var depth = 0
            for ((i, token) in tokens.withIndex()) {
                when (token.text) {
                    "(", "[", "{" -> depth++
                    ")", "]", "}" -> if (--depth < 0) return null
                }
                if (depth != 0 || !token.isName || i == 0) continue
                val before = tokens[i - 1]
                val declares = tokens.getOrNull(i + 1)?.text in declarators && (before.isName || before.text in setOf("]", ",", "}"))
                if (declares) names += token.text
            }
            if (depth != 0 || "hook" !in names) return null
            if (names.any { swizzle.matches(it) && Regex("""\.\s*$it\b""").containsMatchIn(text) }) return null
            return names
        }
    }

    /** The body of pass [index] in a run that starts at [first]. [inner] are the slots written inside the run. */
    private fun member(index: Int, first: Int, inner: Map<String, Int>): Member? {
        val step = passes[index]
        val source = sources[index] ?: Source(withoutComments(step.pass.body)).also { sources[index] = it }
        if (inner.isEmpty()) return Member(source, index - first)
        var text = source.text
        if (derivative.containsMatchIn(text)) return refuse("it uses derivatives of the previous result")
        for ((name, producer) in inner) {
            val symbols = (step.pass.binds + UserShaderParser.HOOKED + step.hook).distinct().filter { slot(it, step) == name }
            for (symbol in symbols) text = inlined(text, symbol, value(producer - first), step)
                ?: return refuse("it may read $symbol at other pixels than its own")
        }
        return Member(Source(text), index - first)
    }

    private inner class Member(val source: Source, part: Int) {
        /** The text with a prefix for everything it declares, or null when that is not certain to work. */
        val isolated: String? by lazy { source.declared?.let { renamed(source.text, it, "mg${part}_") } }
    }

    /** Why pass [index] cannot be in one draw with [lead], whatever they compute. */
    private fun obstacle(index: Int, lead: PlannedPass): String? = with(passes[index].pass) {
        val step = passes[index]
        when {
            compute != null -> "compute passes are never merged"
            offset != null -> "a pass has an //!OFFSET"
            step.outWidth != lead.outWidth || step.outHeight != lead.outHeight -> "their sizes differ"
            step.stage != lead.stage || step.hook != lead.hook -> "their hooks differ"
            parameters != lead.pass.parameters || parameterValues != lead.pass.parameterValues -> "their parameters differ"
            !eligible[index] -> "a pass uses GLSL that merging does not support"
            else -> null
        }
    }

    private fun value(part: Int) = "mg_value$part"

    /** [text] with [value] instead of reads of [symbol], or null when it reads anything but its own pixel. */
    private fun inlined(text: String, symbol: String, value: String, step: PlannedPass): String? {
        val name = Regex.escape(symbol)
        val size = "vec2(${step.outWidth}.0, ${step.outHeight}.0)"
        val result = text
            .replace(Regex("""\b${name}_tex\s*\(\s*${name}_pos\s*\)"""), value)
            .replace(Regex("""\b${name}_texOff\s*\(\s*$ZERO\s*\)"""), value)
            // [obstacle] gives both passes the same size.
            .replace(Regex("""\btexelFetch\s*\(\s*${name}_raw\s*,\s*ivec2\(gl_FragCoord\.xy\)\s*,\s*0\s*\)"""), value)
            .replace(Regex("""\b${name}_pos\b"""), "v_texcoord")
            .replace(Regex("""\b${name}_size\b"""), size)
            .replace(Regex("""\b${name}_pt\b"""), "(1.0 / $size)")
        return result.takeUnless { Regex("""\b$name(_(tex|texOff|raw|off|mul|rot|map|gather))?\b""").containsMatchIn(it) }
    }

    /** [text] with [prefix] before every word in [names] that does not follow a dot. */
    private fun renamed(text: String, names: Set<String>, prefix: String): String = buildString(text.length + 256) {
        var i = 0
        while (i < text.length) {
            val start = i
            while (i < text.length && isWord(text[i])) i++
            if (i == start) {
                append(text[i++])
                continue
            }
            val word = text.substring(start, i)
            if (word in names && text.getOrNull(start - 1) != '.') append(prefix)
            append(word)
        }
    }

    private fun isWord(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

    private fun withoutComments(text: String) = text.replace(comment, " ")

    companion object {
        const val MAX_PASSES = 4
        const val MAX_OUTPUTS = 2
        /** What every ES 3.0 driver offers to fragment shaders. */
        const val MAX_TEXTURES = 16
        /** Reads in one merged pass that pay off everywhere. With 72, Anime4K L gets 9 % slower on Mali-G715. */
        const val READS = 50
        /** Adreno 730 gains with 72 reads too, but from 82 on it may need five times as long. */
        private const val ADRENO_READS = 72
        /** Measured: RAVU keeps 32 and more texels at once, and merging makes it up to three times slower on Mali-G715. */
        const val MAX_KEPT = 16

        fun fastReads(renderer: String): Int = if ("Adreno" in renderer) ADRENO_READS else READS

        private const val NUMBER = """0(?:\.0*)?"""
        private const val ZERO = """(?:$NUMBER|i?vec2\s*\(\s*$NUMBER\s*(?:,\s*$NUMBER\s*)?\))"""
        private val comment = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        private val swizzle = Regex("""[xyzwrgbastpq]{1,4}""")
        private val declarators = setOf("(", "=", ";", ",", "[", "{")
        private val read = Regex("""\w+_(tex|texOff|gather)|texture\w*|texelFetch\w*""")
        private val derivative = Regex("""\b(dFdx|dFdy|fwidth)\b""")
        private val unsupported = Regex("""##|#\s*(extension|version|undef|pragma)|\b(discard|random|uniform|layout|buffer|shared|frag_out|gl_FragDepth)\b|\bmg\d*_""")
        private val runtimeNames = setOf("linearize", "delinearize", "us_linearize", "us_delinearize", "v_texcoord", "frame")
    }
}
