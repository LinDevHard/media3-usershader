package com.rinwave.media3.usershader.translator

import com.rinwave.media3.usershader.ShaderTranslator
import com.rinwave.media3.usershader.UserShaderException

/**
 * Translates desktop GLSL to GLSL ES through SPIR-V, with glslang and SPIRV-Cross.
 *
 * The runtime finds this class itself. Apps only add the dependency.
 */
public class GlslTranslator : ShaderTranslator {
    override fun translate(source: String, compute: Boolean): String {
        val desktop = DesktopGlsl.from(source)
        return try {
            NativeTranslator.translate(desktop.text.encodeToByteArray(), compute, desktop.esVersion).decodeToString()
        } catch (e: IllegalArgumentException) {
            throw UserShaderException(e.message.orEmpty().trim(), e)
        } catch (e: LinkageError) {
            throw UserShaderException("the translator's native library is missing for this device", e)
        }
    }
}

/** Loaded on the first translation, so a missing library fails that one call and nothing else. */
private object NativeTranslator {
    init {
        System.loadLibrary("usershader_translator")
    }

    /** glslang keeps process-wide state, hence one at a time. */
    @Synchronized external fun translate(source: ByteArray, compute: Boolean, esVersion: Int): ByteArray
}
