package com.rinwave.media3.usershader.internal.glsl

/**
 * Rewrites macros that Adreno's preprocessor rejects with a syntax error, as in
 * KrigBilateral. The result is what a correct preprocessor would produce:
 *
 * - Comments are removed from `#define` lines.
 * - Macros that call one of their parameters, such as
 *   `#define I3(f, n) f(n) f(n+1) f(n+2)`, are expanded, because their callers pass
 *   a macro name as an argument.
 *
 * A macro that is defined
 * more than once, undefined or uses `#` operators is not expanded.
 */
internal object PortableMacros {

    private const val MAX_ROUNDS = 16
    private const val MAX_LENGTH = 1 shl 20

    private class Macro(val name: String, val parameters: List<String>, val body: String, val end: Int)

    private val directive = Regex("""^[ \t]*#[^\n]*(?:(?<=\\)\n[^\n]*)*""", RegexOption.MULTILINE)
    private val define = Regex("""^([ \t]*#[ \t]*define[ \t]+(\w+))(?:\(([^)]*)\))?""")
    private val undefine = Regex("""^[ \t]*#[ \t]*undef[ \t]+(\w+)""")
    private val comment = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
    private val word = Regex("""\b[A-Za-z_]\w*""")

    fun expand(source: String): String {
        val clean = directive.replace(source) { withoutComments(it.value) }
        var text = clean
        repeat(MAX_ROUNDS) {
            val macros = callingParameters(text)
            if (macros.isEmpty()) return text
            val next = expandOnce(text, macros)
            if (next == text) return text
            if (next.length > MAX_LENGTH) return clean
            text = next
        }
        return text
    }

    private fun withoutComments(line: String): String {
        if (define.find(line) == null) return line
        // `*/` in a line comment may close a block that began earlier.
        if (comment.findAll(line).any { it.value.startsWith("//") && "*/" in it.value }) return line
        return line.replace(comment, " ").trimEnd()
    }

    private fun callingParameters(text: String): Map<String, Macro> {
        val found = mutableMapOf<String, Macro>()
        val seen = mutableSetOf<String>()
        val rejected = mutableSetOf<String>()
        for (line in directive.findAll(text)) {
            undefine.find(line.value)?.let { rejected += it.groupValues[1] }
            val head = define.find(line.value) ?: continue
            val name = head.groupValues[2]
            if (!seen.add(name)) rejected += name
            val parameters = head.groups[3]?.value?.split(',')?.map { it.trim() } ?: continue
            val body = body(line.value.substring(head.range.last + 1))
            val called = parameters.any { it.isNotEmpty() && Regex("""\b${Regex.escape(it)}\s*\(""").containsMatchIn(body) }
            val recursive = word.findAll(body).any { it.value == name }
            if (called && !recursive && '#' !in body) {
                found[name] = Macro(name, parameters, body, line.range.last)
            }
        }
        return found - rejected
    }

    private fun body(text: String) = text.replace("\\\n", " ").trim()

    private fun expandOnce(text: String, macros: Map<String, Macro>): String = buildString {
        var offset = 0
        for (line in directive.findAll(text)) {
            append(expandCalls(text.substring(offset, line.range.first), offset, macros))
            offset = line.range.last + 1
            val head = define.find(line.value)
            val body = head?.let { body(line.value.substring(it.range.last + 1)) }
            // A macro body is expanded where it is used, so its position does not matter.
            val expanded = body?.let { expandCalls(it, Int.MAX_VALUE / 2, macros) }
            append(if (expanded == body) line.value else "${head!!.value} $expanded")
        }
        append(expandCalls(text.substring(offset), offset, macros))
    }

    private fun expandCalls(text: String, position: Int, macros: Map<String, Macro>): String = buildString {
        var offset = 0
        while (true) {
            val match = word.find(text, offset) ?: break
            append(text, offset, match.range.first)
            offset = match.range.last + 1
            val macro = macros[match.value]?.takeIf { position + match.range.first > it.end }
            val call = macro?.let { arguments(text, offset) }
            if (macro != null && call != null && call.first.size == macro.parameters.size) {
                val values = macro.parameters.zip(call.first).toMap()
                append(word.replace(macro.body) { values[it.value] ?: it.value })
                offset = call.second
            } else {
                append(match.value)
            }
        }
        append(text, offset, text.length)
    }

    /** The arguments of a call whose name ends at [start], and the offset after its `)`. */
    private fun arguments(text: String, start: Int): Pair<List<String>, Int>? {
        var index = start
        while (index < text.length && text[index].isWhitespace()) index++
        if (index == text.length || text[index] != '(') return null
        val arguments = mutableListOf<String>()
        var depth = 0
        var from = index + 1
        while (index < text.length) {
            val char = text[index]
            if (char == '(') depth++
            if (char == ')') depth--
            if (depth == 0 || depth == 1 && char == ',') {
                arguments += text.substring(from, index).trim()
                from = index + 1
            }
            index++
            if (depth == 0) return if (arguments.any { "//" in it || "/*" in it }) null else arguments to index
        }
        return null
    }
}
