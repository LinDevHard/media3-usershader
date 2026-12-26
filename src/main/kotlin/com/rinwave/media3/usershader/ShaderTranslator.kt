package com.rinwave.media3.usershader

import java.util.ServiceLoader

/**
 * Rewrites a pass that the GPU driver rejected, usually because it is written in desktop GLSL.
 *
 * The `media3-usershader-translator` artifact contains one. The library finds it with
 * [ServiceLoader], so adding the dependency is enough. Without it such a shader falls back to
 * passthrough, as before.
 */
public fun interface ShaderTranslator {
    /**
     * Returns GLSL ES equivalent to [source], with the same `#version`, uniform names and bindings.
     * [source] is the complete generated shader, [compute] tells its stage. Throws
     * [UserShaderException] when that is not possible. Called on GL threads, possibly several at once.
     */
    public fun translate(source: String, compute: Boolean): String
}

/** The translator on the class path, or null. Looked up only after a driver has rejected a shader. */
internal val installedTranslator: ShaderTranslator? by lazy {
    ServiceLoader.load(ShaderTranslator::class.java, ShaderTranslator::class.java.classLoader).firstOrNull()
}
