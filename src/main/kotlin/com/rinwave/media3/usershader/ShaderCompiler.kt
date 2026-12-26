package com.rinwave.media3.usershader

import android.opengl.GLES20
import android.opengl.GLES31

/** Driver boundary for compilation; ownership and failure cleanup stay in [compileShaderProgram]. */
internal interface ShaderCompilerApi {
    fun createProgram(): Int
    fun createShader(type: Int): Int
    fun compileShader(shader: Int, source: String)
    fun attachShader(program: Int, shader: Int)
    fun linkProgram(program: Int)
    fun deleteShader(shader: Int)
    fun deleteProgram(program: Int)
}

/** The GLSL stages of one planned pass. Playback and the import check both compile exactly these. */
internal fun PlannedPass.stages(
    document: ShaderDocument,
    caps: RuntimeCapabilities,
    paramValues: Map<String, Float>,
    isFinal: Boolean = false,
    mixedPrecision: Boolean = false,
): List<Pair<Int, String>> = if (pass.compute != null) {
    listOf(GLES31.GL_COMPUTE_SHADER to ShaderPreamble.computeShader(pass, hook, document, paramValues, caps.sharedMemoryLimit, mixedPrecision))
} else {
    listOf(
        GLES20.GL_VERTEX_SHADER to ShaderPreamble.vertexShader(caps),
        GLES20.GL_FRAGMENT_SHADER to ShaderPreamble.fragmentShader(pass, hook, document, caps, isFinal = isFinal, paramValues = paramValues, second = second),
    )
}

/** Returns a linked program owned by the caller; every failed construction cleans itself up. */
internal fun compileShaderProgram(
    stages: List<Pair<Int, String>>,
    driver: ShaderCompilerApi = GlesShaderCompiler,
    translator: () -> ShaderTranslator? = { installedTranslator },
): Int {
    val program = driver.createProgram()
    var linked = false
    try {
        stages.forEach { (type, source) ->
            val shader = driver.createShader(type)
            try {
                driver.compileOrTranslate(shader, type, source, translator)
                driver.attachShader(program, shader)
            } finally {
                driver.deleteShader(shader)
            }
        }
        driver.linkProgram(program)
        linked = true
        return program
    } finally {
        if (!linked) driver.deleteProgram(program)
    }
}

/** Compiles [source] as it is. Only when the driver rejects it, tries again with its translation. */
private fun ShaderCompilerApi.compileOrTranslate(
    shader: Int,
    type: Int,
    source: String,
    translator: () -> ShaderTranslator?,
) {
    try {
        compileShader(shader, source)
    } catch (rejected: UserShaderException) {
        // The vertex shader is ours. Another version of the text cannot help it.
        if (type == GLES20.GL_VERTEX_SHADER) throw rejected
        val available = translator() ?: throw rejected
        try {
            compileShader(shader, available.translate(source, compute = type == GLES31.GL_COMPUTE_SHADER))
        } catch (failure: UserShaderException) {
            throw UserShaderException("${rejected.message} | after translation: ${failure.message}", failure)
        }
    }
}

private object GlesShaderCompiler : ShaderCompilerApi {
    override fun createProgram(): Int = GLES20.glCreateProgram().also {
        if (it == 0) throw UserShaderException("could not allocate GL program")
    }

    override fun createShader(type: Int): Int = GLES20.glCreateShader(type).also {
        if (it == 0) throw UserShaderException("could not allocate GL shader")
    }

    override fun compileShader(shader: Int, source: String) {
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) throw UserShaderException("shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
    }

    override fun attachShader(program: Int, shader: Int) = GLES20.glAttachShader(program, shader)

    override fun linkProgram(program: Int) {
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) throw UserShaderException("program link failed: ${GLES20.glGetProgramInfoLog(program)}")
    }

    override fun deleteShader(shader: Int) = GLES20.glDeleteShader(shader)
    override fun deleteProgram(program: Int) = GLES20.glDeleteProgram(program)
}
