package com.rinwave.media3.usershader

import android.content.Context
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/**
 * A single [GlEffect] for Media3 that hides a whole multi-pass mpv user-shader
 * render graph behind one effect.
 *
 * [document] — the already-parsed chain (possibly several `.glsl` files merged
 * in order, e.g. Clamp→Denoise→Restore→Upscale for Anime4K). An empty document
 * makes the effect a no-op.
 *
 * [paramValues] — `//!PARAM` initial overrides by name. Use [parameters] for live updates.
 *
 * [targetSize] — the size the video is finally shown at (mpv's target/display
 * rect). It is the `OUTPUT` pseudo-texture for `//!WHEN`/`//!WIDTH` expressions
 * and the `target_size` uniform, so upscalers gated on "output larger than
 * the source" skip themselves when the screen is not bigger. Null means
 * unknown: `OUTPUT` is then assumed 4× the input, which keeps every upscale
 * gate open. It is fixed for the effect's lifetime. The frame itself gets this
 * size only with a [scaler].
 *
 * [onConfigured] runs on the Media3 GL thread each time the graph is (re)built.
 */
@UnstableApi
public class UserShaderGlEffect(
    private val document: ShaderDocument,
    private val paramValues: Map<String, Float> = emptyMap(),
    private val targetSize: Size? = null,
    private val onConfigured: (ShaderGraphRuntimeStats) -> Unit = {},
) : GlEffect {

    /** Shared by all programs and comparison views created from this effect. */
    public val parameters: DynamicShaderParameters = DynamicShaderParameters(document)

    /** Media3 output textures per GL program. Set before preparation. Each adds 8 bytes per output pixel. */
    @Volatile public var outputBufferCount: Int = 1
        set(value) {
            require(value in 1..3) { "outputBufferCount must be 1, 2 or 3" }
            field = value
        }

    /** Defaults to processing all frames. Configure before preparing playback. */
    @Volatile public var framePacing: FramePacing = FramePacing.Original

    /** Precision of the convolutions in compute passes. Set before preparation. Validate each shader on the device. */
    @Volatile public var computePrecision: ComputePrecision = ComputePrecision.HIGH

    /** Stores compiled programs for the next start. Set before preparation. */
    @Volatile public var programCache: ShaderProgramCache? = null

    /**
     * Resizes the frame to the target size between the `PREKERNEL` and `POSTKERNEL` hooks. The output then has
     * exactly the target size, so pass the size of the video on the screen, not of the whole screen.
     * Null, the default, leaves the size to the shaders. Needs a target size. Set before preparation.
     */
    @Volatile public var scaler: ShaderScaler? = null
        set(value) {
            require(value == null || targetSize != null) { "a scaler needs a targetSize" }
            field = value
        }

    public val diagnostics: ShaderDiagnostics = ShaderDiagnostics()

    init {
        require(targetSize == null || (targetSize.width > 0 && targetSize.height > 0)) {
            "targetSize must be positive, was $targetSize"
        }
    }

    public override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        UserShaderProgram(
            document, targetSize = targetSize, paramValues = paramValues, parameters = parameters,
            diagnostics = diagnostics, allowDirect = !useHdr, outputBufferCount = outputBufferCount,
            pacing = framePacing, precision = computePrecision, programCache = { programCache }, scaler = { scaler },
            onConfigured = onConfigured,
        )

    /**
     * Shows the original on the left and the processed frame on the right.
     * [position] runs on the GL thread once per rendered frame. Return a thread-safe
     * fraction (0 = all processed, 1 = all original). Changing it does not rebuild
     * the graph. Both sides share the planned output dimensions.
     */
    public fun withComparison(position: () -> Float): GlEffect = object : GlEffect {
        override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
            UserShaderProgram(document, targetSize, paramValues, position, parameters, diagnostics, outputBufferCount = outputBufferCount,
            pacing = framePacing, precision = computePrecision, programCache = { programCache }, scaler = { scaler }, onConfigured = onConfigured)

        override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
            this@UserShaderGlEffect.isNoOp(inputWidth, inputHeight)
    }

    public override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        document.isEmpty && (scaler == null || targetSize == Size(inputWidth, inputHeight))
}
