package com.rinwave.media3.usershader.internal.glsl

/** A small GLSL lexer shared by the source adaptations. */
internal object GlslTokens {

    class Token(val text: String, val start: Int) {
        val isName get() = text[0].isLetter() || text[0] == '_'
        val isNumber get() = text[0].isDigit() || text[0] == '.' && text.length > 1
    }

    /** [names] are the identifiers of the replacement [body], without the parameters. */
    class Macro(val parameters: Set<String>, val names: List<String>, val body: List<String>)

    private val builtinType = Regex("""void|bool|double|float(16|32)?(_t)?|u?int(8|16|32|64)?(_t)?|\w*vec[234]|\w*mat[234](x[234])?|[iu]?(sampler|image)\w+""")
    private val scalars = setOf("void", "bool", "double", "float", "int", "uint")
    private val define = Regex("""^#\s*define\s+(\w+)(\(([^)]*)\))?""")
    private val name = Regex("""(?<![\w.])[A-Za-z_]\w*""")

    /** Code tokens without comments and directives. Definitions go to [macros]. */
    fun tokenize(source: String, macros: MutableMap<String, MutableList<Macro>>): List<Token> {
        val tokens = ArrayList<Token>(source.length / 4)
        var i = 0
        while (i < source.length) {
            val c = source[i]
            val start = i
            when {
                c.isWhitespace() -> i++
                c == '/' && source.startsWith("//", i) -> i = lineEnd(source, i)
                c == '/' && source.startsWith("/*", i) -> i = source.indexOf("*/", i + 2).let { if (it < 0) source.length else it + 2 }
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
        macros.getOrPut(head.groupValues[1]) { mutableListOf() } +=
            Macro(parameters, names, tokenize(line.substring(head.range.last + 1), mutableMapOf()).map { it.text })
    }

    fun isType(name: String, macros: Map<String, List<Macro>>): Boolean =
        isBuiltinType(name) || macros[name]?.all { it.names.size == 1 && builtinType.matches(it.names[0]) } == true

    /** Most names fail the cheap look at their ending. The pattern costs far more. */
    private fun isBuiltinType(name: String): Boolean = name in scalars ||
        (name.last().isDigit() || name.endsWith("_t") || "sampler" in name || "image" in name) && builtinType.matches(name)

    /** Index of the token that closes the bracket at [open], or the last token. */
    fun closing(tokens: List<Token>, open: Int): Int {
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
    fun expressionEnd(tokens: List<Token>, from: Int): Int {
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

    /** [source] with [edits] applied: a start offset maps to the replaced length and the new text. */
    fun edited(source: String, edits: Map<Int, Pair<Int, String>>): String = buildString(source.length + 64) {
        var offset = 0
        for ((start, edit) in edits.toSortedMap()) {
            append(source, offset, start)
            append(edit.second)
            offset = start + edit.first
        }
        append(source, offset, source.length)
    }
}
