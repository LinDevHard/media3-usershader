package com.rinwave.media3.usershader.internal.glsl

import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.optimization.ConvolutionPrecision
import com.rinwave.media3.usershader.internal.optimization.SecondOutput
import com.rinwave.media3.usershader.internal.optimization.SharedMemory
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import com.rinwave.media3.usershader.internal.parser.UserShaderPass
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram

/**
 * Generates the GLSL ES around an mpv user-shader pass's `hook()` body so that
 * it compiles unchanged — as a fragment shader for ordinary passes and as a
 * compute shader for `//!COMPUTE` passes.
 *
 * For each `//!BIND <n>` the mpv body may reference a set of symbols:
 * `<n>_tex(vec2)`, `<n>_texOff(off)`, `<n>_raw`, `<n>_pos`, `<n>_size`,
 * `<n>_pt`, `<n>_off`, `<n>_mul`, `<n>_rot`, `<n>_map(ivec2)` and (on ES 3.1)
 * `<n>_gather(pos, c)`. The sampler uniform is the bare bind name, as in mpv —
 * custom `//!TEXTURE` LUTs are sampled directly by name (`texture(ravu_lut3, …)`)
 * and `<n>_raw` aliases it. `texOff` is a macro with a `vec2()` argument
 * conversion because shaders call it with `ivec2` and scalar arguments.
 *
 * The spec's global symbols (`frame`, `random`, `input_size`, `target_size`,
 * `tex_offset`, `linearize()`, `delinearize()`) are declared for every pass; the
 * GLSL compiler drops the unused ones, and [UserShaderProgram] sets only the
 * active uniforms.
 *
 * Intermediate textures are `GL_RGBA16F` (needed because CNN feature maps go beyond
 * [0,1] and go negative), so all the math is in `highp`. [ConvolutionPrecision] may lower
 * the convolutions of a compute pass on request.
 */
internal object ShaderPreamble {

    private const val VERTEX_BODY = """in vec4 a_position;
out vec2 v_texcoord;
void main() {
  gl_Position = a_position;
  v_texcoord = a_position.xy * 0.5 + 0.5;
}
"""

    /** For the presenter, whose fragment is always ES 3.00. */
    const val VERTEX_SHADER = "#version 300 es\n$VERTEX_BODY"

    /**
     * The `#version` line for pass programs. GLSL ES requires every stage of a
     * linked program to share one version, so the vertex and fragment shaders
     * of a pass must both come from here.
     */
    fun glslVersion(caps: RuntimeCapabilities): String =
        if (caps.gather) "#version 310 es" else "#version 300 es"

    /** The fullscreen-quad vertex shader at the same version as [fragmentShader] for [caps]. */
    fun vertexShader(caps: RuntimeCapabilities): String = "${glslVersion(caps)}\n$VERTEX_BODY"

    /**
     * Uniform name of the sampler for input [bind] — the bare bind name, as in
     * mpv: custom `//!TEXTURE` LUTs are sampled directly by name
     * (ravu: `texture(ravu_lut3, …)`), and `<bind>_raw` aliases it.
     */
    fun samplerUniform(bind: String): String = if (bind == "in" || bind == "out") "us_sampler_$bind" else bind

    /** Uniform name of the size (in texels) for input [bind]. */
    fun sizeUniform(bind: String): String = "${bind}_size"

    /** Uniform name of the texel step (1/size) for input [bind]. */
    fun pointUniform(bind: String): String = "${bind}_pt"

    /** Names of the global uniforms every pass may reference (spec globals). */
    const val UNIFORM_FRAME = "frame"
    const val UNIFORM_RANDOM = "random"
    const val UNIFORM_INPUT_SIZE = "input_size"
    const val UNIFORM_TARGET_SIZE = "target_size"
    const val UNIFORM_TEX_OFFSET = "tex_offset"

    /**
     * Assembles the full fragment shader for pass [pass].
     * [hook] — the hook point the pass actually fired on (its `HOOKED`); a pass
     * with several `//!HOOK`s builds a separate program per firing.
     * Live parameters become uniforms. Fixed parameters use [paramValues] or defaults.
     * [caps] — gather symbols and `#version 310 es` are emitted only when available.
     * [isFinal] — the last pass of the graph: we write into the Media3 output texture
     * with alpha=1 (intermediate passes keep all 4 channels as-is).
     */
    @Suppress("LongParameterList")
    fun fragmentShader(
        pass: UserShaderPass,
        hook: String = pass.hooks.first(),
        document: ShaderDocument = ShaderDocument.EMPTY,
        caps: RuntimeCapabilities = RuntimeCapabilities.BASELINE,
        isFinal: Boolean = false,
        paramValues: Map<String, Float> = emptyMap(),
        second: SecondOutput? = null,
    ): String = adapt(fragmentSource(pass, hook, document, caps, isFinal, paramValues, second))

    /** [fragmentShader] before it is adapted to GLSL ES. */
    @Suppress("LongParameterList")
    fun fragmentSource(
        pass: UserShaderPass,
        hook: String,
        document: ShaderDocument,
        caps: RuntimeCapabilities,
        isFinal: Boolean,
        paramValues: Map<String, Float>,
        second: SecondOutput?,
    ): String = buildString {
        appendLine(glslVersion(caps))
        val params = PreambleParams(pass, document, paramValues + pass.parameterValues)
        val body = appendExtensionHeader(pass.body, params)
        appendLine("precision highp float;")
        appendLine("precision highp sampler2D;")
        appendLine("precision highp sampler3D;")
        appendLine("in vec2 v_texcoord;")
        if (second == null) appendLine("out vec4 frag_out;") else {
            appendLine("layout(location = 0) out vec4 frag_out;")
            appendLine("layout(location = 1) out vec4 frag_second;")
        }
        appendGlobals()
        append(params.remaining())
        val binds = pass.binds.distinct()
        for (bind in binds) {
            appendBind(bind, document, pass.body, posExpression = "v_texcoord", gather = caps.gather)
        }
        appendStageAlias(binds, UserShaderParser.HOOKED, hook, gather = caps.gather)
        appendLine()
        appendLine(body)
        appendLine()
        appendLine("void main() {")
        if (isFinal) {
            appendLine("  frag_out = vec4(hook().rgb, 1.0);")
        } else {
            appendLine("  frag_out = hook();")
        }
        if (second != null) appendLine("  frag_second = ${second.value};")
        appendLine("}")
    }

    /**
     * Assembles the compute shader for a `//!COMPUTE` pass. The body defines
     * `void hook()` and writes through `out_image`; `<bind>_pos` maps the
     * invocation id into texel coordinates, as in mpv.
     */
    fun computeShader(
        pass: UserShaderPass,
        hook: String = pass.hooks.first(),
        document: ShaderDocument = ShaderDocument.EMPTY,
        paramValues: Map<String, Float> = emptyMap(),
        sharedMemoryLimit: Int = Int.MAX_VALUE,
        precision: ComputePrecision = ComputePrecision.HIGH,
    ): String {
        val layout = requireNotNull(pass.compute) { "not a compute pass: '${pass.desc}'" }
        return adaptCompute(computeSource(pass, layout, hook, document, paramValues), layout, sharedMemoryLimit, precision)
    }

    /** Turns [computeSource] into what [computeShader] returns. */
    fun adaptCompute(source: String, layout: ComputeLayout, sharedMemoryLimit: Int, precision: ComputePrecision): String =
        SharedMemory.fit(ConvolutionPrecision.apply(adapt(source), precision), layout, sharedMemoryLimit)

    fun computeSource(
        pass: UserShaderPass,
        layout: ComputeLayout,
        hook: String,
        document: ShaderDocument,
        paramValues: Map<String, Float>,
    ): String = buildString {
        appendLine("#version 310 es")
        val params = PreambleParams(pass, document, paramValues + pass.parameterValues)
        val body = appendExtensionHeader(pass.body, params)
        appendLine("precision highp float;")
        appendLine("precision highp sampler2D;")
        appendLine("precision highp sampler3D;")
        appendLine("precision highp image2D;")
        appendLine(
            "layout(local_size_x = ${layout.threadsWidth}, " +
                "local_size_y = ${layout.threadsHeight}, local_size_z = 1) in;",
        )
        appendLine("layout(rgba16f, binding = 0) uniform writeonly highp image2D out_image;")
        appendGlobals()
        append(params.remaining())
        val binds = pass.binds.distinct()
        for (bind in binds) {
            appendBind(
                bind,
                document,
                pass.body,
                posExpression = "(vec2(gl_GlobalInvocationID.xy) + vec2(0.5)) / vec2(imageSize(out_image))",
                gather = true,
            )
        }
        appendStageAlias(binds, UserShaderParser.HOOKED, hook, gather = true)
        appendLine()
        appendLine(uniformTileLoops(body))
        appendLine()
        appendLine("void main() {")
        appendLine("  hook();")
        appendLine("}")
    }

    // CuNNy fills its tile border with `int ay = xy.y + y; if (ay >= 10) break;`.
    private val tileLoopExit = Regex("""(\bint (a[xy]) = xy\.[xy] \+ [xy];\s*if \(\2 >= \d+\)) break;""")

    /**
     * Adreno loses `barrier()` synchronization after a loop that some invocations
     * leave early, and whole workgroups turn to noise. The index only grows, so
     * skipping the remaining iterations gives the same result as leaving the loop.
     */
    private fun uniformTileLoops(body: String): String =
        if ("shared " in body && "barrier()" in body) body.replace(tileLoopExit, "$1 continue;") else body

    private val lowDefaultPrecision = Regex("""\bprecision\s+(?:mediump|lowp)\s+(float|int)\b""")

    /**
     * mpv and libplacebo always compute in `highp`. A shader that lowers the default, such as
     * AMD FSR 1, also lowers it for texture positions, and Adreno then misses texels. A
     * qualifier on one variable stays.
     */
    fun adapt(shader: String): String {
        val precise = shader.replace(lowDefaultPrecision, "precision highp $1")
        return GatherCoordinates.nudge(LocalDeclarations.adapt(PortableMacros.expand(precise)))
    }
}
