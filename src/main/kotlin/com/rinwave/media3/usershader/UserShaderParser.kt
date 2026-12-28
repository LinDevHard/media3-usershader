package com.rinwave.media3.usershader

import com.rinwave.media3.usershader.internal.parser.BufferVar
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import com.rinwave.media3.usershader.internal.parser.PassOffset
import com.rinwave.media3.usershader.internal.parser.RpnExpression
import com.rinwave.media3.usershader.internal.parser.ShaderBuffer
import com.rinwave.media3.usershader.internal.parser.ShaderTexture
import com.rinwave.media3.usershader.internal.parser.UserShaderPass
import com.rinwave.media3.usershader.internal.parser.enumOptions

/**
 * Parser of the mpv user-shader format (libplacebo hook-language) into a
 * [ShaderDocument]. A file is a sequence of blocks; each block is a run of
 * contiguous `//!` directive lines followed by a body (the lines until the next
 * directive). Block kinds by their first directive:
 *
 * - `//!TEXTURE` — a custom texture; the body is texel data as a hex string;
 * - `//!BUFFER` — a uniform/storage buffer with `//!VAR` members; the optional body is
 *   its initial data as a hex string;
 * - `//!PARAM` — a tunable parameter; the body is its default value or `ENUM` option names;
 * - anything else — a hook pass; the body is GLSL with `hook()`.
 *
 * Directive order inside a block is free (Anime4K puts `DESC` first, FSRCNNX
 * puts it after `BIND` — both are one block as long as the directives are
 * contiguous). The leading license comment and any lines before the first
 * directive are discarded.
 */
public object UserShaderParser {

    private const val PREFIX = "//!"

    /** Directive keywords that always open a new block. */
    private val BLOCK_KEYWORDS = setOf("TEXTURE", "BUFFER", "PARAM")

    /**
     * Pass-only keywords that close a bodyless TEXTURE/BUFFER block. `DESC` is
     * excluded for PARAM blocks — they legitimately carry their own `//!DESC`.
     */
    private val PASS_KEYWORDS = setOf("DESC", "HOOK")
    private val PARAM_CLOSING_KEYWORDS = setOf("HOOK")

    /** Parses one mpv user-shader file; throws [UserShaderException] on malformed input. */
    public fun parse(source: String): ShaderDocument {
        val builder = DocumentBuilder()
        var block: Block? = null
        val body = StringBuilder()

        fun flush() {
            block?.let { builder.add(it, body.toString()) }
            block = null
            body.setLength(0)
        }

        for (rawLine in source.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith(PREFIX)) {
                if (block != null) body.appendLine(rawLine)
                continue // lines before the first directive (the license) are dropped
            }
            val keyword = line.removePrefix(PREFIX).substringBefore(' ').trim()
            val value = line.removePrefix(PREFIX).substringAfter(' ', "").trim()
            val closing = if (block?.kind == "PARAM") PARAM_CLOSING_KEYWORDS else PASS_KEYWORDS
            val startsBlock = body.isNotBlank() ||
                keyword in BLOCK_KEYWORDS ||
                (block?.isAuxiliary == true && keyword in closing)
            if (startsBlock) flush()
            (block ?: Block(keyword).also { block = it }).directives += keyword to value
        }
        flush()
        return builder.build()
    }

    /** A raw block: its first keyword (defines the kind) and all directives in order. */
    private class Block(firstKeyword: String) {
        val directives = mutableListOf<Pair<String, String>>()
        val kind: String = if (firstKeyword in BLOCK_KEYWORDS) firstKeyword else "PASS"
        val isAuxiliary: Boolean get() = kind != "PASS"

        fun single(keyword: String): String? = directives.lastOrNull { it.first == keyword }?.second
        fun all(keyword: String): List<String> = directives.filter { it.first == keyword }.map { it.second }
        fun flag(keyword: String): Boolean = directives.any { it.first == keyword }
    }

    private class DocumentBuilder {
        private val passes = mutableListOf<UserShaderPass>()
        private val textures = mutableListOf<ShaderTexture>()
        private val buffers = mutableListOf<ShaderBuffer>()
        private val params = mutableListOf<ShaderParam>()

        fun add(block: Block, body: String) {
            when (block.kind) {
                "TEXTURE" -> textures += texture(block, body)
                "BUFFER" -> buffers += buffer(block, body)
                "PARAM" -> params += param(block, body)
                else -> passes += pass(block, body)
            }
        }

        fun build() = ShaderDocument(passes, textures, buffers, params)
    }

    private fun pass(block: Block, body: String): UserShaderPass {
        val hooks = block.all("HOOK").filter { it.isNotEmpty() }
        return UserShaderPass(
            desc = block.single("DESC").orEmpty(),
            hooks = hooks.ifEmpty { listOf("MAIN") },
            // Without an explicit BIND, the pass still reads the hooked stage.
            binds = block.all("BIND").filter { it.isNotEmpty() }.ifEmpty { listOf(HOOKED) },
            save = block.single("SAVE") ?: HOOKED,
            width = block.single("WIDTH")?.let { RpnExpression.parse(it) },
            height = block.single("HEIGHT")?.let { RpnExpression.parse(it) },
            components = block.single("COMPONENTS")?.toIntOrNull() ?: DEFAULT_COMPONENTS,
            condition = block.single("WHEN")?.let { RpnExpression.parse(it) },
            offset = block.single("OFFSET")?.let { parseOffset(it) },
            compute = block.single("COMPUTE")?.let { parseCompute(it) },
            body = body.trimEnd(),
        )
    }

    private fun parseOffset(value: String): PassOffset {
        if (value.equals("ALIGN", ignoreCase = true)) return PassOffset(0f, 0f, align = true)
        val parts = value.split(WHITESPACE)
        val x = parts.getOrNull(0)?.toFloatOrNull()
            ?: throw UserShaderException("//!OFFSET: cannot parse '$value'")
        val y = parts.getOrNull(1)?.toFloatOrNull()
            ?: throw UserShaderException("//!OFFSET: cannot parse '$value'")
        return PassOffset(x, y, align = false)
    }

    private fun parseCompute(value: String): ComputeLayout {
        val parts = positiveDimensions("COMPUTE", value)
        if (parts.size != 2 && parts.size != 4) throw UserShaderException("//!COMPUTE: expected 2 or 4 sizes")
        return ComputeLayout(
            blockWidth = parts[0],
            blockHeight = parts[1],
            threadsWidth = parts.getOrElse(2) { parts[0] },
            threadsHeight = parts.getOrElse(3) { parts[1] },
        )
    }

    private fun positiveDimensions(directive: String, value: String): List<Int> =
        value.split(WHITESPACE).map { token ->
            token.toIntOrNull()?.takeIf { it > 0 }
                ?: throw UserShaderException("//!$directive: expected positive dimensions, got '$value'")
        }

    private fun texture(block: Block, body: String): ShaderTexture {
        val name = block.single("TEXTURE").takeUnless { it.isNullOrEmpty() }
            ?: throw UserShaderException("//!TEXTURE: missing name")
        val size = positiveDimensions("SIZE", block.single("SIZE").orEmpty())
        if (size.size > 3) throw UserShaderException("//!TEXTURE $name: too many dimensions")
        val storage = block.flag("STORAGE")
        val hex = body.filterNot { it.isWhitespace() }
        return ShaderTexture(
            name = name,
            width = size[0],
            height = size.getOrNull(1),
            depth = size.getOrNull(2),
            format = block.single("FORMAT").orEmpty(),
            filterLinear = block.single("FILTER").equals("LINEAR", ignoreCase = true),
            border = block.single("BORDER") ?: "CLAMP",
            storage = storage,
            data = if (hex.isEmpty()) null else decodeHex("TEXTURE $name", hex),
        )
    }

    private fun decodeHex(owner: String, hex: String): ByteArray {
        if (hex.length % 2 != 0) throw UserShaderException("//!$owner: odd hex data length")
        return ByteArray(hex.length / 2) { i ->
            val high = hexDigit(hex[i * 2])
            val low = hexDigit(hex[i * 2 + 1])
            if (high < 0 || low < 0) throw UserShaderException("//!$owner: invalid hex at byte $i")
            (high * 16 + low).toByte()
        }
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun buffer(block: Block, body: String): ShaderBuffer {
        val name = block.single("BUFFER").takeUnless { it.isNullOrEmpty() }
            ?: throw UserShaderException("//!BUFFER: missing name")
        val vars = block.all("VAR").map { declaration ->
            val type = declaration.substringBefore(' ')
            val varName = declaration.substringAfter(' ', "").trim()
            if (varName.isEmpty()) throw UserShaderException("//!BUFFER $name: bad //!VAR '$declaration'")
            BufferVar(type, varName)
        }
        val hex = body.filterNot { it.isWhitespace() }
        return ShaderBuffer(
            name,
            vars,
            storage = block.flag("STORAGE"),
            data = if (hex.isEmpty()) null else decodeHex("BUFFER $name", hex),
        )
    }

    private fun param(block: Block, body: String): ShaderParam {
        val name = block.single("PARAM").takeUnless { it.isNullOrEmpty() }
            ?: throw UserShaderException("//!PARAM: missing name")
        val typeTokens = block.single("TYPE").orEmpty().split(WHITESPACE).filter { it.isNotEmpty() }
        val modifiers = setOf("ENUM", "DEFINE", "DYNAMIC", "CONSTANT")
        fun bound(key: String): Float? = block.single(key)?.let { raw ->
            raw.toFloatOrNull()?.takeIf { it.isFinite() }
                ?: throw UserShaderException("//!PARAM $name: invalid $key '$raw'")
        }
        val minimum = bound("MINIMUM")
        val maximum = bound("MAXIMUM")
        if (minimum != null && maximum != null && minimum > maximum) {
            throw UserShaderException("//!PARAM $name: MINIMUM $minimum exceeds MAXIMUM $maximum")
        }
        val enum = "ENUM" in typeTokens
        val default = body.trim()
        val options = if (enum) enumOptions(default) else emptyList()
        return ShaderParam(
            name = name,
            desc = block.single("DESC").orEmpty(),
            type = typeTokens.lastOrNull { it !in modifiers }.orEmpty(),
            define = "DEFINE" in typeTokens,
            dynamic = "DYNAMIC" in typeTokens,
            constant = "CONSTANT" in typeTokens,
            enum = enum,
            minimum = if (options.isEmpty()) minimum else 0f,
            maximum = if (options.isEmpty()) maximum else options.lastIndex.toFloat(),
            default = default,
        )
    }

    /** Pseudo-name of the current hooked stage in mpv (`HOOKED_tex`, `SAVE HOOKED`). */
    internal const val HOOKED: String = "HOOKED"
    private const val DEFAULT_COMPONENTS = 4
    private val WHITESPACE = Regex("\\s+")
}
