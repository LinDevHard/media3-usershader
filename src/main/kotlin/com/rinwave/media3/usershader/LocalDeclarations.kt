package com.rinwave.media3.usershader

/**
 * Adapts local declarations that desktop GLSL accepts and GLSL ES rejects:
 *
 * - `const` with an initializer known only at run time loses its `const`.
 * - Unsigned invocation ids mixed with signed numbers become signed, together with the
 *   `uint` variables taken from them. ES has no implicit conversion between the two.
 *
 * Both edits touch only code that could not compile, and depend on what a name was declared
 * as, never on its spelling. Whatever the scan cannot classify is left to the driver.
 */
internal object LocalDeclarations {

    private class Token(val text: String, val start: Int) {
        val isName get() = text[0].isLetter() || text[0] == '_'
        val isNumber get() = text[0].isDigit() || text[0] == '.' && text.length > 1
    }

    private class Macro(val parameters: Set<String>, val names: List<String>)

    private val builtinType = Regex("""void|bool|double|float(16|32)?(_t)?|u?int(8|16|32|64)?(_t)?|\w*vec[234]|\w*mat[234](x[234])?|[iu]?(sampler|image)\w+""")
    private val qualifiers = setOf("const", "in", "out", "inout", "highp", "mediump", "lowp", "precise", "uniform", "shared")
    private val runtimeBuiltin = Regex(
        """gl_(LocalInvocationID|LocalInvocationIndex|GlobalInvocationID|WorkGroupID|NumWorkGroups|FragCoord)|""" +
            """texture\w*|texel\w+|image(Load|Atomic\w+)|dFd[xy]|fwidth""",
    )
    private val invocationId = setOf("gl_LocalInvocationID", "gl_GlobalInvocationID", "gl_WorkGroupID", "gl_NumWorkGroups")
    private val mixing = setOf("+", "-", "*", "/", "%", "<", ">", "<=", ">=", "==", "!=", "&", "|", "^", "+=", "-=", "*=", "/=", "%=", "=")
    private val define = Regex("""^#\s*define\s+(\w+)(\(([^)]*)\))?""")
    private val name = Regex("""(?<![\w.])[A-Za-z_]\w*""")

    fun adapt(source: String): String {
        val macros = mutableMapOf<String, MutableList<Macro>>()
        val tokens = tokenize(source, macros)
        val edits = sortedMapOf<Int, Pair<Int, String>>()
        signIds(tokens, macros, edits)
        dropConst(tokens, macros, edits)
        if (edits.isEmpty()) return source
        return buildString(source.length + 64) {
            var offset = 0
            for ((start, edit) in edits) {
                append(source, offset, start)
                append(edit.second)
                offset = start + edit.first
            }
            append(source, offset, source.length)
        }
    }

    /** Code tokens without comments and directives. Definitions go to [macros]. */
    private fun tokenize(source: String, macros: MutableMap<String, MutableList<Macro>>): List<Token> {
        val tokens = ArrayList<Token>(source.length / 4)
        var i = 0
        while (i < source.length) {
            val c = source[i]
            val start = i
            when {
                c.isWhitespace() -> i++
                source.startsWith("//", i) -> i = lineEnd(source, i)
                source.startsWith("/*", i) -> i = source.indexOf("*/", i + 2).let { if (it < 0) source.length else it + 2 }
                c == '#' -> {
                    i = lineEnd(source, i)
                    addMacro(source.substring(start, i), macros)
                }
                c.isLetter() || c == '_' -> {
                    while (i < source.length && (source[i].isLetterOrDigit() || source[i] == '_')) i++
                    tokens += Token(source.substring(start, i), start)
                }
                c.isDigit() || c == '.' && source.getOrNull(i + 1)?.isDigit() == true -> {
                    i++
                    while (i < source.length && (source[i].isLetterOrDigit() || source[i] == '.' || source[i] in "+-" && isExponent(source, start, i))) i++
                    tokens += Token(source.substring(start, i), start)
                }
                else -> {
                    val two = i + 1 < source.length && (source[i + 1] == '=' && c in "+-*/%<>=!&|^" || source[i + 1] == c && c in "<>&|+-")
                    i += if (two) 2 else 1
                    tokens += Token(source.substring(start, i), start)
                }
            }
        }
        return tokens
    }

    private fun isExponent(source: String, start: Int, at: Int) =
        source[at - 1] in "eE" && !source.startsWith("0x", start, ignoreCase = true)

    private fun lineEnd(source: String, from: Int): Int {
        var end = source.indexOf('\n', from)
        while (end > 0 && source[end - 1] == '\\') end = source.indexOf('\n', end + 1)
        return if (end < 0) source.length else end
    }

    private fun addMacro(line: String, macros: MutableMap<String, MutableList<Macro>>) {
        val head = define.find(line) ?: return
        val parameters = head.groups[3]?.value.orEmpty().split(',').map { it.trim() }.toSet()
        val names = name.findAll(line, head.range.last + 1).map { it.value }.filter { it !in parameters }.toList()
        macros.getOrPut(head.groupValues[1]) { mutableListOf() } += Macro(parameters, names)
    }

    private fun isType(name: String, macros: Map<String, List<Macro>>): Boolean =
        builtinType.matches(name) || macros[name]?.all { it.names.size == 1 && builtinType.matches(it.names[0]) } == true

    /** Index of the token that closes the bracket at [open], or the last token. */
    private fun closing(tokens: List<Token>, open: Int): Int {
        var depth = 0
        for (i in open until tokens.size) {
            when (tokens[i].text) {
                "(", "[", "{" -> depth++
                ")", "]", "}" -> if (--depth == 0) return i
            }
        }
        return tokens.lastIndex
    }

    /** First `;` or `,` outside brackets, or the bracket that closes the surrounding one. */
    private fun expressionEnd(tokens: List<Token>, from: Int): Int {
        var i = from
        while (i < tokens.size) {
            when (tokens[i].text) {
                "(", "[", "{" -> i = closing(tokens, i)
                ")", "]", "}", ";", "," -> return i
            }
            i++
        }
        return tokens.size
    }

    private fun dropConst(tokens: List<Token>, macros: Map<String, List<Macro>>, edits: MutableMap<Int, Pair<Int, String>>) {
        // Name to "known only at run time", innermost scope last.
        val scopes = ArrayList<MutableMap<String, Boolean>>().apply { add(mutableMapOf()) }
        var parameters = mutableMapOf<String, Boolean>()

        fun runtime(name: String, depth: Int = 0): Boolean {
            for (i in scopes.indices.reversed()) scopes[i][name]?.let { return it }
            if (runtimeBuiltin.matches(name)) return true
            return depth < MACRO_DEPTH && macros[name]?.any { m -> m.names.any { it != name && runtime(it, depth + 1) } } == true
        }

        var parens = 0
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            when (token.text) {
                "{" -> {
                    scopes += if (scopes.size == 1) parameters else mutableMapOf()
                    parameters = mutableMapOf()
                }
                "}" -> if (scopes.size > 1) scopes.removeAt(scopes.lastIndex)
                "(" -> parens++
                ")" -> parens--
                ";" -> if (scopes.size == 1) parameters = mutableMapOf()
            }
            val next = tokens.getOrNull(i + 1)
            val declares = token.isName && next?.isName == true && tokens.getOrNull(i - 1)?.text != "." &&
                next.text !in qualifiers && isType(token.text, macros)
            if (!declares) {
                i++
                continue
            }
            val global = scopes.size == 1
            var first = i
            while (first > 0 && tokens[first - 1].text in qualifiers) first--
            val constant = (first until i).firstOrNull { tokens[it].text == "const" }
            val after = tokens.getOrNull(i + 2)?.text
            if (global && parens > 0) {
                parameters[next.text] = true
            } else if (global && after == "(") {
                scopes[0][next.text] = true
            } else {
                // Every declarator of the statement, such as `float a = x, b = y;`.
                val declared = mutableListOf<Pair<String, IntRange>>()
                var at = i + 1
                while (tokens.getOrNull(at)?.isName == true) {
                    val end = expressionEnd(tokens, at + 1)
                    declared += tokens[at].text to (at + 1 until end)
                    if (tokens.getOrNull(end)?.text != ",") break
                    at = end + 1
                }
                val varies = declared.any { (_, range) ->
                    range.any { tokens[it].isName && tokens[it - 1].text != "." && runtime(tokens[it].text) }
                }
                val drop = constant != null && !global && varies
                if (drop) edits[tokens[constant].start] = "const".length to ""
                for ((name, _) in declared) scopes.last()[name] = constant == null || drop
            }
            i += 2
        }
    }

    private fun signIds(tokens: List<Token>, macros: Map<String, List<Macro>>, edits: MutableMap<Int, Pair<Int, String>>) {
        if (tokens.none { it.text in invocationId }) return
        var i = 0
        val globals = mutableMapOf<String, String>()
        while (i < tokens.size) {
            if (tokens[i].text == "{") {
                val end = closing(tokens, i)
                signIds(tokens, i, end, globals, macros, edits)
                i = end
            } else if (tokens.getOrNull(i + 1)?.isName == true && isType(tokens[i].text, macros)) {
                globals[tokens[i + 1].text] = tokens[i].text
            }
            i++
        }
    }

    @Suppress("LongParameterList")
    private fun signIds(
        tokens: List<Token>,
        from: Int,
        to: Int,
        globals: Map<String, String>,
        macros: Map<String, List<Macro>>,
        edits: MutableMap<Int, Pair<Int, String>>,
    ) {
        val types = globals.toMutableMap()
        val changes = mutableMapOf<Int, Pair<Int, String>>()
        val ids = mutableSetOf<String>()
        for (i in from until to - 1) {
            val type = tokens[i].text
            val name = tokens[i + 1].text
            if (!tokens[i + 1].isName || !isType(type, macros)) continue
            // One name with two meanings in a function: do not guess.
            if (name in ids) return
            types[name] = type
            if (tokens.getOrNull(i + 2)?.text != "=" || type != "uint" && !type.startsWith("uvec")) continue
            val end = expressionEnd(tokens, i + 3)
            val value = (i + 3 until end).map { tokens[it] }
            val source = value.filterIndexed { k, t -> t.isName && value.getOrNull(k - 1)?.text != "." }
            if (type != "uint" && source.size == 1 && source[0].text in invocationId && value[0] === source[0]) {
                changes[value[0].start] = 0 to "$SIGNED${type.last()}("
                changes[tokens[end].start] = 0 to ")"
            } else if (type != "uint" || source.isEmpty() || source.any { it.text !in ids }) {
                continue
            }
            changes[tokens[i].start] = type.length to if (type == "uint") "int" else "$SIGNED${type.last()}"
            ids += name
        }
        if (ids.isEmpty()) return

        fun signed(index: Int): Boolean? {
            val token = tokens.getOrNull(index) ?: return null
            if (token.isNumber) return if (token.text.last() in "uU") false else true
            if (!token.isName || token.text in ids) return null
            val type = types[token.text] ?: token.text
            return when {
                type == "int" || type.startsWith("ivec") -> true
                type == "uint" || type.startsWith("uvec") || token.text in invocationId -> false
                else -> null
            }
        }

        var mixed = false
        for (i in from until to) {
            if (tokens[i].text !in ids || tokens[i - 1].text == "." || isType(tokens[i - 1].text, macros)) continue
            var next = i + 1
            if (tokens[next].text == ".") next += 2
            val before = tokens[i - 1].text
            val sides = listOfNotNull(
                if (tokens[next].text in mixing) signed(next + 1) else null,
                if (before in mixing) signed(if (tokens.getOrNull(i - 3)?.text == ".") i - 4 else i - 2) else null,
            )
            // An argument of a function that may expect uint.
            val argument = before in setOf("(", ",") && enclosingCall(tokens, i, from)?.let { globals[it] != null && !isType(it, macros) } == true
            if (argument || sides.any { !it }) return
            if (sides.any { it }) mixed = true
        }
        if (mixed) edits += changes
    }

    /** The name before the innermost open parenthesis around token [index]. */
    private fun enclosingCall(tokens: List<Token>, index: Int, from: Int): String? {
        var depth = 0
        for (i in index - 1 downTo from) {
            when (tokens[i].text) {
                ")", "]" -> depth++
                "(", "[" -> if (depth-- == 0) return tokens.getOrNull(i - 1)?.takeIf { it.isName && tokens[i].text == "(" }?.text
            }
        }
        return null
    }

    private const val MACRO_DEPTH = 8
    private const val SIGNED = "ivec"
}
