package com.rinwave.media3.usershader.internal.gl

import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderProgramCache
import com.rinwave.media3.usershader.ShaderTranslator
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.internal.adaptive.driverIdentity
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import com.rinwave.media3.usershader.internal.graph.PlannedPass
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.optimization.ConvolutionPrecision
import com.rinwave.media3.usershader.internal.optimization.LoweredSource
import com.rinwave.media3.usershader.internal.optimization.SharedMemory
import java.nio.ByteBuffer

/** Driver boundary for compilation; ownership and failure cleanup stay in [compileShaderProgram]. */
internal interface ShaderCompilerApi {
    fun createProgram(): Int
    fun createShader(type: Int): Int
    fun compileShader(shader: Int, source: String)
    fun attachShader(program: Int, shader: Int)
    fun linkProgram(program: Int)
    fun deleteShader(shader: Int)
    fun deleteProgram(program: Int)

    /** What compiled programs depend on besides their source, or null when this driver cannot store them. */
    val binaryIdentity: String? get() = null
    /** Call before linking a program whose [binary] will be read. */
    fun keepBinary(program: Int) = Unit
    fun binary(program: Int): ShaderProgramCache.Binary? = null
    /** False when the driver does not accept [binary]. */
    fun loadBinary(program: Int, binary: ShaderProgramCache.Binary): Boolean = false
}

/**
 * One GLSL stage. [text] is what the driver compiles. It is made from [raw] on demand, because a
 * cached program needs only the key: [raw], [options] and the driver decide the text completely.
 */
internal class StageSource(
    val type: Int,
    val raw: String,
    val options: String = "",
    /** The precision of a compute stage. Like [text] it is found on demand. */
    val lowered: Lazy<LoweredSource>? = null,
    adapt: (String) -> String = { it },
) {
    val text: String by lazy { adapt(raw) }
}

/** The GLSL stages of one planned pass. Playback and the import check both compile exactly these. */
internal fun PlannedPass.stages(
    document: ShaderDocument,
    caps: RuntimeCapabilities,
    paramValues: Map<String, Float>,
    isFinal: Boolean = false,
    precision: ComputePrecision = ComputePrecision.HIGH,
): List<StageSource> {
    val compute = pass.compute
    if (compute == null) {
        return listOf(
            StageSource(GLES20.GL_VERTEX_SHADER, ShaderPreamble.vertexShader(caps)),
            StageSource(
                GLES20.GL_FRAGMENT_SHADER,
                ShaderPreamble.fragmentSource(pass, hook, document, caps, isFinal, paramValues, second),
                adapt = ShaderPreamble::adapt,
            ),
        )
    }
    val source = ShaderPreamble.computeSource(pass, compute, hook, document, paramValues)
    val lowered = lazy { ConvolutionPrecision.lower(ShaderPreamble.adapt(source), precision) }
    return listOf(
        StageSource(GLES31.GL_COMPUTE_SHADER, source, "shared=${caps.sharedMemoryLimit} precision=$precision", lowered) {
            SharedMemory.fit(lowered.value.source, compute, caps.sharedMemoryLimit)
        },
    )
}

/** What a [ShaderProgramCache] had for one program. [refusal] is set when it could not do its work. */
internal enum class CacheLookup(val refusal: String? = null) {
    HIT,
    ABSENT,
    REJECTED("the driver rejected a stored program"),
    UNSUPPORTED("the driver cannot store programs"),
}

/** Takes the program of [stages] from [cache], or compiles and stores it. The caller owns the result. */
internal fun loadOrCompile(
    stages: List<StageSource>,
    cache: ShaderProgramCache?,
    driver: ShaderCompilerApi = GlesShaderCompiler,
    onLookup: (CacheLookup) -> Unit = {},
): Int {
    fun compile(keepBinary: Boolean) = compileShaderProgram(stages.map { it.type to it.text }, driver, keepBinary)
    if (cache == null) return compile(keepBinary = false)
    val identity = driver.binaryIdentity
    if (identity == null) {
        onLookup(CacheLookup.UNSUPPORTED)
        return compile(keepBinary = false)
    }
    val key = ShaderProgramCache.key(identity, stages)
    val stored = cache.load(key)
    if (stored != null) {
        val program = driver.createProgram()
        if (driver.loadBinary(program, stored)) return program.also { onLookup(CacheLookup.HIT) }
        driver.deleteProgram(program)
        cache.remove(key)
    }
    onLookup(if (stored == null) CacheLookup.ABSENT else CacheLookup.REJECTED)
    return compile(keepBinary = true).also { program -> driver.binary(program)?.let { cache.store(key, it) } }
}

/** Returns a linked program owned by the caller; every failed construction cleans itself up. */
internal fun compileShaderProgram(
    stages: List<Pair<Int, String>>,
    driver: ShaderCompilerApi = GlesShaderCompiler,
    keepBinary: Boolean = false,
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
        if (keepBinary) driver.keepBinary(program)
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

    override val binaryIdentity: String?
        get() {
            val formats = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_NUM_PROGRAM_BINARY_FORMATS, formats, 0)
            if (formats[0] == 0) return null
            return driverIdentity()
        }

    override fun keepBinary(program: Int) =
        GLES30.glProgramParameteri(program, GLES30.GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GLES30.GL_TRUE)

    override fun binary(program: Int): ShaderProgramCache.Binary? {
        val length = IntArray(1)
        GLES20.glGetProgramiv(program, GLES30.GL_PROGRAM_BINARY_LENGTH, length, 0)
        if (length[0] <= 0) return null
        val buffer = ByteBuffer.allocateDirect(length[0])
        val format = IntArray(1)
        val written = IntArray(1)
        GLES30.glGetProgramBinary(program, length[0], written, 0, format, 0, buffer)
        if (written[0] <= 0) {
            GLES20.glGetError()
            return null
        }
        return ShaderProgramCache.Binary(format[0], ByteArray(written[0]).also { buffer.get(it) })
    }

    override fun loadBinary(program: Int, binary: ShaderProgramCache.Binary): Boolean {
        val buffer = ByteBuffer.allocateDirect(binary.bytes.size)
        buffer.put(binary.bytes).position(0)
        GLES30.glProgramBinary(program, binary.format, buffer, binary.bytes.size)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        // An unknown format also raises an error, which must not surface in the next check.
        if (status[0] == 0) GLES20.glGetError()
        return status[0] != 0
    }
}
