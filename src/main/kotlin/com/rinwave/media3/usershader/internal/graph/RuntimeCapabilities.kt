package com.rinwave.media3.usershader.internal.graph

import android.opengl.GLES30
import com.rinwave.media3.usershader.GpuCapabilities
import com.rinwave.media3.usershader.internal.optimization.PassMerging
import com.rinwave.media3.usershader.internal.optimization.SharedMemory
import com.rinwave.media3.usershader.internal.optimization.WorkgroupSize
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram

/**
 * What the current GL context can execute beyond the ES 3.0 baseline.
 * Probed once per [UserShaderProgram] configuration on the GL thread; the
 * planner rejects passes that need missing capabilities so the chain degrades
 * to passthrough instead of failing to compile.
 */
internal data class RuntimeCapabilities(
    /** `textureGather` and the `NAME_gather` symbols (ES 3.1). */
    val gather: Boolean,
    /** `//!COMPUTE` passes via compute shaders and image load/store (ES 3.1). */
    val compute: Boolean,
    /**
     * `//!BUFFER` blocks and `//!TEXTURE … STORAGE` images (ES 3.1). Only
     * guaranteed for the compute stage — ES 3.1 allows zero fragment-stage
     * SSBO/image units, so the planner restricts them to compute passes.
     */
    val ssbo: Boolean,
    /** Bytes of `shared` memory per workgroup that always work on this GPU, see [SharedMemory]. */
    val sharedMemoryLimit: Int = Int.MAX_VALUE,
    /** Invocations per workgroup above which heavy passes get slow on this GPU, see [WorkgroupSize]. */
    val workgroupThreads: Int = Int.MAX_VALUE,
    /** Texture reads up to which merging fragment passes pays off on this GPU, see [com.rinwave.media3.usershader.internal.optimization.merged]. */
    val mergedReads: Int = PassMerging.READS,
    /** `R16F` and `RG16F` framebuffers work, also next to an `RGBA16F` one. */
    val narrowTargets: Boolean = true,
) {
    companion object {
        /** ES 3.0: fragment-only, no gather. */
        val BASELINE = RuntimeCapabilities(gather = false, compute = false, ssbo = false)

        /** Everything the runtime currently knows how to use. */
        val ES31 = RuntimeCapabilities(gather = true, compute = true, ssbo = true)

        /** Reads the context version; call on the GL thread. */
        fun probe(): RuntimeCapabilities {
            val major = IntArray(1)
            val minor = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0)
            GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
            val es31 = major[0] > 3 || (major[0] == 3 && minor[0] >= 1)
            val renderer = GLES30.glGetString(GLES30.GL_RENDERER).orEmpty()
            return RuntimeCapabilities(
                gather = es31,
                compute = es31,
                ssbo = es31,
                sharedMemoryLimit = SharedMemory.reliableBytes(renderer),
                workgroupThreads = WorkgroupSize.fastThreads(renderer),
                mergedReads = PassMerging.fastReads(renderer),
                narrowTargets = GpuCapabilities.canRender(GLES30.GL_R16F, GLES30.GL_RGBA16F) &&
                    GpuCapabilities.canRender(GLES30.GL_RGBA16F, GLES30.GL_RG16F) &&
                    GpuCapabilities.canRender(GLES30.GL_R16F) && GpuCapabilities.canRender(GLES30.GL_RG16F),
            )
        }
    }
}
