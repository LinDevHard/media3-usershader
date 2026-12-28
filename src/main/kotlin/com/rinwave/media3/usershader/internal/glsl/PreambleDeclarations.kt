package com.rinwave.media3.usershader.internal.glsl

import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderParam
import com.rinwave.media3.usershader.internal.gl.ShaderTextureFormats
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble.UNIFORM_FRAME
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble.UNIFORM_INPUT_SIZE
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble.UNIFORM_RANDOM
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble.UNIFORM_TARGET_SIZE
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble.UNIFORM_TEX_OFFSET
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble.pointUniform
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble.samplerUniform
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble.sizeUniform
import com.rinwave.media3.usershader.internal.parser.ShaderBuffer
import com.rinwave.media3.usershader.internal.parser.ShaderTexture
import com.rinwave.media3.usershader.internal.parser.UserShaderPass
import com.rinwave.media3.usershader.internal.parser.scalarType

// What ShaderPreamble declares before the body of a pass: its extensions, globals, parameters and binds.

private val headerToken = Regex("""\s+|//[^\n]*|/\*[\s\S]*?\*/|#[^\n]*(?:(?<=\\)\n[^\n]*)*""")
private val headerDirective = Regex("""#[ \t]*(\w+)""")

/**
 * Moves the directives that lead [source], up to its last `#extension`, before the
 * declarations and returns the rest. A conditional block moves whole or not at all:
 * one that also holds code stays in the body.
 */
internal fun StringBuilder.appendExtensionHeader(source: String, params: PreambleParams): String {
    if ("extension" !in source) return source
    var offset = 0
    var end = 0
    var depth = 0
    var extension = false
    while (offset < source.length) {
        val token = headerToken.matchAt(source, offset) ?: break
        offset = token.range.last + 1
        when (headerDirective.matchAt(token.value, 0)?.groupValues?.get(1)) {
            null -> continue
            "if", "ifdef", "ifndef" -> depth++
            "endif" -> depth--
            "extension" -> extension = true
        }
        if (extension && depth == 0) {
            end = offset
            extension = false
        }
    }
    if (end == 0) return source
    val header = source.substring(0, end)
    if (headerDirective.findAll(header).any { it.groupValues[1].startsWith("if") }) append(params.takeMacros())
    appendLine(header)
    return source.substring(end)
}

/** Spec globals available to every pass (unused ones are dropped by the compiler). */
internal fun StringBuilder.appendGlobals() {
    appendLine("uniform int $UNIFORM_FRAME;")
    appendLine("uniform float $UNIFORM_RANDOM;")
    appendLine("uniform vec2 $UNIFORM_INPUT_SIZE;")
    appendLine("uniform vec2 $UNIFORM_TARGET_SIZE;")
    appendLine("uniform vec2 $UNIFORM_TEX_OFFSET;")
    // SDR working space of the Media3 pipeline is electrical RGB; a pure-power
    // gamma 2.2 approximation stands in for the source transfer until the
    // LINEAR/SIGMOID stage emulation lands (plan phase 2).
    // They are macros, as in libplacebo, so a shader's own `#ifndef linearize` fallback
    // is skipped instead of redefining the function.
    appendLine("vec4 us_linearize(vec4 color) { return vec4(pow(max(color.rgb, vec3(0.0)), vec3(2.2)), color.a); }")
    appendLine(
        "vec4 us_delinearize(vec4 color) " +
            "{ return vec4(pow(max(color.rgb, vec3(0.0)), vec3(1.0 / 2.2)), color.a); }",
    )
    appendLine("#define linearize us_linearize")
    appendLine("#define delinearize us_delinearize")
}

/**
 * `//!PARAM` blocks as compile-time constants or defines with their effective values.
 * An `#extension` condition may test the macros, so they can be taken ahead of the rest.
 */
internal class PreambleParams(pass: UserShaderPass, document: ShaderDocument, values: Map<String, Float>) {
    private val macros = StringBuilder()
    private val all = StringBuilder()
    private val declarations = StringBuilder()
    private var taken = false

    init {
        appendParams(all, all, pass, document, values)
        appendParams(macros, declarations, pass, document, values)
    }

    fun takeMacros(): CharSequence = macros.also { taken = true }

    fun remaining(): CharSequence = if (taken) declarations else all
}

private fun appendParams(
    macros: StringBuilder,
    declarations: StringBuilder,
    pass: UserShaderPass,
    document: ShaderDocument,
    values: Map<String, Float>,
) {
    for (param in pass.parameters ?: document.params) {
        if (param.name in document.dynamicNames && param.name !in pass.parameterValues) {
            declarations.appendLine("uniform highp ${param.scalarType} ${param.name};")
            macros.appendOptions(param)
            continue
        }
        val override = values[param.name]
        // ENUM params carry int semantics even without an explicit type token.
        val typeToken = if (param.enum && param.type.isEmpty()) "int" else param.type
        if (param.define) {
            // A define default may be non-numeric (e.g. an identifier) — only a
            // numeric override replaces it.
            val value = override?.let { typeToken.glslLiteral(param.effective(it).toString()) }
                ?: param.initialValue
            macros.appendLine("#define ${param.name} $value")
        } else {
            val type = typeToken.ifEmpty { "float" }
            val raw = override?.let { param.effective(it).toString() } ?: param.initialValue
            declarations.appendLine("const $type ${param.name} = ${typeToken.glslLiteral(raw)};")
        }
        macros.appendOptions(param)
    }
}

private val ShaderParam.initialValue: String get() = if (optionNames.isEmpty()) default else "0"

/** `ENUM` option names stand for their index, so a body can test `mode == mirror`. */
private fun StringBuilder.appendOptions(param: ShaderParam) {
    param.optionNames.forEachIndexed { index, name ->
        if (identifier.matches(name)) appendLine("#define $name $index")
    }
}

private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]*")

/** Formats a `//!PARAM` value as a literal of its GLSL type. */
private fun String.glslLiteral(value: String): String = when (this) {
    "int" -> value.toFloatOrNull()?.toInt()?.toString() ?: value
    "uint" -> (value.toFloatOrNull()?.toInt()?.toString() ?: value) + "u"
    else -> (value.toFloatOrNull() ?: 0f).toString()
}

/** A bind is a buffer block, a storage image, or an ordinary sampled texture. */
internal fun StringBuilder.appendBind(
    bind: String,
    document: ShaderDocument,
    body: String,
    posExpression: String,
    gather: Boolean,
) {
    val buffer = document.buffers.firstOrNull { it.name == bind }
    if (buffer != null) {
        appendBufferBlock(buffer, document)
        return
    }
    val texture = document.textures.firstOrNull { it.name == bind }
    if (texture?.storage == true) {
        appendStorageImage(texture, document, body)
        return
    }
    if (texture?.isVolume == true) {
        // libplacebo gives a custom texture only its name and `_tex`; the 2D helpers have no 3D meaning.
        appendLine("uniform sampler3D ${samplerUniform(bind)};")
        appendLine("#define ${bind}_raw ${samplerUniform(bind)}")
        appendLine("#define ${bind}_tex(p) textureLod(${samplerUniform(bind)}, p, 0.0)")
        return
    }
    appendBindSymbols(bind, posExpression, gather)
}

/** A `//!BUFFER` block: std430 SSBO when `STORAGE`, std140 UBO otherwise. */
private fun StringBuilder.appendBufferBlock(buffer: ShaderBuffer, document: ShaderDocument) {
    val declaration = if (buffer.storage) {
        "layout(std430, binding = ${ShaderBindings.ssboBinding(document, buffer.name)}) coherent buffer"
    } else {
        "layout(std140, binding = ${ShaderBindings.uboBinding(document, buffer.name)}) uniform"
    }
    appendLine("$declaration ${buffer.name} {")
    buffer.vars.forEach { appendLine("  ${it.type} ${it.name};") }
    appendLine("};")
}

/**
 * A `//!TEXTURE … STORAGE` image with the size symbols. ES 3.1 requires a
 * `readonly`/`writeonly` qualifier for formats other than `r32f`, so the
 * access mode is derived from how the pass body uses the image.
 */
private fun StringBuilder.appendStorageImage(
    texture: ShaderTexture,
    document: ShaderDocument,
    body: String,
) {
    val qualifier = checkNotNull(ShaderTextureFormats.imageFormatQualifier(texture.format))
    val unit = ShaderBindings.imageUnit(document, texture.name)
    val access = when (ShaderBindings.imageAccess(body, texture.name)) {
        ShaderBindings.ImageAccess.READ -> "readonly "
        ShaderBindings.ImageAccess.WRITE -> "writeonly "
        ShaderBindings.ImageAccess.READ_WRITE -> ""
    }
    appendLine(
        "layout($qualifier, binding = $unit) uniform coherent ${access}highp image2D ${texture.name};",
    )
    appendLine("uniform vec2 ${sizeUniform(texture.name)};")
    appendLine("uniform vec2 ${pointUniform(texture.name)};")
}

/** The full per-bind symbol set of the spec on top of one `sampler2D`. */
private fun StringBuilder.appendBindSymbols(bind: String, posExpression: String, gather: Boolean) {
    appendLine("uniform sampler2D ${samplerUniform(bind)};")
    appendLine("uniform vec2 ${sizeUniform(bind)};")
    appendLine("uniform vec2 ${pointUniform(bind)};")
    appendLine("vec2 ${bind}_map(ivec2 id) { return (vec2(id) + vec2(0.5)) * ${pointUniform(bind)}; }")
    appendLine("#define ${bind}_pos ($posExpression)")
    appendLine("#define ${bind}_raw ${samplerUniform(bind)}")
    appendLine("#define ${bind}_off vec2(0.0)")
    appendLine("#define ${bind}_mul 1.0")
    appendLine("#define ${bind}_rot mat2(1.0)")
    // Level 0 explicitly, as libplacebo samples: depth-to-space passes jump
    // between neighbouring texels, so implicit derivatives would be garbage
    // if a bound texture ever carried mip levels (and compute has none).
    appendLine("vec4 ${bind}_tex(vec2 p) { return textureLod(${samplerUniform(bind)}, p, 0.0); }")
    // A macro, as in mpv: shaders call texOff with ivec2/float arguments too,
    // and GLSL ES has no implicit int→float conversion for a function call.
    appendLine("#define ${bind}_texOff(off) ${bind}_tex(${bind}_pos + vec2(off) * ${pointUniform(bind)})")
    if (gather) {
        appendLine("#define ${bind}_gather(pos, c) textureGather(${samplerUniform(bind)}, pos, c)")
    }
}

/**
 * Adds an alias between `HOOKED` and the hooked-stage name over the sampler
 * actually bound from them: symbols `<target>_tex/_texOff/_pos/_pt/_size/…`
 * reference the already-declared `<source>_*`.
 */
internal fun StringBuilder.appendStageAlias(
    binds: List<String>,
    hooked: String,
    hookName: String,
    gather: Boolean,
) {
    val (target, source) = when {
        hooked in binds && hookName !in binds -> hookName to hooked
        hookName in binds && hooked !in binds -> hooked to hookName
        else -> return
    }
    appendLine("#define ${target}_pos ${source}_pos")
    appendLine("#define ${target}_pt ${pointUniform(source)}")
    appendLine("#define ${target}_size ${sizeUniform(source)}")
    appendLine("#define ${target}_raw ${samplerUniform(source)}")
    appendLine("#define ${target}_off vec2(0.0)")
    appendLine("#define ${target}_mul 1.0")
    appendLine("#define ${target}_rot mat2(1.0)")
    appendLine("vec4 ${target}_tex(vec2 p) { return ${source}_tex(p); }")
    appendLine("#define ${target}_texOff(off) ${source}_texOff(off)")
    appendLine("vec2 ${target}_map(ivec2 id) { return ${source}_map(id); }")
    if (gather) {
        appendLine("#define ${target}_gather(pos, c) ${source}_gather(pos, c)")
    }
}
