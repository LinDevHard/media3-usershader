package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.opengl.GLES30
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.gl.proveContextAlive
import com.rinwave.media3.usershader.internal.runtime.ImageResources
import com.rinwave.media3.usershader.internal.runtime.PendingImage
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import com.rinwave.media3.usershader.internal.runtime.result
import java.io.Closeable

/** A processed image plus what the shader graph actually did to it. */
public data class UserShaderImageResult(
    public val bitmap: Bitmap,
    /** [ShaderGraphRuntimeStats.degradedReason] is set when the graph fell back to a plain copy. */
    public val stats: ShaderGraphRuntimeStats,
)

/**
 * Runs an mpv user-shader chain on still images — the same graph
 * [UserShaderGlEffect] runs on video frames, without a Media3 pipeline.
 *
 * Owns a private offscreen GL context. Calls are serialized; any thread may
 * call [process], but each call blocks while the GPU works, so keep it off the
 * main thread. [close] releases the GL resources; the processor cannot be used
 * afterwards.
 *
 * Images are treated as opaque sRGB: the output alpha is 1, so transparency
 * is lost (premultiplied edges darken). Input and output must fit the GPU's
 * maximum texture size.
 *
 * The input and output textures and the read-back buffer stay allocated for the
 * next image of the same size, until [close].
 */
@UnstableApi
public class UserShaderImageProcessor(
    document: ShaderDocument,
    config: ShaderConfig,
    paramValues: Map<String, Float> = emptyMap(),
) : Closeable {
    /** With the default [ShaderConfig], except for the target size. */
    public constructor(
        document: ShaderDocument,
        paramValues: Map<String, Float> = emptyMap(),
        targetSize: Size? = null,
    ) : this(document, shaderConfig { this.targetSize = targetSize }, paramValues)

    /** The `OUTPUT` size for `//!WHEN` gates; null keeps every upscale gate open (4× fallback). */
    private val targetSize: Size? = config.targetSize

    /** Live changes apply on the next call to [process]. */
    public val parameters: DynamicShaderParameters = DynamicShaderParameters(document)

    public val diagnostics: ShaderDiagnostics = shaderDiagnostics(config)

    /** Stores compiled programs for the next start. Set before the first image. */
    @Volatile public var programCache: ShaderProgramCache? = config.programCache

    /**
     * Resizes the image to the target size between the `PREKERNEL` and `POSTKERNEL` hooks. Null, the default,
     * leaves the size to the shaders. Needs a target size. Set before the first image.
     */
    @Volatile public var scaler: ShaderScaler? = config.scaler
        set(value) {
            require(value == null || targetSize != null) { "a scaler needs a targetSize" }
            field = value
        }

    private val egl: OffscreenEgl
    private var stats: ShaderGraphRuntimeStats? = null
    private val program: UserShaderProgram
    private var configuredSize: Size? = null
    private var outputSize = Size(0, 0)
    private val resources = ImageResources()
    private var closed = false
    /** Set once the GPU has reset. Using the dead context again can end the process. */
    private var lost: GpuContextLostException? = null

    init {
        egl = OffscreenEgl.create()
            ?: throw UserShaderException("no OpenGL ES 3 context is available on this device")
        program = UserShaderProgram(document, targetSize, paramValues.toMap(), parameters = parameters, diagnostics = diagnostics, precision = config.computePrecision, programCache = { programCache }, scaler = { scaler }) { stats = it }
    }

    /**
     * Runs the chain on [input] (any config; non-ARGB_8888 bitmaps are
     * converted first) and returns a new ARGB_8888 bitmap at the graph's output
     * size. Throws [UserShaderException] when the GL work fails.
     */
    @Synchronized
    public fun process(input: Bitmap): UserShaderImageResult = withContext {
        draw(input)
        val pixels = resources.readPixels()
        proveContextAlive()
        checkGlError()
        result(pixels, outputSize, checkNotNull(stats))
    }

    /**
     * Runs the chain on every image of [inputs] and gives the results to [onResult] in the same order.
     * Faster than calling [process] in a loop, because the next image is prepared while the GPU
     * works on the last one.
     *
     * Takes the next image only when it is needed, so [inputs] may decode lazily, and holds at most
     * two results. Both run on the calling thread; an input may be changed or recycled once the next
     * one is requested. The first failure ends the batch, and a result that was not delivered by then
     * is lost.
     */
    @Synchronized
    public fun processAll(inputs: Iterable<Bitmap>, onResult: (UserShaderImageResult) -> Unit) {
        val free = ArrayDeque<PendingImage>()
        var pending: PendingImage? = null
        try {
            for (input in inputs) {
                val previous = pending
                val (next, result) = withContext {
                    draw(input)
                    val image = free.removeFirstOrNull() ?: PendingImage()
                    image.start(outputSize, checkNotNull(stats))
                    checkGlError()
                    image to previous?.finish()
                }
                pending = next
                if (previous != null) free += previous
                result?.let(onResult)
            }
            pending?.let { last -> onResult(withContext { last.finish() }) }
        } finally {
            val images = free + listOfNotNull(pending)
            if (images.isNotEmpty() && !closed && lost == null && egl.makeCurrent()) {
                try {
                    images.forEach { it.release() }
                } finally {
                    egl.releaseCurrent()
                }
            }
        }
    }

    /** Runs [work] with the private context and turns GL failures into [UserShaderException]. */
    private fun <T> withContext(work: () -> T): T {
        check(!closed) { "processor is closed" }
        lost?.let { throw it }
        bindContext()
        try {
            return work()
        } catch (e: VideoFrameProcessingException) {
            (e.cause as? GpuContextLostException)?.let { lost = it; throw it }
            throw UserShaderException("shader graph failed: ${e.message}", e)
        } catch (e: GpuContextLostException) {
            lost = e
            throw e
        } catch (e: GlUtil.GlException) {
            throw UserShaderException("GL setup failed: ${e.message}", e)
        } finally {
            egl.releaseCurrent()
        }
    }

    /** Leaves the processed [input] in the bound framebuffer of [resources]. */
    private fun draw(input: Bitmap) {
        checkTextureSize(input.width, input.height)
        val converted = if (input.config == Bitmap.Config.ARGB_8888) null else {
            input.copy(Bitmap.Config.ARGB_8888, false) ?: throw UserShaderException("bitmap conversion failed")
        }
        try {
            val size = Size(input.width, input.height)
            if (configuredSize != size) {
                outputSize = program.configure(size.width, size.height)
                configuredSize = size
            }
            checkTextureSize(outputSize.width, outputSize.height)
            resources.upload(converted ?: input)
            resources.bindOutput(outputSize)
        } finally {
            converted?.recycle()
        }
        // The program presents into whatever framebuffer is bound — ours.
        program.drawFrame(resources.inputTexture, 0)
        resources.bindOutput(outputSize)
    }

    private fun bindContext() {
        if (!egl.makeCurrent()) throw UserShaderException("could not make the offscreen GL context current")
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            // Destroying the context frees what a lost one still holds.
            if (lost == null && egl.makeCurrent()) {
                program.release()
                resources.release()
            }
        } finally {
            egl.destroy()
        }
    }

    private fun checkGlError() {
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) throw UserShaderException("reading the result failed: GL error $error")
    }

    private fun checkTextureSize(width: Int, height: Int) {
        val max = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, max, 0)
        if (width > max[0] || height > max[0]) {
            throw UserShaderException("${width}x$height exceeds this GPU's texture limit of ${max[0]} px")
        }
    }

    internal companion object {
        /**
         * Gives the bound `GL_TEXTURE_2D` RGBA8 storage that `glReadPixels` can
         * read as `GL_RGBA`/`GL_UNSIGNED_BYTE`.
         *
         * Deliberately `glTexImage2D`, not `glTexStorage2D`: the emulator's
         * gfxstream guest encoder validates `glReadPixels` against a per-texture
         * `type` that only `glTexImage*` sets. A `glTexStorage2D` texture keeps
         * an uninitialized `type`, often a freed `GL_FLOAT` record's (a LUT's),
         * and the read fails with `GL_INVALID_OPERATION` (1282). This texture is
         * only a colour attachment, never an image-store target, so it does not
         * need immutable storage.
         */
        fun allocateReadbackStorage(width: Int, height: Int) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
            )
        }
    }
}
