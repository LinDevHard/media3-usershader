package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderScaler
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.gl.ShaderTextureFormats
import com.rinwave.media3.usershader.internal.glsl.BufferLayout
import com.rinwave.media3.usershader.internal.glsl.ShaderBindings
import com.rinwave.media3.usershader.internal.optimization.SecondOutput
import com.rinwave.media3.usershader.internal.optimization.WorkgroupSize
import com.rinwave.media3.usershader.internal.parser.RpnExpression
import com.rinwave.media3.usershader.internal.parser.ShaderTexture
import com.rinwave.media3.usershader.internal.parser.UserShaderPass
import kotlin.math.roundToInt

/** A graph pass with its fired hook, canonical frame slot and output resolution. */
internal data class PlannedPass(
    val pass: UserShaderPass,
    /** The raw hook point the pass fired on (`PREKERNEL`, `OUTPUT`, …) — its `HOOKED`. */
    val hook: String,
    /** The canonical frame slot of that hook (`MAIN`, `LUMA`, `LINEAR`, `POSTKERNEL`, …). */
    val stage: String,
    val outWidth: Int,
    val outHeight: Int,
    /** Another texture written by the same draw, see [com.rinwave.media3.usershader.internal.optimization.merged]. */
    val second: SecondOutput? = null,
    /** The planned passes that a merged one replaces, otherwise empty. */
    val parts: List<PlannedPass> = emptyList(),
)

/** Result of planning the graph: the executable passes in firing order. */
internal data class GraphPlan(
    val passes: List<PlannedPass>,
    val outputWidth: Int,
    val outputHeight: Int,
    /** DESCs of passes whose hooks never fire in this pipeline (mpv skips those too). */
    val skipped: List<String>,
    /** The frame slot the present pass reads (`MAIN`, or `POSTKERNEL` when post hooks ran). */
    val presentSlot: String = ShaderStages.MAIN,
    /** Accumulated `//!OFFSET` of the frame in pixels; compensated by the present pass. */
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

/**
 * Statically runs a user-shader pass graph: expands `//!HOOK`s into firings in
 * mpv pipeline order (`LUMA→CHROMA→…→MAIN→LINEAR→SIGMOID→PREKERNEL→POSTKERNEL→…`,
 * document order within a hook point), computes the size of every intermediate
 * texture from the `//!WIDTH/HEIGHT` RPN formulas, cuts passes with a false
 * `//!WHEN`, and skips passes whose hooks never occur in the pipeline.
 *
 * `LUMA`/`CHROMA` hooks run on virtual planes synthesized from the RGB frame
 * (full-res Y and half-res CbCr, BT.709 full-range) and merged back into `MAIN`
 * at the final LUMA size — this is how FSRCNNX-style luma doublers upscale the
 * frame. `LINEAR`/`SIGMOID` hooks are emulated with synthetic conversion passes
 * around them. `//!OFFSET` shifts accumulate on the frame and are compensated by
 * the present pass; `ALIGN` resets the accumulator.
 *
 * With a [ShaderScaler] the frame is resized to the output size before the first
 * post-scale hook, or at the end when there is none. The scaler also undoes the
 * accumulated `//!OFFSET`. Without one the post-scale slot starts as `MAIN`.
 *
 * `OUTPUT` in RPN expressions is the target-size pseudo-texture (for gating
 * `//!WHEN`); hooking `OUTPUT` runs on the post-scale slot. Bare `//!PARAM`
 * names in expressions resolve to their effective values ([plan]'s
 * `paramValues` overrides clamped to the params' bounds, defaults otherwise),
 * so a `//!WHEN`-gated pass is re-decided whenever a value change re-plans.
 *
 * `//!TEXTURE` blocks are sized statically and validated at bind time (see
 * [ShaderTextureFormats]); the program uploads them as LUTs, creates
 * `STORAGE` images, and allocates `//!BUFFER` blocks (compute passes on
 * ES 3.1 only). Anything the device cannot run fails the plan with
 * [UserShaderException] — the runtime catches it and degrades the whole
 * chain to passthrough instead of silently rendering garbage.
 */
internal object ShaderGraphPlanner {

    @Suppress("LongParameterList")
    fun plan(
        document: ShaderDocument,
        inputWidth: Int,
        inputHeight: Int,
        outputWidth: Int,
        outputHeight: Int,
        caps: RuntimeCapabilities = RuntimeCapabilities.BASELINE,
        paramValues: Map<String, Float> = emptyMap(),
        scaler: ShaderScaler? = null,
    ): GraphPlan {
        validateResourceNames(document)
        val stages = FrameStages(document.textures, inputWidth, inputHeight, outputWidth, outputHeight, caps.gather, scaler)
        val planner = PassPlanner(document, stages, caps, paramValues)
        val skipped = mutableListOf<String>()
        expandFirings(document.passes, skipped, caps).forEach(planner::add)
        return stages.finish(skipped)
    }

    private val resourceName = Regex("[A-Za-z_][A-Za-z0-9_]*")

    // Check before associateBy would silently keep only the last declaration.
    private fun validateResourceNames(document: ShaderDocument) {
        val names = mutableSetOf<String>()
        fun declare(name: String) {
            if (!resourceName.matches(name)) throw UserShaderException("invalid texture/buffer name '$name'")
            if (!names.add(name) || ShaderStages.isHookable(name) ||
                name == UserShaderParser.HOOKED || name == ShaderStages.NATIVE_CROPPED_REF
            ) {
                throw UserShaderException("duplicate or reserved texture/buffer name '$name'")
            }
        }
        document.textures.forEach { declare(it.name) }
        document.buffers.forEach { declare(it.name) }
        for (pass in document.passes) {
            if (pass.save in names) throw UserShaderException("//!SAVE '${pass.save}' conflicts with a resource")
        }
    }

    private data class Firing(val pass: UserShaderPass, val hook: String)

    /**
     * One firing per hookable `//!HOOK` of every pass (mpv runs a pass at each
     * of its hook points that occurs), sorted by pipeline firing order; document
     * order is kept within a hook point. Passes with no hookable hooks are skipped.
     */
    private fun expandFirings(
        passes: List<UserShaderPass>,
        skipped: MutableList<String>,
        caps: RuntimeCapabilities,
    ): List<Firing> {
        val firings = mutableListOf<Firing>()
        for (pass in passes) {
            requireSupported(pass, caps)
            val hooks = pass.hooks.distinct().filter { ShaderStages.isHookable(it) }
            if (hooks.isEmpty()) skipped += pass.desc.ifBlank { pass.hooks.joinToString() }
            val sized = pass.copy(
                compute = pass.compute?.let { WorkgroupSize.fit(pass.body, it, caps.workgroupThreads, caps.sharedMemoryLimit) },
            )
            hooks.forEach { firings += Firing(sized, it) }
        }
        return firings.sortedBy { ShaderStages.firingOrder(it.hook) } // stable sort
    }

    /** Rejects passes the executor cannot run on this device. */
    private fun requireSupported(pass: UserShaderPass, caps: RuntimeCapabilities) {
        if (pass.compute != null && !caps.compute) {
            throw UserShaderException("pass '${pass.desc}' is a //!COMPUTE shader — needs an ES 3.1 context")
        }
    }

    /** Checks firings one by one and resolves their sizes, with the frame that [stages] keeps. */
    private class PassPlanner(
        document: ShaderDocument,
        private val stages: FrameStages,
        private val caps: RuntimeCapabilities,
        private val paramValues: Map<String, Float>,
    ) {
        private val documentParams = document.params
        private val customTextures = document.textures.associateBy { it.name }
        private val buffersByName = document.buffers.associateBy { it.name }

        fun add(firing: Firing) {
            val slot = ShaderStages.slotOf(firing.hook)
            stages.prepare(slot)
            planPass(firing.pass, firing.hook, slot)?.let(stages::add)
        }

        /** Plans one firing; null — its `//!WHEN` is false. Registers the SAVE size. */
        private fun planPass(pass: UserShaderPass, hook: String, slot: String): PlannedPass? {
            val resolve = valueResolver(pass, slot)
            if (pass.condition?.isTruthy(resolve) == false) return null

            validateBinds(pass, slot)

            val hookSize = checkNotNull(stages.size(slot))
            fun dimension(expression: RpnExpression?, fallback: Int): Int {
                val value = expression?.eval(resolve) ?: return fallback
                if (value >= Int.MAX_VALUE.toFloat()) {
                    throw UserShaderException("dimension out of range for '${pass.desc}': $value")
                }
                return value.roundToInt()
            }
            val outW = dimension(pass.width, hookSize.first)
            val outH = dimension(pass.height, hookSize.second)
            if (outW <= 0 || outH <= 0) {
                throw UserShaderException("non-positive size ${outW}x$outH for '${pass.desc}'")
            }

            val saveName = canonicalStage(pass.save, slot)
            if (saveName == slot && (outW to outH) != hookSize && !ShaderStages.isResizable(slot)) {
                throw UserShaderException(
                    "pass '${pass.desc}' resizes the non-resizable stage '$slot' " +
                        "(spec: only RGB/LUMA/CHROMA/XYZ/NATIVE/MAIN)",
                )
            }

            stages.saved(saveName, outW, outH)
            return PlannedPass(pass, hook, slot, outW, outH)
        }

        /**
         * Each input must be either a stage or the result of an earlier SAVE —
         * otherwise the pass would read a non-existent texture in drawFrame.
         */
        private fun validateBinds(pass: UserShaderPass, slot: String) {
            pass.binds.forEach { bind ->
                val name = canonicalStage(bind, slot)
                val buffer = buffersByName[name]
                if (buffer != null) {
                    requireComputeResource(pass, "//!BUFFER '$name'")
                    BufferLayout.sizeOf(buffer) // validates the //!VAR types and data length
                    return@forEach
                }
                // A bound custom texture must be one the executor can create.
                customTextures[name]?.let { validateTextureBind(pass, name, it) }
                // Binding a plane (even from a non-plane pass) forces its extraction.
                if (name in PLANE_SLOTS) {
                    stages.seedPlanes(name)
                    stages.openPlanes(name)
                }
                if (stages.size(name) == null) {
                    throw UserShaderException("pass '${pass.desc}' binds an undefined texture '$name'")
                }
            }
        }

        /** A sampled LUT must be uploadable; a storage image must fit ES 3.1 rules. */
        private fun validateTextureBind(pass: UserShaderPass, name: String, texture: ShaderTexture) {
            ShaderTextureFormats.validate(texture)
            if (!texture.storage) return
            requireComputeResource(pass, "//!TEXTURE STORAGE '$name'")
            val readWrite =
                ShaderBindings.imageAccess(pass.body, name) == ShaderBindings.ImageAccess.READ_WRITE
            if (readWrite && !texture.format.equals("r32f", ignoreCase = true)) {
                throw UserShaderException(
                    "pass '${pass.desc}': ES 3.1 allows read-write images only for r32f, " +
                        "'$name' is '${texture.format}'",
                )
            }
        }

        /** SSBOs and storage images: ES 3.1 only, and only from compute passes. */
        private fun requireComputeResource(pass: UserShaderPass, what: String) {
            if (!caps.ssbo) {
                throw UserShaderException("pass '${pass.desc}' binds $what — needs an ES 3.1 context")
            }
            if (pass.compute == null) {
                throw UserShaderException(
                    "pass '${pass.desc}' binds $what from a fragment pass — " +
                        "ES 3.1 guarantees these units for compute only",
                )
            }
        }

        /** Resolves `MAIN.w`-style size references (raw name first) and bare `//!PARAM` names. */
        private fun valueResolver(pass: UserShaderPass, slot: String): (String) -> Float = { token ->
            val dot = token.indexOf('.')
            if (dot <= 0) {
                val params = pass.parameters ?: documentParams
                val param = params.firstOrNull { it.name == token }
                val option = params.firstNotNullOfOrNull { p -> p.optionNames.indexOf(token).takeIf { it >= 0 } }
                param?.effective(pass.parameterValues[token] ?: paramValues[token])
                    ?: option?.toFloat()
                    ?: throw UserShaderException("unknown variable '$token' for '${pass.desc}'")
            } else {
                val name = token.substring(0, dot)
                if (name in PLANE_SLOTS) stages.seedPlanes(name)
                // Raw first: `OUTPUT.w` is the target-size pseudo-texture, not the post slot.
                val size = stages.size(name) ?: stages.size(canonicalStage(name, slot))
                    ?: throw UserShaderException("unknown texture '$token' for '${pass.desc}'")
                when (token.substring(dot + 1)) {
                    "w", "width" -> size.first.toFloat()
                    "h", "height" -> size.second.toFloat()
                    else -> throw UserShaderException("unknown field '$token' for '${pass.desc}'")
                }
            }
        }

    }

    /**
     * `HOOKED` → the actually fired hook; hook-point names collapse to their
     * frame slot (`PREKERNEL`→`MAIN`, `SCALED`→`POSTKERNEL`); other names are kept as-is.
     */
    internal fun canonicalStage(name: String, hook: String): String {
        val resolved = if (name == UserShaderParser.HOOKED) hook else name
        return ShaderStages.canonicalOrSelf(resolved)
    }

    private val PLANE_SLOTS = setOf(ShaderStages.LUMA, ShaderStages.CHROMA)
}
