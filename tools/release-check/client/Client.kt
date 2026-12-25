@file:Suppress("DEPRECATION")

package com.rinwave.releasecheck.client

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import com.rinwave.media3.usershader.DynamicShaderParameters
import com.rinwave.media3.usershader.GpuCapabilities
import com.rinwave.media3.usershader.MpvUserShaderParser
import com.rinwave.media3.usershader.RuntimeShaderPass
import com.rinwave.media3.usershader.ShaderCheck
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderGraphRuntimeStats
import com.rinwave.media3.usershader.ShaderMemoryEstimate
import com.rinwave.media3.usershader.ShaderParam
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.UserShaderGlEffect
import com.rinwave.media3.usershader.UserShaderImageProcessor
import com.rinwave.media3.usershader.UserShaderImageResult
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.UserShaderValidator

/**
 * An app written for 0.2.0 that touches its whole public API, with named arguments, defaults and
 * exhaustive `when`. Do not edit it for a new release: a change needed here breaks real apps too.
 */
@UnstableApi
object Client {
    private const val INVERT = """
//!PARAM strength
//!TYPE DYNAMIC float
//!MINIMUM 0
//!MAXIMUM 1
1.0

//!HOOK MAIN
//!BIND HOOKED
//!DESC invert
vec4 hook() {
    vec4 color = HOOKED_tex(HOOKED_pos);
    return vec4(mix(color.rgb, 1.0 - color.rgb, strength), color.a);
}
"""

    fun run(context: Context) {
        val document = documents()
        checks(document)
        values()
        image(document)
        effect(context, document)
    }

    private fun documents(): ShaderDocument {
        val document: ShaderDocument = UserShaderParser.parse(INVERT)
        check(MpvUserShaderParser.parse(INVERT) == document)
        check(!document.isEmpty && document.passCount == 1)
        check(ShaderDocument.EMPTY.isEmpty)
        check(ShaderDocument.merge(listOf(document, document)).passCount == 2)
        val param: ShaderParam = document.params.single()
        check(param.name == "strength" && param.dynamic && !param.constant && !param.define && !param.enum)
        check(param.minimum == 0f && param.maximum == 1f && param.defaultValue == 1f && param.type == "float")
        check(param.effective(5f) == 1f && param.default.isNotEmpty() && param.desc.isEmpty())
        try {
            UserShaderParser.parse("//!HOOK MAIN\n//!OFFSET what\nvec4 hook() { return vec4(0.0); }")
            error("a broken shader was accepted")
        } catch (e: UserShaderException) {
            check(!e.message.isNullOrEmpty())
        }
        return document
    }

    private fun checks(document: ShaderDocument) {
        val gpu: GpuCapabilities = checkNotNull(GpuCapabilities.probe())
        check(gpu.summary().contains(gpu.renderer) && gpu.vendor.isNotEmpty() && gpu.glVersion.isNotEmpty())
        check(gpu.fp16Renderable && gpu.glesMajor >= 3 && gpu.glesMinor >= 0)
        for (result in listOf(UserShaderValidator.check(INVERT), UserShaderValidator.check(document, gpu))) {
            when (result) {
                ShaderCheck.Ok -> Unit
                is ShaderCheck.Invalid -> error(result.reason)
                is ShaderCheck.Unsupported -> error(result.reason)
            }
        }
        check(UserShaderValidator.validate(INVERT) == null)
        check(!GpuCapabilities(3, 0, "renderer", "vendor", "version", fp16Renderable = true).es31)
    }

    private fun values() {
        val pass = RuntimeShaderPass(description = "pass", outputWidth = 2, outputHeight = 1)
        val (description, width, height) = pass.copy(outputHeight = 3)
        check(description == "pass" && width == 2 && height == 3)
        val stats = ShaderGraphRuntimeStats(outputWidth = 2, outputHeight = 1, passes = listOf(pass), degradedReason = null)
        check(stats == stats.copy() && stats.passes.single().outputWidth == 2 && stats.outputHeight == 1)
        check(ShaderMemoryEstimate(targetBytes = 1, textureBytes = 2, bufferBytes = 3).totalBytes == 6L)
    }

    private fun image(document: ShaderDocument) {
        val input = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        UserShaderImageProcessor(document, paramValues = emptyMap(), targetSize = Size(16, 8)).use { processor ->
            val diagnostics: ShaderDiagnostics = processor.diagnostics
            diagnostics.profilingEnabled = true
            diagnostics.maxGraphBytes = 64L shl 20
            val result: UserShaderImageResult = processor.process(input)
            check(result.stats.degradedReason == null) { result.stats.degradedReason.orEmpty() }
            check(result.bitmap.getPixel(4, 4) == Color.CYAN)
            check(checkNotNull(diagnostics.plannedMemory).targetBytes > 0)
            check((diagnostics.gpuTimeNs ?: 1L) > 0)
            val parameters: DynamicShaderParameters = processor.parameters
            check(parameters.names == setOf("strength"))
            parameters.set("strength", 0f)
            check(processor.process(input).bitmap.getPixel(4, 4) == Color.RED)
            parameters.update(mapOf("strength" to 1f))
            parameters.reset()
            check(processor.process(input).bitmap.getPixel(4, 4) == Color.CYAN)
        }
    }

    private fun effect(context: Context, document: ShaderDocument) {
        val effect = UserShaderGlEffect(document, onConfigured = { stats -> check(stats.passes.isNotEmpty()) })
        effect.parameters.set("strength", 0.5f)
        effect.diagnostics.profilingEnabled = false
        val compared: GlEffect = effect.withComparison { 0.5f }
        check(!effect.isNoOp(16, 8) && !compared.isNoOp(16, 8))
        check(UserShaderGlEffect(ShaderDocument.EMPTY).isNoOp(16, 8))
        check(context.packageName.isNotEmpty())
    }
}
