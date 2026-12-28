package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderMemoryEstimate
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.gl.ShaderTextureFormats
import com.rinwave.media3.usershader.internal.parser.BufferVar
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import com.rinwave.media3.usershader.internal.parser.ShaderBuffer
import com.rinwave.media3.usershader.internal.parser.ShaderTexture
import com.rinwave.media3.usershader.internal.parser.UserShaderPass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class TargetAllocationTest {
    private val copy = UserShaderParser.parse(
        "//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }",
    ).passes.single()

    private fun step(
        save: String = "HOOKED",
        binds: List<String> = listOf("HOOKED"),
        stage: String = "MAIN",
        width: Int = 64,
        pass: UserShaderPass = copy,
    ) = PlannedPass(pass.copy(save = save, binds = binds), stage, stage, width, 32)

    private fun plan(vararg steps: PlannedPass) = GraphPlan(steps.toList(), 64, 32, emptyList())

    @Test
    fun linearChainPingPongsEvenWhenMainIsOverwritten() {
        val slots = plan(step(), step(), step(), step(), step()).targetSlots()
        assertContentEquals(intArrayOf(0, 1, 0, 1, 0), slots)
    }

    @Test
    fun namedInputLivesThroughItsLastReader() {
        val slots = plan(step("branch"), step(), step(), step(binds = listOf("branch", "MAIN"))).targetSlots()
        assertEquals(3, slots.toSet().size)
        assertNotEquals(slots[0], slots[2])
        assertNotEquals(slots[0], slots[3])
        assertNotEquals(slots[2], slots[3])
    }

    @Test
    fun presentationKeepsThePostScaleAliasAlive() {
        val chain = plan(step(), step("tmp", stage = ShaderStages.POST), step("tmp2", stage = ShaderStages.POST))
        val slots = chain.copy(presentSlot = ShaderStages.POST).targetSlots()
        assertNotEquals(slots[0], slots[1])
        assertNotEquals(slots[0], slots[2])
    }

    @Test
    fun dimensionsAndPartialWritesRequireSeparateTargets() {
        val slots = plan(
            step(), step(), step(width = 128), step(pass = copy.copy(body = "discard;")),
            step(pass = copy.copy(compute = ComputeLayout(8, 8, 8, 8))), step(), step(),
        ).targetSlots()
        assertEquals(5, slots.toSet().size)
        for (i in 2..4) assertEquals(1, slots.count { it == slots[i] })
    }

    @Test
    fun computePassThatWritesEveryPixelSharesTargets() {
        val compute = copy.copy(
            body = "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID), vec4(1.0)); }",
            compute = ComputeLayout(8, 8, 8, 8),
        )
        val slots = plan(step(pass = compute), step(pass = compute), step(), step(pass = compute)).targetSlots()
        assertContentEquals(intArrayOf(0, 1, 0, 1), slots)
    }

    @Test
    fun validatesIntermediateAndStorageSizesBeforeAllocation() {
        val texture = ShaderTexture("image", 64, 129, null, "rgba16f", false, "CLAMP", true, null)
        plan(step(width = 128)).checkTextureSizes(128, emptyList())
        assertFailsWith<UserShaderException> { plan(step(width = 129)).checkTextureSizes(128, emptyList()) }
        assertFailsWith<UserShaderException> { plan(step()).checkTextureSizes(128, listOf(texture)) }
        assertFailsWith<UserShaderException> {
            ShaderTextureFormats.validate(texture.copy(width = 65536, height = 65536, storage = false, data = byteArrayOf()))
        }
    }

    @Test fun volumesUseTheirOwnSizeLimit() {
        val volume = ShaderTexture("cube", 64, 64, 65, "rgba8", true, "CLAMP", false, null)
        plan(step()).checkTextureSizes(128, listOf(volume), volumeLimit = 65)
        assertFailsWith<UserShaderException> { plan(step()).checkTextureSizes(128, listOf(volume), volumeLimit = 64) }
    }

    @Test fun budgetCountsUniqueTargetsAndBoundStorage() {
        val graph = plan(step(), step(), step())
        val texture = ShaderTexture("lut", 2, 1, null, "rgba16f", false, "CLAMP", false, ByteArray(32))
        val buffer = ShaderBuffer("data", listOf(BufferVar("vec4", "color")), false)
        val doc = ShaderDocument.EMPTY.copy(textures = listOf(texture), buffers = listOf(buffer))
        val targets = 2L * 64 * 32 * 8
        assertEquals(targets, graph.estimateMemory(graph.targetSlots(), doc, emptySet()).totalBytes)
        val memory = graph.estimateMemory(graph.targetSlots(), doc, setOf("lut", "data"))
        assertEquals(ShaderMemoryEstimate(targets, 16, 16), memory)
        val diagnostics = ShaderDiagnostics()
        diagnostics.maxGraphBytes = memory.totalBytes
        diagnostics.checkBudget(memory)
        diagnostics.maxGraphBytes--
        assertFailsWith<UserShaderException> { diagnostics.checkBudget(memory) }
        assertFailsWith<IllegalArgumentException> { diagnostics.maxGraphBytes = -1 }
    }
}
