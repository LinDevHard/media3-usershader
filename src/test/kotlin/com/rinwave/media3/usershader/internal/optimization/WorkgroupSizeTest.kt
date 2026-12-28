package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import kotlin.test.Test
import kotlin.test.assertEquals

/** Adreno is up to 5 times faster when a heavy pass has a smaller workgroup. */
class WorkgroupSizeTest {
    private val group = ComputeLayout(24, 32, 12, 16)
    private val smaller = ComputeLayout(24, 16, 12, 8)

    /** The structure of ArtCNN. */
    private fun network(
        globals: String = "",
        size: String = "ivec2(gl_WorkGroupSize)",
        base: String = "ivec2(gl_WorkGroupID) * wg_size",
        body: String = "",
        channels: Int = 4,
    ) = """
        const ivec2 ksize = ivec2(3, 3);
        const ivec2 wg_size = $size;
        const ivec2 isize = wg_size + ksize - 1;
        $globals
        shared vec4 inp[$channels][isize.y][isize.x];
        void hook() {
            const uvec2 local_xy = gl_LocalInvocationID.xy;
            ivec2 base = $base;
            for (uint y = local_xy.y; y < isize.y; y += wg_size.y)
                for (uint x = local_xy.x; x < isize.x; x += wg_size.x) inp[0][y][x] = texelFetch(A_raw, base + ivec2(x, y), 0);
            barrier();
            $body
            ivec2 o = ivec2(gl_GlobalInvocationID) * ivec2(2, 2);
            imageStore(out_image, o, vec4(0.5));
            imageStore(out_image, o + ivec2(1, 0), vec4(0.5));
            imageStore(out_image, o + ivec2(0, 1), vec4(0.5));
            imageStore(out_image, o + ivec2(1, 1), vec4(0.5));
        }
    """.trimIndent()

    private fun fit(source: String, layout: ComputeLayout = group, limit: Int = 128, memory: Int = 24_576) =
        WorkgroupSize.fit(source, layout, limit, memory)

    @Test fun `a large group is halved until it fits`() {
        assertEquals(smaller, fit(network()))
        assertEquals(ComputeLayout(12, 16, 6, 8), fit(network(), limit = 48))
    }

    @Test fun `a small group and other GPUs keep their size`() {
        assertEquals(group, fit(network(), limit = 192))
        assertEquals(group, fit(network(), limit = Int.MAX_VALUE))
    }

    @Test fun `an odd size is not halved`() {
        val odd = ComputeLayout(30, 30, 15, 15)
        assertEquals(odd, fit(network(), odd))
    }

    /** ArtCNN C4F32 needs its arrays packed and gets slower in smaller groups. */
    @Test fun `a group with too much memory keeps its size`() {
        assertEquals(group, fit(network(channels = 7), memory = 24_576))
    }

    @Test fun `sizes written as numbers keep the group`() {
        for (source in listOf(
            network(size = "ivec2(12, 16)"),
            network(size = "ivec2(3 * 4, 4 * 4)"),
            network(base = "ivec2(gl_WorkGroupID) * ivec2(12, 16)"),
            network(globals = "#define STEP 16"),
        )) assertEquals(group, fit(source))
    }

    @Test fun `other uses of the group keep its size`() {
        for (source in listOf(
            network(body = "int i = int(gl_LocalInvocationIndex);"),
            network(body = "uvec3 n = gl_NumWorkGroups;"),
            network(body = "bool odd = (gl_WorkGroupID.x & 1u) == 1u;"),
            network(base = "ivec2(gl_WorkGroupID) * ksize"),
            network(globals = "#define GROUP gl_WorkGroupID"),
            network(body = "return;"),
        )) assertEquals(group, fit(source))
    }

    @Test fun `passes without workgroup memory keep their size`() {
        val source = "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID), vec4(1.0)); }"
        val layout = ComputeLayout(12, 16, 12, 16)
        assertEquals(layout, fit(source, layout))
    }

    @Test fun `ArtCNN C4F16 gets smaller groups on Adreno only`() {
        val source = checkNotNull(javaClass.getResource("/usershader/ArtCNN_C4F16.glsl")).readText()
        fun groups(caps: RuntimeCapabilities) = ShaderGraphPlanner
            .plan(UserShaderParser.parse(source), 1280, 720, 2560, 1440, caps).passes
            .mapNotNull { it.pass.compute }.filter { it.blockWidth == 24 }.toSet()
        assertEquals(setOf(group), groups(RuntimeCapabilities.ES31))
        val adreno = RuntimeCapabilities.ES31.copy(
            sharedMemoryLimit = SharedMemory.reliableBytes("Adreno (TM) 730"),
            workgroupThreads = WorkgroupSize.fastThreads("Adreno (TM) 730"),
        )
        assertEquals(setOf(smaller), groups(adreno))
        assertEquals(Int.MAX_VALUE, WorkgroupSize.fastThreads("Mali-G715"))
    }
}
