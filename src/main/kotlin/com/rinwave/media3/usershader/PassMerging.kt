package com.rinwave.media3.usershader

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
 */
internal fun GraphPlan.merged(maxReads: Int = PassMerging.READS): GraphPlan {
    val merging = PassMerging(this, maxReads)
    val result = mutableListOf<PlannedPass>()
    var index = 0
    while (index < passes.size) {
        val length = (minOf(PassMerging.MAX_PASSES, passes.size - index) downTo 2)
            .firstOrNull { merging.merge(index, it)?.also(result::add) != null }
        if (length == null) result += passes[index]
        index += length ?: 1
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
    private val clean = arrayOfNulls<String>(passes.size)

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

    /** The passes from [first] on as one, or null. */
    fun merge(first: Int, count: Int): PlannedPass? {
        val members = first until first + count
        val lead = passes[first]
        if (members.any { !fits(passes[it], lead) }) return null
        val outputs = members.filter { lastUse[it] >= first + count }
        if (outputs.size !in 1..MAX_OUTPUTS) return null
        // An unread pass would run for nothing, but then it is not worth a rule of its own.
        if (members.any { lastUse[it] < 0 }) return null

        val binds = linkedSetOf<String>()
        val slots = mutableSetOf<String>()
        val body = StringBuilder()
        var reads = 0
        var kept = 0
        for (i in members) body.append("vec4 ${value(i - first)};\n")
        for (i in members) {
            val step = passes[i]
            val inner = producers[i].filterValues { it >= first }
            val outer = step.pass.binds.filter { slot(it, step) !in inner }
            if (i > first && inner.isEmpty() && outer.none { slot(it, step) in slots }) return null
            var text = clean[i] ?: withoutComments(step.pass.body).also { clean[i] = it }
            if (inner.isNotEmpty() && derivative.containsMatchIn(text)) return null
            for ((name, producer) in inner) {
                val symbols = (step.pass.binds + UserShaderParser.HOOKED + step.hook).distinct().filter { slot(it, step) == name }
                for (symbol in symbols) text = inlined(text, symbol, value(producer - first), step) ?: return null
            }
            val work = work(text)
            reads += work.reads
            kept += work.kept
            if (reads > maxReads || kept > MAX_KEPT) return null
            binds += outer
            slots += outer.map { slot(it, step) }
            body.append(isolated(text, i - first) ?: return null).append('\n')
        }
        if (binds.size > MAX_TEXTURES) return null
        body.append("vec4 hook() {\n")
        for (i in members) body.append("  ${value(i - first)} = mg${i - first}_hook();\n")
        body.append("  return ${value(outputs[0] - first)};\n}\n")
        return lead.copy(
            pass = lead.pass.copy(
                desc = members.joinToString(" + ") { passes[it].pass.desc },
                binds = binds.toList(),
                save = passes[outputs[0]].pass.save,
                body = body.toString(),
            ),
            second = outputs.getOrNull(1)?.let { SecondOutput(passes[it].pass.save, value(it - first)) },
            parts = members.map { passes[it] },
        )
    }

    /** [reads] of textures, macros included, and how many of them are [kept] in variables. */
    private class Work(val reads: Int, val kept: Int)

    private fun work(text: String): Work {
        val macros = mutableMapOf<String, MutableList<GlslTokens.Macro>>()
        val tokens = GlslTokens.tokenize(text, macros)
        val costs = mutableMapOf<String, Int>()
        fun cost(name: String): Int = if (read.matches(name)) 1 else costs[name] ?: macros[name]?.let { variants ->
            costs[name] = 0 // for a macro that names itself
            variants.maxOf { macro -> macro.names.sumOf(::cost) }.also { costs[name] = it }
        } ?: 0
        return Work(
            reads = tokens.sumOf { cost(it.text) },
            kept = tokens.indices.count { i ->
                tokens[i].text == "=" && (i + 1 until GlslTokens.expressionEnd(tokens, i + 1)).any { cost(tokens[it].text) > 0 }
            },
        )
    }

    private fun fits(step: PlannedPass, lead: PlannedPass): Boolean = with(step.pass) {
        compute == null && offset == null && step.outWidth == lead.outWidth && step.outHeight == lead.outHeight &&
            step.stage == lead.stage && step.hook == lead.hook &&
            parameters == lead.pass.parameters && parameterValues == lead.pass.parameterValues &&
            !unsupported.containsMatchIn(body)
    }

    private fun value(part: Int) = "mg_value$part"

    /** [text] with [value] instead of reads of [symbol], or null when it reads anything but its own pixel. */
    private fun inlined(text: String, symbol: String, value: String, step: PlannedPass): String? {
        val name = Regex.escape(symbol)
        val size = "vec2(${step.outWidth}.0, ${step.outHeight}.0)"
        val result = text
            .replace(Regex("""\b${name}_tex\s*\(\s*${name}_pos\s*\)"""), value)
            .replace(Regex("""\b${name}_texOff\s*\(\s*$ZERO\s*\)"""), value)
            .replace(Regex("""\b${name}_pos\b"""), "v_texcoord")
            .replace(Regex("""\b${name}_size\b"""), size)
            .replace(Regex("""\b${name}_pt\b"""), "(1.0 / $size)")
        return result.takeUnless { Regex("""\b$name(_(tex|texOff|raw|off|mul|rot|map|gather))?\b""").containsMatchIn(it) }
    }

    /** [text] with a prefix for everything it declares, or null when that is not certain to work. */
    private fun isolated(text: String, part: Int): String? {
        val macros = mutableMapOf<String, MutableList<GlslTokens.Macro>>()
        val tokens = GlslTokens.tokenize(text, macros)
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
        return text.replace(word) { if (it.value in names) "mg${part}_${it.value}" else it.value }
    }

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
        private val word = Regex("""(?<![\w.])[A-Za-z_]\w*""")
        private val swizzle = Regex("""[xyzwrgbastpq]{1,4}""")
        private val declarators = setOf("(", "=", ";", ",", "[", "{")
        private val read = Regex("""\w+_(tex|texOff|gather)|texture\w*|texelFetch\w*""")
        private val derivative = Regex("""\b(dFdx|dFdy|fwidth)\b""")
        private val unsupported = Regex("""##|#\s*(extension|version|undef|pragma)|\b(discard|random|uniform|layout|buffer|shared|frag_out|gl_FragDepth)\b|\bmg\d*_""")
        private val runtimeNames = setOf("linearize", "delinearize", "us_linearize", "us_delinearize", "v_texcoord", "frame")
    }
}
