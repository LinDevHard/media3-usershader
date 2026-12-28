package com.rinwave.media3.usershader

import android.opengl.GLES20
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.gl.compileShaderProgram
import com.rinwave.media3.usershader.internal.gl.stages
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.checkComputeResources

/** Outcome of checking a shader against the runtime and, optionally, a device. */
public sealed interface ShaderCheck {
    /** Runs on this device (or, without a device, on a full ES 3.1 GPU). */
    public data object Ok : ShaderCheck

    /** Broken everywhere: not an mpv user shader, or a graph the runtime cannot plan. */
    public data class Invalid(public val reason: String) : ShaderCheck

    /** A valid shader this device cannot run (needs ES 3.1 or FP16 render targets, or its compiler rejects the GLSL). */
    public data class Unsupported(public val reason: String) : ShaderCheck
}

/**
 * Import-time validation of an mpv user-shader file for the Media3 runtime.
 * Public: the shader-import UI calls this before storing the file so the user
 * sees a reason instead of a silent passthrough at playback time.
 */
public object UserShaderValidator {

    private const val PROBE_WIDTH = 1920
    private const val PROBE_HEIGHT = 1080
    private const val PROBE_SCALE = 4

    /** Output/input ratios that open the usual `//!WHEN` gates: upscale, native and downscale. */
    private val COMPILE_SCALES = listOf(4f, 2f, 1f, 0.5f, 0.25f)

    /**
     * Parses the source and dry-plans it at a nominal size with every
     * capability enabled. Returns null when the shader is usable, otherwise a
     * human-readable problem. A shader whose hooks never fire here (only
     * unsupported planes) is reported too — it would silently do nothing.
     */
    public fun validate(source: String): String? = (check(source) as? ShaderCheck.Invalid)?.reason

    /**
     * Like [validate], and additionally decides whether [gpu] can run the
     * shader. A null [gpu] (unknown device) only checks validity.
     */
    public fun check(source: String, gpu: GpuCapabilities? = null): ShaderCheck {
        val document = try {
            UserShaderParser.parse(source)
        } catch (e: UserShaderException) {
            return ShaderCheck.Invalid(e.message.orEmpty())
        }
        return check(document, gpu)
    }

    /**
     * [check], then compiles the shader with this device's driver. The dry run
     * cannot see GLSL errors, which otherwise surface as a passthrough during
     * playback. [ShaderCheck.Unsupported] carries the pass name and the driver's
     * message.
     *
     * Compiles every pass that is active at 0.25x to 4x scale with [paramValues].
     * Passes that stay off are not checked. Blocks for as long as the driver
     * needs, up to tens of seconds for large neural networks: call it on a
     * worker thread. The caller's GL context is kept.
     */
    public fun checkOnDevice(source: String, paramValues: Map<String, Float> = emptyMap()): ShaderCheck {
        val document = try {
            UserShaderParser.parse(source)
        } catch (e: UserShaderException) {
            return ShaderCheck.Invalid(e.message.orEmpty())
        }
        return checkOnDevice(document, paramValues)
    }

    /** [checkOnDevice] for an already parsed document or a merged chain. */
    public fun checkOnDevice(document: ShaderDocument, paramValues: Map<String, Float> = emptyMap()): ShaderCheck {
        val dryRun = check(document, null)
        if (dryRun != ShaderCheck.Ok) return dryRun
        val gpu = GpuCapabilities.probe() ?: return ShaderCheck.Unsupported("no OpenGL ES 3 context is available")
        val planned = check(document, gpu)
        if (planned != ShaderCheck.Ok) return planned
        val egl = OffscreenEgl.create() ?: return ShaderCheck.Unsupported("no OpenGL ES 3 context is available")
        return try {
            if (!egl.makeCurrent()) throw UserShaderException("could not make the offscreen GL context current")
            compile(document, gpu.runtimeCapabilities(), paramValues)
            ShaderCheck.Ok
        } catch (e: UserShaderException) {
            ShaderCheck.Unsupported(e.message.orEmpty())
        } finally {
            egl.destroy()
        }
    }

    private fun compile(document: ShaderDocument, caps: RuntimeCapabilities, paramValues: Map<String, Float>) {
        val compiled = mutableSetOf<List<Pair<Int, String>>>()
        for (plan in activePlans(document, caps, paramValues)) {
            plan.checkComputeResources(document)
            for (step in plan.passes) {
                val stages = step.stages(document, caps, paramValues).map { it.type to it.text }
                if (!compiled.add(stages)) continue
                try {
                    GLES20.glDeleteProgram(compileShaderProgram(stages))
                } catch (e: UserShaderException) {
                    throw UserShaderException("pass '${step.pass.desc}': ${e.message}", e)
                }
            }
        }
    }

    /** Plans at each of [COMPILE_SCALES], with and without a scaler, which some post-scale hooks wait for. A size the graph cannot plan at is left to playback. */
    internal fun activePlans(
        document: ShaderDocument,
        caps: RuntimeCapabilities,
        paramValues: Map<String, Float>,
    ): List<GraphPlan> = COMPILE_SCALES.flatMap { scale -> listOf(scale to null, scale to ShaderScaler.Bilinear) }.mapNotNull { (scale, scaler) ->
        try {
            ShaderGraphPlanner.plan(
                document,
                PROBE_WIDTH,
                PROBE_HEIGHT,
                (PROBE_WIDTH * scale).toInt(),
                (PROBE_HEIGHT * scale).toInt(),
                caps,
                paramValues,
                scaler,
            )
        } catch (_: UserShaderException) {
            null
        }
    }

    /** [check] for an already parsed document (several files merged count as one chain). */
    public fun check(document: ShaderDocument, gpu: GpuCapabilities? = null): ShaderCheck {
        if (document.passes.isEmpty()) return ShaderCheck.Invalid("no hook passes found — not an mpv user shader?")
        planProblem(document, RuntimeCapabilities.ES31)?.let { return ShaderCheck.Invalid(it) }
        if (gpu == null) return ShaderCheck.Ok
        if (!gpu.fp16Renderable) {
            return ShaderCheck.Unsupported("this GPU cannot render to FP16 textures")
        }
        val problem = planProblem(document, gpu.runtimeCapabilities()) ?: return ShaderCheck.Ok
        return ShaderCheck.Unsupported(problem)
    }

    private fun planProblem(document: ShaderDocument, caps: RuntimeCapabilities): String? = try {
        val plan = ShaderGraphPlanner.plan(
            document,
            PROBE_WIDTH,
            PROBE_HEIGHT,
            PROBE_WIDTH * PROBE_SCALE,
            PROBE_HEIGHT * PROBE_SCALE,
            caps,
        )
        if (plan.passes.isEmpty() && plan.skipped.isNotEmpty()) {
            "hooks never fire in this pipeline: ${plan.skipped.joinToString()}"
        } else {
            null
        }
    } catch (e: UserShaderException) {
        e.message
    }
}
