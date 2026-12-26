package com.rinwave.media3.usershader

import com.rinwave.media3.usershader.GlslTokens.Token
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Proves that a compute pass writes every pixel of `out_image`, so its target needs no history.
 * It follows the simple integer arithmetic that upscalers use and says no to everything else:
 * a wrong no costs memory, a wrong yes shows another pass's picture.
 */
internal object ComputeCoverage {
    private val comment = Regex("""//(\\\r?\n|[^\n])*|/\*[\s\S]*?\*/""")
    private val conditional = Regex("""(?m)^[ \t]*#[ \t]*(ifdef|ifndef|if|endif)\b""")
    private val hiding = setOf("{", "}", "if", "else", "for", "while", "do", "switch", "return", "discard", "imageStore", "out_image")
    private val writingArguments = setOf("out", "inout", "frexp", "uaddCarry", "usubBorrow", "umulExtended", "imulExtended")
    private val assignments = setOf("=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<", ">>", "++", "--")
    private val integerTypes = mapOf("int" to 1, "uint" to 1, "ivec2" to 2, "uvec2" to 2, "ivec3" to 3, "uvec3" to 3)
    private val expressionKeywords = setOf("return", "else", "in", "case")
    private const val COMPONENTS = "xyz"
    private const val MAX_BLOCK_PIXELS = 1 shl 16
    private const val MAX_FACTOR = 1L shl 24

    /** One configuration asks several times about the same pass. The entries go with the shader document. */
    private val known = WeakHashMap<String, MutableMap<ComputeLayout, Boolean>>()

    fun isComplete(body: String, layout: ComputeLayout): Boolean {
        if (layout.blockWidth.toLong() * layout.blockHeight > MAX_BLOCK_PIXELS) return false
        synchronized(known) { known[body]?.get(layout) }?.let { return it }
        return Body(comment.replace(body, " "), layout).isComplete().also { complete ->
            synchronized(known) { known.getOrPut(body) { mutableMapOf() }[layout] = complete }
        }
    }

    /** Four stores that begin at [starts] in [source], the body without comments. Store `k` writes pixel `2 * y + x == channels[k]`. */
    class QuadStores(val source: String, val starts: List<Int>, val channels: List<Int>)

    /** The stores of a complete pass whose invocation `id` writes the four pixels from `2 * id` on, or null. */
    fun quadStores(body: String, layout: ComputeLayout): QuadStores? {
        if (layout.blockWidth != 2 * layout.threadsWidth || layout.blockHeight != 2 * layout.threadsHeight) return null
        if (!isComplete(body, layout)) return null
        val source = comment.replace(body, " ")
        return Body(source, layout).quadStores()?.let { stores -> QuadStores(source, stores.map { it.first }, stores.map { it.second }) }
    }

    /** `constant + group * workgroup id + local * invocation id`, per axis of the ids. */
    private class Linear(val constant: Long, val group: LongArray = LongArray(3), val local: LongArray = LongArray(3)) {
        val isConstant get() = group.all { it == 0L } && local.all { it == 0L }

        fun plus(other: Linear, sign: Long) = Linear(
            constant + sign * other.constant,
            LongArray(3) { group[it] + sign * other.group[it] },
            LongArray(3) { local[it] + sign * other.local[it] },
        )

        fun times(factor: Long): Linear? {
            val result = Linear(constant * factor, LongArray(3) { group[it] * factor }, LongArray(3) { local[it] * factor })
            val largest = maxOf(abs(result.constant), result.group.maxOf { abs(it) }, result.local.maxOf { abs(it) })
            return result.takeIf { largest <= MAX_FACTOR && abs(factor) <= MAX_FACTOR }
        }
    }

    private class Body(source: String, private val layout: ComputeLayout) {
        private val macros = mutableMapOf<String, MutableList<GlslTokens.Macro>>()
        private val tokens = GlslTokens.tokenize(source, macros)
        private val conditionals = conditional.findAll(source).map { it.range.first to (it.groupValues[1] != "endif") }.toList()
        /** Where every name is used, except as a member after a dot. */
        private val uses: Map<String, List<Int>> by lazy {
            tokens.indices.filter { tokens[it].isName && tokens.getOrNull(it - 1)?.text != "." }.groupBy { tokens[it].text }
        }
        private val variables = mutableMapOf<String, List<Linear>>()
        private val threads = longArrayOf(layout.threadsWidth.toLong(), layout.threadsHeight.toLong(), 1)

        fun isComplete(): Boolean {
            if (macros.values.flatten().any { macro -> macro.body.any { it in hiding } }) return false
            if (tokens.any { it.text in writingArguments }) return false
            val hook = tokens.indices.singleOrNull { tokens[it].text == "hook" } ?: return false
            val open = (hook until tokens.size).firstOrNull { tokens[it].text == "{" } ?: return false
            val end = GlslTokens.closing(tokens, open)
            if ("hook" in macros || (open..end).any { tokens[it].text == "return" || tokens[it].text == "discard" }) return false

            val written = BooleanArray(layout.blockWidth * layout.blockHeight)
            for (i in statements(open, end)) {
                if (tokens[i].text == "imageStore" && isUnconditional(i)) markStore(i, written)
            }
            return written.all { it }
        }

        /** Start and channel of the only four stores of a complete pass. */
        fun quadStores(): List<Pair<Int, Int>>? {
            val stores = tokens.indices.filter { tokens[it].text == "imageStore" }
            if (stores.size != 4) return null
            val found = stores.map { at ->
                val (x, y) = position(at) ?: return null
                val own = x.local.contentEquals(longArrayOf(2, 0, 0)) && y.local.contentEquals(longArrayOf(0, 2, 0))
                if (!own || x.constant !in 0..1 || y.constant !in 0..1) return null
                tokens[at].start to (2 * y.constant + x.constant).toInt()
            }
            return found.takeIf { it.map { store -> store.second }.toSet().size == 4 }
        }

        /** First tokens of the statements that always run: those of the block at [open] and of plain blocks inside. */
        private fun statements(open: Int, end: Int) = sequence {
            var i = open + 1
            while (i < end) {
                val starts = tokens[i - 1].text in setOf("{", "}", ";")
                if (starts) yield(i)
                val skipped = tokens[i].text in setOf("(", "[") || tokens[i].text == "{" && !starts
                i = if (skipped) GlslTokens.closing(tokens, i) else i + 1
            }
        }

        private fun isUnconditional(at: Int): Boolean =
            conditionals.filter { it.first < tokens[at].start }.let { seen -> seen.count { it.second } * 2 == seen.size }

        /** Where the store at [at] writes. */
        private fun position(at: Int): List<Linear>? {
            if (listOf("(", "out_image", ",").withIndex().any { (k, text) -> tokens.getOrNull(at + 1 + k)?.text != text }) return null
            val position = evaluate(at + 4, ",", 0)?.takeIf { it.size == 2 } ?: return null
            val (x, y) = position
            // Every workgroup has to write its own block, and nothing may depend on the other axis.
            if (!x.group.contentEquals(longArrayOf(layout.blockWidth.toLong(), 0, 0))) return null
            if (!y.group.contentEquals(longArrayOf(0, layout.blockHeight.toLong(), 0))) return null
            return position
        }

        private fun markStore(at: Int, written: BooleanArray) {
            val (x, y) = position(at) ?: return
            for (ly in 0 until layout.threadsHeight) for (lx in 0 until layout.threadsWidth) {
                val px = x.constant + x.local[0] * lx + x.local[1] * ly
                val py = y.constant + y.local[0] * lx + y.local[1] * ly
                if (px in 0 until layout.blockWidth && py in 0 until layout.blockHeight) {
                    written[(py * layout.blockWidth + px).toInt()] = true
                }
            }
        }

        private fun evaluate(from: Int, terminator: String, depth: Int): List<Linear>? {
            val expression = Expression(from, depth)
            return expression.sum()?.takeIf { tokens.getOrNull(expression.next)?.text == terminator }
        }

        private fun variable(name: String, depth: Int): List<Linear>? {
            variables[name]?.let { return it }
            if (depth > 16) return null
            val uses = uses[name] ?: return null
            val declaration = uses.singleOrNull { isDeclaration(it) } ?: return null
            if (uses.any { it != declaration && isChanged(it) } || !isUnconditional(declaration)) return null
            val size = integerTypes[tokens[declaration - 1].text] ?: return null
            if (tokens[declaration - 1].text in macros || tokens.getOrNull(declaration + 1)?.text != "=") return null
            return evaluate(declaration + 2, ";", depth + 1)?.takeIf { it.size == size }?.also { variables[name] = it }
        }

        private fun isDeclaration(at: Int): Boolean {
            val before = tokens.getOrNull(at - 1) ?: return false
            return before.isName && before.text !in expressionKeywords
        }

        private fun isChanged(at: Int): Boolean {
            if (tokens.getOrNull(at - 1)?.text in setOf("++", "--")) return true
            var next = at + 1
            while (tokens.getOrNull(next)?.text == "." || tokens.getOrNull(next)?.text == "[") {
                next = if (tokens[next].text == ".") next + 2 else GlslTokens.closing(tokens, next) + 1
            }
            return tokens.getOrNull(next)?.text in assignments
        }

        private fun builtin(name: String): List<Linear>? {
            fun unit(axis: Int, value: Long) = LongArray(3).also { it[axis] = value }
            return when (name) {
                "gl_WorkGroupSize" -> List(3) { Linear(threads[it]) }
                "gl_WorkGroupID" -> List(3) { Linear(0, group = unit(it, 1)) }
                "gl_LocalInvocationID" -> List(3) { Linear(0, local = unit(it, 1)) }
                "gl_GlobalInvocationID" -> List(3) { Linear(0, group = unit(it, threads[it]), local = unit(it, 1)) }
                else -> null
            }
        }

        /** Recursive descent over `+ - *`, brackets, integer constructors and swizzles. */
        private inner class Expression(var next: Int, private val depth: Int) {
            private val text get() = tokens.getOrNull(next)?.text

            fun sum(): List<Linear>? {
                var left = product() ?: return null
                while (text == "+" || text == "-") {
                    val sign = if (tokens[next++].text == "+") 1L else -1L
                    left = combine(left, product() ?: return null) { a, b -> a.plus(b, sign) } ?: return null
                }
                return left
            }

            private fun product(): List<Linear>? {
                var left = unary() ?: return null
                while (text == "*") {
                    next++
                    left = combine(left, unary() ?: return null) { a, b ->
                        if (b.isConstant) a.times(b.constant) else if (a.isConstant) b.times(a.constant) else null
                    } ?: return null
                }
                return left
            }

            private fun unary(): List<Linear>? {
                if (text != "-") return postfix()
                next++
                return unary()?.map { it.times(-1) ?: return null }
            }

            private fun postfix(): List<Linear>? {
                var value = primary() ?: return null
                while (text == ".") {
                    val swizzle = tokens.getOrNull(next + 1)?.text ?: return null
                    value = swizzle.map { value.getOrNull(COMPONENTS.indexOf(it)) ?: return null }
                    next += 2
                }
                return value
            }

            private fun primary(): List<Linear>? {
                val token: Token = tokens.getOrNull(next++) ?: return null
                val name = token.text
                return when {
                    name in macros -> null
                    token.isNumber -> name.trimEnd('u', 'U').takeIf { it == "0" || !it.startsWith("0") }
                        ?.toIntOrNull()?.let { listOf(Linear(it.toLong())) }
                    name == "(" -> sum()?.takeIf { closes() }
                    name in integerTypes && text == "(" -> constructor(integerTypes.getValue(name))
                    token.isName && text != "(" -> if (name.startsWith("gl_")) builtin(name) else variable(name, depth)
                    else -> null
                }
            }

            private fun constructor(size: Int): List<Linear>? {
                next++
                val parts = mutableListOf<Linear>()
                var arguments = 0
                do {
                    parts += sum() ?: return null
                    arguments++
                } while (text == "," && next++ >= 0)
                if (!closes()) return null
                return when {
                    parts.size == 1 -> List(size) { parts[0] }
                    parts.size == size || arguments == 1 && parts.size > size -> parts.take(size)
                    else -> null
                }
            }

            private fun closes() = text == ")" && next++ >= 0

            private fun combine(a: List<Linear>, b: List<Linear>, operation: (Linear, Linear) -> Linear?): List<Linear>? {
                if (a.size != b.size && a.size != 1 && b.size != 1) return null
                return List(maxOf(a.size, b.size)) { operation(a[if (a.size == 1) 0 else it], b[if (b.size == 1) 0 else it]) ?: return null }
            }
        }
    }
}
