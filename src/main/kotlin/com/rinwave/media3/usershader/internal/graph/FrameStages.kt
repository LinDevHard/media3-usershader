package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.ShaderScaler
import com.rinwave.media3.usershader.internal.parser.ShaderTexture

/**
 * The frame between the passes: the size of every texture, and which representation of the frame is
 * current. Inserts the passes that extract and merge planes, change the colour state and scale.
 */
internal class FrameStages(
    textures: List<ShaderTexture>,
    inputWidth: Int,
    inputHeight: Int,
    outputWidth: Int,
    outputHeight: Int,
    private val gather: Boolean,
    private val scaler: ShaderScaler?,
) {
    private val sizes = hashMapOf(
        ShaderStages.MAIN to (inputWidth to inputHeight),
        ShaderStages.OUTPUT_REF to (outputWidth to outputHeight),
        ShaderStages.NATIVE_CROPPED_REF to (inputWidth to inputHeight),
    )

    init {
        // Custom textures are sized statically; validation happens at bind time.
        textures.forEach { texture ->
            sizes.putIfAbsent(texture.name, texture.width to (texture.height ?: 1))
        }
    }

    private val planned = mutableListOf<PlannedPass>()
    private var linearOpen = false
    private var sigmoidOpen = false
    private var planesOpen = false
    private var planesDirty = false
    private var chromaScaledOpen = false
    private var postStarted = false
    private var offsetX = 0f
    private var offsetY = 0f

    /** The MAIN size at plane-seed time — the size the extraction passes render at. */
    private var planeSeed: Pair<Int, Int>? = null

    /** The size of a texture, or null while nothing has that name. */
    fun size(name: String): Pair<Int, Int>? = sizes[name]

    fun saved(name: String, width: Int, height: Int) {
        sizes[name] = width to height
    }

    /** Adds a pass of a shader after the ones that its slot needs. [prepare] comes first. */
    fun add(step: PlannedPass) {
        val slot = step.stage
        openPlanes(slot)
        openColorStates(slot)
        if (slot == ShaderStages.POST) postStarted = true
        // A plane is dirty once a hooked pass writes a plane in place — only
        // then does the frame need a merge (mpv re-merges planes anyway; we
        // skip the chroma round-trip when nothing touched the planes).
        if (ShaderStages.isPlane(slot) &&
            ShaderStages.isPlane(ShaderGraphPlanner.canonicalStage(step.pass.save, slot))
        ) {
            planesDirty = true
        }
        planned += step
        accumulateOffset(step)
    }

    fun finish(skipped: List<String>): GraphPlan {
        closePlanes()
        closeColorStates()
        scale()
        val presentSlot = if (postStarted) ShaderStages.POST else ShaderStages.MAIN
        val (outW, outH) = sizes.getValue(presentSlot)
        return GraphPlan(planned, outW, outH, skipped, presentSlot, offsetX, offsetY)
    }

    /** Seeds slot sizes and folds finished pipeline phases before a firing plans. */
    fun prepare(slot: String) {
        when {
            ShaderStages.isPlane(slot) -> seedPlanes(slot)
            slot == ShaderStages.LINEAR -> {
                closePlanes()
                sizes[ShaderStages.LINEAR] = sizes.getValue(ShaderStages.MAIN)
            }
            slot == ShaderStages.SIGMOID -> {
                closePlanes()
                sizes[ShaderStages.LINEAR] = sizes.getValue(ShaderStages.MAIN)
                sizes[ShaderStages.SIGMOID] = sizes.getValue(ShaderStages.MAIN)
            }
            slot == ShaderStages.POST -> {
                closePlanes()
                closeColorStates()
                scale()
                sizes.getOrPut(ShaderStages.POST) { sizes.getValue(ShaderStages.MAIN) }
            }
            else -> {
                closePlanes()
                closeColorStates()
            }
        }
    }

    /** Resizes the finished pre-scale frame to the output size and opens the post slot with it. */
    private fun scale() {
        if (scaler == null || ShaderStages.POST in sizes) return
        val from = sizes.getValue(ShaderStages.MAIN)
        val to = sizes.getValue(ShaderStages.OUTPUT_REF)
        // Without a resize the present pass undoes the offset.
        if (from == to) return
        for (step in ScalerPasses.plan(scaler, from, to, offsetX to offsetY, gather)) {
            val planned = SyntheticPasses.pass(step.desc, listOf(step.bind), step.save, step.width to step.height, step.body)
            // Parameters of the shaders could clash with names in the scaler.
            this.planned += planned.copy(pass = planned.pass.copy(parameters = emptyList()))
        }
        sizes[ShaderStages.POST] = to
        postStarted = true
        offsetX = 0f
        offsetY = 0f
    }

    /** Registers the virtual plane sizes: full-res LUMA, half-res CHROMA (4:2:0). */
    fun seedPlanes(slot: String) {
        val main = sizes.getValue(ShaderStages.MAIN)
        if (planeSeed == null) planeSeed = main
        sizes.getOrPut(ShaderStages.LUMA) { main }
        sizes.getOrPut(ShaderStages.CHROMA) { (main.first + 1) / 2 to (main.second + 1) / 2 }
        if (slot == ShaderStages.CHROMA_SCALED) {
            sizes.getOrPut(ShaderStages.CHROMA_SCALED) { sizes.getValue(ShaderStages.LUMA) }
        }
    }

    /** Inserts the plane-extraction passes before the first pass that hooks a plane. */
    fun openPlanes(slot: String) {
        if (!ShaderStages.isPlane(slot)) return
        if (!planesOpen) {
            val (w, h) = checkNotNull(planeSeed)
            planned += SyntheticPasses.pass(
                "<extract-luma>", listOf(ShaderStages.MAIN), ShaderStages.LUMA,
                w to h, SyntheticPasses.EXTRACT_LUMA_BODY,
            )
            planned += SyntheticPasses.pass(
                "<extract-chroma>", listOf(ShaderStages.MAIN), ShaderStages.CHROMA,
                (w + 1) / 2 to (h + 1) / 2, SyntheticPasses.EXTRACT_CHROMA_BODY,
            )
            planesOpen = true
        }
        if (slot == ShaderStages.CHROMA_SCALED && !chromaScaledOpen) {
            val (w, h) = sizes.getValue(ShaderStages.CHROMA_SCALED)
            planned += SyntheticPasses.pass(
                "<scale-chroma>", listOf(ShaderStages.CHROMA), ShaderStages.CHROMA_SCALED,
                w to h, SyntheticPasses.SCALE_CHROMA_BODY,
            )
            chromaScaledOpen = true
        }
    }

    /** Merges the (possibly resized) planes back into MAIN at the final LUMA size. */
    private fun closePlanes() {
        if (!planesDirty) return
        val chroma = if (chromaScaledOpen) ShaderStages.CHROMA_SCALED else ShaderStages.CHROMA
        val (w, h) = sizes.getValue(ShaderStages.LUMA)
        planned += SyntheticPasses.pass(
            "<merge-planes>", listOf(ShaderStages.LUMA, chroma), ShaderStages.MAIN,
            w to h, SyntheticPasses.mergeBody(chroma),
        )
        sizes[ShaderStages.MAIN] = w to h
        planesDirty = false
    }

    /** Inserts linearize/sigmoidize before the first pass that needs the state. */
    private fun openColorStates(slot: String) {
        if ((slot == ShaderStages.LINEAR || slot == ShaderStages.SIGMOID) && !linearOpen) {
            val (w, h) = sizes.getValue(ShaderStages.MAIN)
            planned += SyntheticPasses.pass(
                "<linearize>", listOf(ShaderStages.MAIN), ShaderStages.LINEAR,
                w to h, SyntheticPasses.LINEARIZE_BODY,
            )
            linearOpen = true
        }
        if (slot == ShaderStages.SIGMOID && !sigmoidOpen) {
            val (w, h) = sizes.getValue(ShaderStages.LINEAR)
            planned += SyntheticPasses.pass(
                "<sigmoidize>", listOf(ShaderStages.LINEAR), ShaderStages.SIGMOID,
                w to h, SyntheticPasses.SIGMOIDIZE_BODY,
            )
            sigmoidOpen = true
        }
    }

    /** Converts the frame back to electrical space before MAIN/POST firings and present. */
    private fun closeColorStates() {
        if (sigmoidOpen) {
            val (w, h) = sizes.getValue(ShaderStages.SIGMOID)
            planned += SyntheticPasses.pass(
                "<desigmoidize>", listOf(ShaderStages.SIGMOID), ShaderStages.LINEAR,
                w to h, SyntheticPasses.DESIGMOIDIZE_BODY,
            )
            sigmoidOpen = false
        }
        if (linearOpen) {
            val (w, h) = sizes.getValue(ShaderStages.LINEAR)
            planned += SyntheticPasses.pass(
                "<delinearize>", listOf(ShaderStages.LINEAR), ShaderStages.MAIN,
                w to h, SyntheticPasses.DELINEARIZE_BODY,
            )
            linearOpen = false
        }
    }

    /** `//!OFFSET` of in-place frame writes accumulates; `ALIGN` resets it. */
    private fun accumulateOffset(planned: PlannedPass) {
        val offset = planned.pass.offset ?: return
        val savesFrame = ShaderGraphPlanner.canonicalStage(planned.pass.save, planned.stage) == planned.stage
        if (!savesFrame) return
        if (offset.align) {
            offsetX = 0f
            offsetY = 0f
        } else {
            offsetX += offset.x
            offsetY += offset.y
        }
    }
}
