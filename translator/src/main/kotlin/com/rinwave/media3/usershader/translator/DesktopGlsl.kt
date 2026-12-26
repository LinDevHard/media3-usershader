package com.rinwave.media3.usershader.translator

import com.rinwave.media3.usershader.UserShaderException

/** A shader for a desktop GLSL compiler, and the GLSL ES version it came from. */
internal class DesktopGlsl private constructor(val text: String, val esVersion: Int) {
    companion object {
        private val version = Regex("""^#version (300|310|320) es\n""")
        private val float16Extension = Regex("""(?m)^[ \t]*#[ \t]*extension\b[^\n]*(?:float16|half_float)[^\n]*$""")
        private val condition = Regex("""(?m)^[ \t]*#[ \t]*(?:if|ifdef|ifndef|elif)\b[^\n]*$""")
        private val float16Macro = Regex("""\bGL_\w*(?:float16|half_float)\w*""")
        private val float16Type = Regex("""\b(?:float16_t|f16vec[234]|f16mat[234])\b""")

        /** GLSL ES has no explicit variants. Their plain forms may pick either method. */
        private val derivatives = listOf("dFdx", "dFdy", "fwidth").flatMap { name ->
            listOf("Coarse", "Fine").map { "#define $name$it $name" }
        }
        private val float16Types = listOf("#define float16_t float") +
            listOf("vec", "mat").flatMap { kind -> (2..4).map { "#define f16$kind$it $kind$it" } }

        /**
         * No GLES driver here has 16-bit floats, but glslang offers them. The extension is hidden, so
         * a shader takes its own fallback. One without a fallback gets 32-bit types under those names.
         */
        fun from(source: String): DesktopGlsl {
            val header = version.find(source) ?: throw UserShaderException("not a GLSL ES 3 shader")
            val body = source.substring(header.range.last + 1)
                .replace(float16Extension, "")
                .replace(condition) { it.value.replace(float16Macro, "US_NO_FLOAT16") }
            val definitions = if (float16Type.containsMatchIn(body)) derivatives + float16Types else derivatives
            // `#line` keeps the line numbers of error messages.
            val text = "#version 450 core\n" + definitions.joinToString("\n") + "\n#line 2\n" + body
            return DesktopGlsl(text, header.groupValues[1].toInt())
        }
    }
}
