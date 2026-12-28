package com.rinwave.media3.usershader.internal.parser

import com.rinwave.media3.usershader.UserShaderException
import kotlin.math.abs
import kotlin.math.max

/**
 * An evaluator for mpv user-shader expressions in reverse Polish notation (RPN).
 *
 * The `//!WIDTH`, `//!HEIGHT`, `//!WHEN` directives define formulas in RPN, where the
 * operands are numeric literals, references to texture sizes such as `MAIN.w`,
 * `conv2d_last_tf.h`, `OUTPUT.width`, or bare `//!PARAM` names (libplacebo
 * hook-language). Example: `conv2d_last_tf.w 2 *` (width ×2),
 * `OUTPUT.w MAIN.w / 1.200 > OUTPUT.h MAIN.h / 1.200 > *`.
 *
 * Operators (per the libplacebo custom-shader spec): `+ - * / %` (arithmetic,
 * `%` is fmod), `> < >= <=` (comparison, yielding 1.0/0.0), `=` or `==` (fuzzy
 * equality, ~1 ppm tolerance), `!` (unary logical negation); `* +` over boolean values act
 * as AND/OR under the "non-zero = true" rule. Parsing happens once when the
 * shader is parsed; evaluation happens in [RpnExpression.eval] with the current
 * texture sizes.
 */
internal class RpnExpression private constructor(private val tokens: List<String>) {

    override fun toString(): String = tokens.joinToString(" ")

    fun references(name: String): Boolean = name in tokens

    /**
     * Evaluates the expression. [resolve] returns the value of a variable such as `MAIN.w`
     * or a parameter name; for an unknown variable it must throw (a bug in the shader/graph).
     */
    fun eval(resolve: (String) -> Float): Float {
        val stack = ArrayDeque<Float>()
        for (token in tokens) {
            val binary = BINARY_OPERATORS[token]
            when {
                binary != null -> {
                    val b = stack.removeLast()
                    val a = stack.removeLast()
                    stack.addLast(binary(a, b))
                }
                token == NOT -> {
                    val a = stack.removeLast()
                    stack.addLast(if (a == 0f) 1f else 0f)
                }
                else -> stack.addLast(token.toFloatOrNull() ?: resolve(token))
            }
            if (!stack.last().isFinite()) {
                throw UserShaderException("RPN: non-finite value at '$token' in $tokens")
            }
        }
        return stack.single()
    }

    /** True if the result is non-zero (the mpv convention for `//!WHEN`). */
    fun isTruthy(resolve: (String) -> Float): Boolean = eval(resolve) != 0f

    companion object {
        private const val NOT = "!"

        /** Relative tolerance of the fuzzy `=` operator (the spec allows ~1 ppm). */
        private const val EQUALITY_TOLERANCE = 1e-6f

        private fun fuzzyEquals(a: Float, b: Float): Boolean =
            abs(a - b) <= EQUALITY_TOLERANCE * max(1f, max(abs(a), abs(b)))

        private val BINARY_OPERATORS: Map<String, (Float, Float) -> Float> = mapOf(
            "+" to { a, b -> a + b },
            "-" to { a, b -> a - b },
            "*" to { a, b -> a * b },
            "/" to { a, b -> a / b },
            "%" to { a, b -> a % b },
            ">" to { a, b -> if (a > b) 1f else 0f },
            "<" to { a, b -> if (a < b) 1f else 0f },
            ">=" to { a, b -> if (a >= b) 1f else 0f },
            "<=" to { a, b -> if (a <= b) 1f else 0f },
            "=" to { a, b -> if (fuzzyEquals(a, b)) 1f else 0f },
            // Not in the spec, but mpv and libplacebo read it as `=`.
            "==" to { a, b -> if (fuzzyEquals(a, b)) 1f else 0f },
        )

        /** Splits a directive string on whitespace into RPN tokens. */
        fun parse(expression: String): RpnExpression {
            val tokens = expression.trim().split(WHITESPACE).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) throw UserShaderException("RPN: empty expression")
            // Check arity even if a WHEN gate skips this pass at the probe size.
            var depth = 0
            for (token in tokens) {
                val operands = when {
                    token in BINARY_OPERATORS -> 2
                    token == NOT -> 1
                    else -> 0
                }
                if (depth < operands) throw UserShaderException("RPN: not enough operands for '$token' in $tokens")
                depth += 1 - operands
            }
            if (depth != 1) throw UserShaderException("RPN: expected a single result in $tokens")
            return RpnExpression(tokens)
        }

        private val WHITESPACE = Regex("\\s+")
    }
}
