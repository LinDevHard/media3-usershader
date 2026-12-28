package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.internal.glsl.GlslTokens
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Macro
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Token
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.closing
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.edited
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.expressionEnd
import com.rinwave.media3.usershader.internal.parser.ComputeLayout

/**
 * Shrinks workgroup memory that the GPU may not handle correctly.
 *
 * Adreno 730 turns whole workgroups to noise, without an error, when a pass has more than 24 KB
 * of `shared` arrays and heavy arithmetic, as ArtCNN C4F32 does. The driver seems to run out of
 * a resource that both use. Simple passes work up to the 32 KB that it accepts, so a pass that
 * cannot be shrunk still runs as it is.
 *
 * `vec4` arrays are stored as two packed half floats per `uvec2`. That loses nothing for values
 * read from a pass texture, which is `RGBA16F` already.
 */
internal object SharedMemory {

    private const val ADRENO_BYTES = 24_576
    private const val VEC4_BYTES = 16L
    private const val PACKED_BYTES = 8L
    private val componentBytes = mapOf(
        "float" to 4L, "int" to 4L, "uint" to 4L, "bool" to 4L,
        "vec2" to 8L, "ivec2" to 8L, "uvec2" to 8L,
        "vec3" to 16L, "ivec3" to 16L, "uvec3" to 16L,
        "vec4" to VEC4_BYTES, "ivec4" to 16L, "uvec4" to 16L,
        "mat2" to 16L, "mat3" to 48L, "mat4" to 64L,
        // Only the optional translator accepts these, and it makes them 32-bit.
        "float16_t" to 4L, "f16vec2" to 8L, "f16vec3" to 16L, "f16vec4" to VEC4_BYTES,
    )
    private val precisions = setOf("highp", "mediump", "lowp", ConvolutionPrecision.QUALIFIER)

    private const val HELPERS =
        "\nhighp uvec2 us_pack(highp vec4 v) { return uvec2(packHalf2x16(v.xy), packHalf2x16(v.zw)); }\n" +
            "highp vec4 us_unpack(highp uvec2 v) { return vec4(unpackHalf2x16(v.x), unpackHalf2x16(v.y)); }\n"

    private class Array(val name: String, val type: Token, val dimensions: Int, val count: Long, val bytes: Long, val end: Int) {
        val isVec4 get() = bytes == VEC4_BYTES
    }

    /** Measured on Adreno 730: 24576 bytes always work, 25088 may not. Mali has no such limit. */
    fun reliableBytes(renderer: String): Int = if ("Adreno" in renderer) ADRENO_BYTES else Int.MAX_VALUE

    /**
     * [source] with its `vec4` arrays packed when all arrays together exceed [limit] bytes.
     * Returns [source] unchanged when that is not possible or a size cannot be computed here.
     */
    fun fit(source: String, layout: ComputeLayout, limit: Int): String {
        if (limit == Int.MAX_VALUE || "shared" !in source) return source
        val macros = mutableMapOf<String, MutableList<Macro>>()
        val tokens = GlslTokens.tokenize(source, macros)
        val arrays = arrays(tokens, macros, layout) ?: return source
        val total = arrays.sumOf { it.count * it.bytes }
        if (total <= limit) return source
        val edits = mutableMapOf<Int, Pair<Int, String>>()
        val packed = arrays.filter { it.isVec4 && pack(it, tokens, macros, edits) }
        if (packed.isEmpty() || total - packed.sumOf { it.count * (VEC4_BYTES - PACKED_BYTES) } > limit) {
            return source
        }
        // Declarations precede every function, so the helpers can follow the last one.
        edits[tokens[packed.maxOf { it.end }].start + 1] = 0 to HELPERS
        return edited(source, edits)
    }

    /** Bytes of all `shared` variables before any packing, or null when they cannot be computed here. */
    fun bytes(source: String, layout: ComputeLayout): Long? {
        val macros = mutableMapOf<String, MutableList<Macro>>()
        val tokens = GlslTokens.tokenize(source, macros)
        return arrays(tokens, macros, layout)?.sumOf { it.count * it.bytes }
    }

    /** Every global `shared` variable, or null when one has a size or type unknown here. */
    private fun arrays(tokens: List<Token>, macros: Map<String, List<Macro>>, layout: ComputeLayout): List<Array>? {
        val constants = Constants(tokens, macros, layout)
        val result = mutableListOf<Array>()
        for (i in tokens.indices) {
            if (tokens[i].text != "shared") continue
            var at = i + 1
            while (tokens.getOrNull(at)?.text in precisions) at++
            val type = tokens.getOrNull(at) ?: return null
            val bytes = componentBytes[resolve(type.text, macros)] ?: return null
            do {
                val name = tokens.getOrNull(++at)?.takeIf { it.isName } ?: return null
                var count = 1L
                var dimensions = 0
                at++
                while (tokens.getOrNull(at)?.text == "[") {
                    val end = closing(tokens, at)
                    count *= constants.size(at + 1, end) ?: return null
                    dimensions++
                    at = end + 1
                }
                result += Array(name.text, type, dimensions, count, bytes, at)
            } while (tokens.getOrNull(at)?.text == ",")
            if (tokens.getOrNull(at)?.text != ";") return null
        }
        return result
    }

    /** The type behind a macro. Branches without 16-bit types win: no GLES driver here offers them. */
    private fun resolve(type: String, macros: Map<String, List<Macro>>): String =
        macros[type]?.map { it.names.singleOrNull() }?.firstOrNull { it in componentBytes } ?: type

    /** Adds the edits that pack [array]. False when some use is neither a whole read nor a plain write. */
    private fun pack(
        array: Array,
        tokens: List<Token>,
        macros: Map<String, List<Macro>>,
        edits: MutableMap<Int, Pair<Int, String>>,
    ): Boolean {
        if (array.dimensions == 0 || macros.values.any { list -> list.any { array.name in it.names } }) return false
        // One `shared` statement can declare several arrays; they all share the type token.
        val statement = tokens.indexOf(array.type)
        if (tokens[array.end].text != ";" || tokens[statement + 1].text != array.name) return false
        val changes = mutableMapOf<Int, Pair<Int, String>>(array.type.start to (array.type.text.length to "highp uvec2"))
        val precision = tokens[statement - 1]
        if (precision.text in precisions) changes[precision.start] = precision.text.length to ""
        for (i in array.end until tokens.size) {
            if (tokens[i].text != array.name || tokens[i - 1].text == ".") continue
            var end = i + 1
            repeat(array.dimensions) {
                if (tokens.getOrNull(end)?.text != "[") return false
                end = closing(tokens, end) + 1
            }
            val next = tokens[end].text
            val statementStart = tokens[i - 1].text in setOf(";", "{", "}", ")", "else")
            when {
                next == "[" || next == "++" || next == "--" || tokens[i - 1].text in setOf("++", "--") -> return false
                next == "=" && statementStart -> {
                    val last = expressionEnd(tokens, end + 1)
                    if (tokens[last].text != ";") return false
                    changes[tokens[end].start] = 1 to "= us_pack(vec4("
                    // The value itself may end with a read, whose edit sits at the same offset.
                    changes[tokens[last].start] = 0 to "))" + changes[tokens[last].start]?.second.orEmpty()
                }
                next.length > 1 && next.endsWith("=") && next !in setOf("==", "!=", "<=", ">=") || next == "=" -> return false
                next == "." && tokens.getOrNull(end + 2)?.text?.let { it.endsWith("=") && it !in setOf("==", "!=", "<=", ">=") } == true -> return false
                else -> {
                    changes[tokens[i].start] = 0 to "${array.type.text}(us_unpack("
                    val close = tokens[end - 1].start + 1
                    changes[close] = 0 to "))" + changes[close]?.second.orEmpty()
                }
            }
        }
        edits += changes
        return true
    }

    /** Evaluates integer constant expressions: literals, macros, `ivec`/`uvec` constants and their members. */
    private class Constants(tokens: List<Token>, private val macros: Map<String, List<Macro>>, layout: ComputeLayout) {
        private val text = tokens.map { it.text }
        private val values = mutableMapOf("gl_WorkGroupSize" to listOf(layout.threadsWidth.toLong(), layout.threadsHeight.toLong(), 1L))

        init {
            var depth = 0
            for (i in text.indices) {
                if (text[i] == "{") depth++
                if (text[i] == "}") depth--
                if (depth > 0 || text[i] != "const") continue
                val at = if (text.getOrNull(i + 1) in precisions) i + 2 else i + 1
                val type = text.getOrNull(at) ?: continue
                if (type !in setOf("int", "uint") && !vector.matches(type) || text.getOrNull(at + 2) != "=") continue
                val end = expressionEnd(tokens, at + 3)
                evaluate(text.subList(at + 3, end))?.let { values[text[at + 1]] = it }
            }
        }

        fun size(from: Int, to: Int): Long? = evaluate(text.subList(from, to))?.singleOrNull()?.takeIf { it > 0 }

        private fun evaluate(expression: List<String>, depth: Int = 0): List<Long>? {
            if (depth > MACRO_DEPTH) return null
            var at = 0

            fun combine(a: List<Long>, b: List<Long>, operation: (Long, Long) -> Long): List<Long>? = when {
                a.size == b.size -> a.zip(b, operation)
                a.size == 1 -> b.map { operation(a[0], it) }
                b.size == 1 -> a.map { operation(it, b[0]) }
                else -> null
            }

            fun sum(): List<Long>? {
                fun primary(): List<Long>? {
                    val token = expression.getOrNull(at++) ?: return null
                    var value: List<Long>? = when {
                        token == "(" -> sum().also { if (expression.getOrNull(at++) != ")") return null }
                        token == "-" -> return primary()?.map { -it }
                        token[0].isDigit() -> token.trimEnd('u', 'U').toLongOrNull()?.let { listOf(it) }
                        token in setOf("int", "uint") || vector.matches(token) -> {
                            if (expression.getOrNull(at++) != "(") return null
                            val parts = mutableListOf<Long>()
                            do parts += sum() ?: return null while (expression.getOrNull(at++) == ",")
                            if (expression[at - 1] != ")") return null
                            val size = token.last().digitToIntOrNull() ?: 1
                            if (parts.size == 1) List(size) { parts[0] } else parts.take(size).takeIf { it.size == size }
                        }
                        else -> values[token] ?: macros[token]?.singleOrNull()?.let { evaluate(it.body, depth + 1) }
                    }
                    while (expression.getOrNull(at) == ".") {
                        val members = expression.getOrNull(at + 1) ?: return null
                        val source = value ?: return null
                        value = members.map { source.getOrNull("xyzw".indexOf(it)) ?: return null }
                        at += 2
                    }
                    return value
                }

                fun product(): List<Long>? {
                    var value = primary() ?: return null
                    while (expression.getOrNull(at) in setOf("*", "/", "%")) {
                        val operator = expression[at++]
                        val right = primary() ?: return null
                        if (operator != "*" && 0L in right) return null
                        value = combine(value, right) { a, b -> if (operator == "*") a * b else if (operator == "/") a / b else a % b } ?: return null
                    }
                    return value
                }

                var value = product() ?: return null
                while (expression.getOrNull(at) in setOf("+", "-")) {
                    val sign = if (expression[at++] == "+") 1 else -1
                    value = combine(value, product() ?: return null) { a, b -> a + sign * b } ?: return null
                }
                return value
            }

            return sum()?.takeIf { at == expression.size }
        }

        private companion object {
            val vector = Regex("[iu]vec[234]")
            const val MACRO_DEPTH = 8
        }
    }
}
