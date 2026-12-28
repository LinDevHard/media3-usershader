package com.rinwave.media3.usershader.internal.gl

import com.rinwave.media3.usershader.ShaderTranslator
import java.util.ServiceLoader

/** The translator on the class path, or null. Looked up only after a driver has rejected a shader. */
internal val installedTranslator: ShaderTranslator? by lazy {
    ServiceLoader.load(ShaderTranslator::class.java, ShaderTranslator::class.java.classLoader).firstOrNull()
}
