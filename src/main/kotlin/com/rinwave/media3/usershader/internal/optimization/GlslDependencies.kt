package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.internal.glsl.GlslTokens
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Macro
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Token
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.closing
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.expressionEnd

/**
 * How the values of a shader depend on each other: which variables a float is computed from, and which
 * may reach a coordinate, an index or a condition. It recognizes only the forms that it is sure about.
 */
internal class GlslDependencies(private val tokens: List<Token>, private val macros: Map<String, List<Macro>>) {
    private val text = tokens.map { it.text }
    val declarations = declarations()
    val assignments = assignments()
    val floats = declarations.filter { isFloat(it.type.text) }.flatMap { it.names }.toSet()
    val redeclared = declarations.flatMap { it.names }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

    /** Integers, uniforms and everything else a position or a size may come from. */
    private val positional = declarations.filter { !isFloat(it.type.text) }.flatMap { it.names }.toSet() + uniforms()

    /** Names whose value may reach a position or a condition, or come from a position. */
    fun highOnly(): Set<String> {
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

    fun uses(expression: List<String>): Uses {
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
    fun multiplicands(value: List<String>): List<String> {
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
            if (text[i] !in GlslDependencies.assignments) continue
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

    fun isFloat(type: String): Boolean = floatType.matches(type) ||
        macros[type]?.all { it.body.size == 1 && floatType.matches(it.body[0]) } == true

    private fun isName(part: String) = part.firstOrNull()?.let { it.isLetter() || it == '_' } == true

    class Declaration(val type: Token, val names: List<String>, val lowerable: Boolean, val shared: Boolean)

    class Assignment(val target: String, val value: List<String>)

    /** The names in an expression. [exposed] are compared, returned, indices or arguments of unknown calls. */
    class Uses(val direct: Set<String>, val exposed: Set<String>)

    private companion object {
        const val MACRO_DEPTH = 8

        val floatType = Regex("""float(16_t)?|(f16)?vec[234]|(f16)?mat[234](x[234])?""")
        val precisions = setOf("highp", "mediump", "lowp")
        val assignments = setOf("=", "+=", "-=", "*=", "/=")

        val comparisons = setOf("<", ">", "<=", ">=", "==", "!=")

        /** What ends an operand of a comparison, next to the brackets around it. */
        val operandEnds = assignments + setOf(";", ",", "?", ":", "&&", "||", "&", "|", "^", "{", "}", "return")

        /** Functions whose result is as harmless as their arguments. `step` and `sign` jump, so rounding can flip them. */
        val arithmetic = setOf("max", "min", "clamp", "dot", "abs", "mix")
        val sampling = Regex("""texture\w*|texelFetch\w*|imageLoad|\w+_tex""")
    }
}
