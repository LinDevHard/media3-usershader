package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.internal.glsl.GlslTokens
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Macro
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Token
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.closing
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.edited
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.expressionEnd

/** [source] with the [precision] that it got. [refusal] tells why that is less than requested. */
internal class LoweredSource(val source: String, val precision: ComputePrecision, val refusal: String?)

/** [LoweredSource] of a pass in the running graph, without the text. */
internal class LoweredPass(val description: String, val precision: ComputePrecision, val refusal: String?)

/**
 * Lowers the convolutions of a compute pass to `mediump`, one declaration at a time.
 *
 * A convolution is a variable that sums at least [MIN_TERMS] products of a constant kernel and a
 * variable, such as `sum += mat4(0.1, …) * feature;`. A colour matrix has fewer. GLSL ES gives
 * literals no precision of their own, so a kernel follows the feature that it is multiplied by.
 *
 * A variable keeps `highp` when its value can reach a coordinate, an index, a comparison or a
 * function not known to be harmless, when it leaves its function, or when it is computed from
 * positions, sizes or integers. Every condition on a float starts with a comparison or a call.
 * The default precision never changes, so whatever the scan does not recognize stays `highp`.
 * Local variables are lowered for the whole convolution or not at all.
 */
internal object ConvolutionPrecision {

    /** `mediump`, except where the driver has real 16-bit types: those accept no qualifier. */
    const val QUALIFIER = "us_mediump"
    private const val FLOAT16 = "GL_EXT_shader_explicit_arithmetic_types_float16"
    private const val DEFINITION =
        "\n#ifdef $FLOAT16\n#define $QUALIFIER\n#else\n#define $QUALIFIER mediump\n#endif"
    private const val DEFAULT_PRECISION = "precision highp float;"

    private const val MIN_TERMS = 4
    private const val MACRO_DEPTH = 8

    private val floatType = Regex("""float(16_t)?|(f16)?vec[234]|(f16)?mat[234](x[234])?""")
    private val precisions = setOf("highp", "mediump", "lowp")
    private val assignments = setOf("=", "+=", "-=", "*=", "/=")

    private val comparisons = setOf("<", ">", "<=", ">=", "==", "!=")

    /** What ends an operand of a comparison, next to the brackets around it. */
    private val operandEnds = assignments + setOf(";", ",", "?", ":", "&&", "||", "&", "|", "^", "{", "}", "return")

    /** Functions whose result is as harmless as their arguments. `step` and `sign` jump, so rounding can flip them. */
    private val arithmetic = setOf("max", "min", "clamp", "dot", "abs", "mix")
    private val sampling = Regex("""texture\w*|texelFetch\w*|imageLoad|\w+_tex""")

    private class Declaration(val type: Token, val names: List<String>, val lowerable: Boolean, val shared: Boolean)

    private class Assignment(val target: String, val value: List<String>)

    /** The names in an expression. [exposed] are compared, returned, indices or arguments of unknown calls. */
    private class Uses(val direct: Set<String>, val exposed: Set<String>)

    fun apply(source: String, precision: ComputePrecision): String = lower(source, precision).source

    fun lower(source: String, precision: ComputePrecision): LoweredSource {
        if (precision == ComputePrecision.HIGH) return LoweredSource(source, precision, null)
        val macros = mutableMapOf<String, MutableList<Macro>>()
        val tokens = GlslTokens.tokenize(source, macros)
        val lowering = Scan(tokens, macros).lowering(precision)
        val edits = lowering.edits.toMutableMap()
        if (edits.values.any { it.second == "$QUALIFIER " }) {
            // The preamble puts this line after the extensions and before every declaration.
            edits[source.indexOf(DEFAULT_PRECISION) + DEFAULT_PRECISION.length] = 0 to DEFINITION
        }
        return LoweredSource(edited(source, edits), lowering.precision, lowering.refusal)
    }

    private class Lowering(val edits: Map<Int, Pair<Int, String>>, val precision: ComputePrecision, val refusal: String?)

    private class Scan(private val tokens: List<Token>, private val macros: Map<String, List<Macro>>) {
        private val text = tokens.map { it.text }
        private val declarations = declarations()
        private val assignments = assignments()
        private val floats = declarations.filter { isFloat(it.type.text) }.flatMap { it.names }.toSet()
        private val redeclared = declarations.flatMap { it.names }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

        /** Integers, uniforms and everything else a position or a size may come from. */
        private val positional = declarations.filter { !isFloat(it.type.text) }.flatMap { it.names }.toSet() + uniforms()

        fun lowering(precision: ComputePrecision): Lowering {
            val sums = mutableMapOf<String, Int>()
            val features = mutableSetOf<String>()
            for (assignment in assignments) {
                val multiplied = multiplicands(assignment.value).filter { it in floats }
                sums.merge(assignment.target, multiplied.size, Int::plus)
            }
            val accumulators = sums.filterValues { it >= MIN_TERMS }.keys
            for (assignment in assignments) {
                if (assignment.target in accumulators) features += multiplicands(assignment.value).filter { it in floats }
            }
            val shared = declarations.filter { it.shared }.flatMap { it.names }.toSet()
            for (assignment in assignments) {
                if (assignment.target in features) features += uses(assignment.value).direct.filter { it in shared && it in floats }
            }
            features -= accumulators

            val high = highOnly() + redeclared
            val lowerable = declarations.filter {
                it.lowerable && isFloat(it.type.text) && it.names.all { name -> name in features + accumulators && name !in high }
            }
            // A product in one precision and a sum in the other need a conversion for every term.
            // On Mali-G715 that made ArtCNN almost three times slower than `highp`.
            val kept = features + accumulators - lowerable.flatMap { it.names }.toSet()
            val whole = kept.isEmpty() && precision == ComputePrecision.MIXED
            val lowered = lowerable.filter { it.shared || whole }
            val reached = when {
                lowered.isEmpty() -> ComputePrecision.HIGH
                whole -> ComputePrecision.MIXED
                else -> ComputePrecision.MIXED_STORAGE
            }
            return Lowering(
                edits = lowered.associate { it.type.start to (0 to if (it.type.text in macros) "$QUALIFIER " else "mediump ") },
                precision = reached,
                refusal = when {
                    reached == precision -> null
                    accumulators.isEmpty() -> "it has no convolution"
                    kept.isNotEmpty() -> "highp is needed for ${kept.sorted().joinToString()}"
                    else -> "it keeps no feature maps in workgroup memory"
                },
            )
        }

        /** Names whose value may reach a position or a condition, or come from a position. */
        private fun highOnly(): Set<String> {
            val reaching = uses(text).exposed.toMutableSet()
            // The scan does not follow the arguments of a macro, so it must not hide a variable.
            macros.values.flatten().forEach { reaching += it.names }
            reaching += results()
            val coming = positional.toMutableSet()
            do {
                val before = reaching.size + coming.size
                for (assignment in assignments) {
                    if (assignment.target in reaching) reaching += names(assignment.value)
                    if (assignment.target !in coming && comesFromPosition(assignment.value, coming)) coming += assignment.target
                }
            } while (reaching.size + coming.size > before)
            return reaching + coming
        }

        private fun comesFromPosition(value: List<String>, coming: Set<String>, depth: Int = 0): Boolean {
            if (depth > MACRO_DEPTH) return true
            return uses(value).direct.any { name ->
                val replacements = macros[name]
                when {
                    name in coming || name.startsWith("gl_") -> true
                    name in floats || name in arithmetic || sampling.matches(name) || isFloat(name) -> false
                    replacements != null -> replacements.any { comesFromPosition(it.body, coming, depth + 1) }
                    else -> true
                }
            }
        }

        private fun uses(expression: List<String>): Uses {
            val direct = mutableSetOf<String>()
            val exposed = mutableSetOf<String>()
            // One entry per open bracket: the call it belongs to and whether it hides its content.
            val calls = ArrayList<Pair<String, Boolean>>()
            val decides = compared(expression)
            var argument = 0
            var stored = -1
            var returned = false
            for ((i, part) in expression.withIndex()) {
                val member = expression.getOrNull(i - 1) == "."
                if (part == "return") returned = true else if (part == ";") returned = false
                when (part) {
                    "(", "[", "{" -> {
                        val name = expression.getOrNull(i - 1).orEmpty()
                        if (part == "(" && name == "imageStore" && stored < 0) {
                            stored = calls.size
                            argument = 0
                        }
                        val hides = part == "[" || part == "(" && isName(name) && name !in arithmetic && !isFloat(name) && name != "imageStore"
                        calls += name to hides
                    }
                    ")", "]", "}" -> {
                        calls.removeLastOrNull()
                        if (calls.size == stored) stored = -1
                    }
                    "," -> if (stored >= 0 && calls.size == stored + 1) argument++
                    else -> if (isName(part) && !member) {
                        // The value that imageStore writes is not a position. Its other arguments are.
                        val hidden = calls.any { it.second } || stored >= 0 && argument < 2
                        (if (hidden) exposed else direct) += part
                        if (decides[i] || returned) exposed += part
                    }
                }
            }
            return Uses(direct, exposed)
        }

        /** Marks the operands of every comparison, where rounding may choose the other result. */
        private fun compared(expression: List<String>): BooleanArray {
            val result = BooleanArray(expression.size)
            for (operator in expression.indices) {
                if (expression[operator] !in comparisons) continue
                for (direction in intArrayOf(-1, 1)) {
                    var depth = 0
                    var i = operator + direction
                    while (i in expression.indices) {
                        val part = expression[i]
                        if (depth == 0 && part in operandEnds) break
                        if (part == "(" || part == "[") depth += direction else if (part == ")" || part == "]") depth -= direction
                        if (depth < 0) break
                        result[i] = true
                        i += direction
                    }
                }
            }
            return result
        }

        /** Parameters that hand a value back to the caller, which the scan does not follow. */
        private fun results(): List<String> = text.indices.filter { text[it] == "out" || text[it] == "inout" }.mapNotNull {
            var name = it + 1
            if (text.getOrNull(name) in precisions) name++
            text.getOrNull(name + 1)
        }

        /** Variables multiplied by a constructor of literals: `vec4(0.1, -0.2, …) * name`. */
        private fun multiplicands(value: List<String>): List<String> {
            val result = mutableListOf<String>()
            for (i in value.indices) {
                if (!isFloat(value[i]) || value.getOrNull(i + 1) != "(") continue
                var end = i + 2
                while (value.getOrNull(end)?.let { it[0].isDigit() || it[0] == '.' && it.length > 1 || it in setOf(",", "-", "+") } == true) end++
                if (end == i + 2 || value.getOrNull(end) != ")" || value.getOrNull(end + 1) != "*") continue
                value.getOrNull(end + 2)?.takeIf(::isName)?.let { result += it }
            }
            return result
        }

        private fun declarations(): List<Declaration> {
            val result = mutableListOf<Declaration>()
            for (i in text.indices) {
                if (!tokens[i].isName || !GlslTokens.isType(text[i], macros) || tokens.getOrNull(i + 1)?.isName != true) continue
                val names = mutableListOf<String>()
                var at = i + 1
                while (tokens.getOrNull(at)?.isName == true) {
                    names += text[at]
                    val end = expressionEnd(tokens, at + 1)
                    // `float a, float b` are parameters, not two names of one declaration.
                    if (text.getOrNull(end) != "," || GlslTokens.isType(text.getOrNull(end + 1).orEmpty(), macros)) break
                    at = end + 1
                }
                val before = text.getOrNull(i - 1)
                val statement = before == null || before in setOf(";", "{", "}", "const", "shared", ")")
                result += Declaration(tokens[i], names, statement && before !in precisions && text[i + 2] != "(", before == "shared")
            }
            return result
        }

        private fun assignments(): List<Assignment> {
            val result = mutableListOf<Assignment>()
            for (i in text.indices) {
                if (text[i] !in ConvolutionPrecision.assignments) continue
                target(i)?.let { result += Assignment(it, text.subList(i + 1, expressionEnd(tokens, i + 1))) }
            }
            return result
        }

        /** The variable before the `=` at [at], without its indices and members. */
        private fun target(at: Int): String? {
            var i = at - 1
            while (i >= 0) {
                if (text[i] == "]") {
                    var depth = 0
                    do {
                        if (text[i] == "]") depth++ else if (text[i] == "[") depth--
                        i--
                    } while (i >= 0 && depth > 0)
                } else if (i > 0 && text[i - 1] == ".") {
                    i -= 2
                } else {
                    return text[i].takeIf(::isName)
                }
            }
            return null
        }

        private fun uniforms(): Set<String> {
            val result = mutableSetOf<String>()
            for (i in text.indices) {
                if (text[i] != "uniform") continue
                var end = i
                while (end < text.size && text[end] != ";" && text[end] != "{") end++
                // Members of a block are names of their own.
                if (text.getOrNull(end) == "{") end = closing(tokens, end)
                result += text.subList(i + 1, minOf(end, text.size)).filter(::isName)
            }
            return result
        }

        private fun names(expression: List<String>, depth: Int = 0): Set<String> {
            val result = expression.filter(::isName).toMutableSet()
            if (depth < MACRO_DEPTH) result.toList().forEach { name -> macros[name]?.forEach { result += names(it.body, depth + 1) } }
            return result
        }

        private fun isFloat(type: String): Boolean = floatType.matches(type) ||
            macros[type]?.all { it.body.size == 1 && floatType.matches(it.body[0]) } == true

        private fun isName(part: String) = part.firstOrNull()?.let { it.isLetter() || it == '_' } == true
    }
}
