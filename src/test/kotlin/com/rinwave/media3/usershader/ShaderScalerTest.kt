package com.rinwave.media3.usershader

import androidx.media3.common.util.Size
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.ShaderStages
import com.rinwave.media3.usershader.internal.graph.canRenderDirectly
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShaderScalerTest {
    private fun fixture(name: String) =
        UserShaderParser.parse(javaClass.getResourceAsStream("/usershader/$name")!!.bufferedReader().use { it.readText() })

    private fun plan(
        document: ShaderDocument, output: Pair<Int, Int>, scaler: ShaderScaler?, caps: RuntimeCapabilities = RuntimeCapabilities.ES31,
    ) = ShaderGraphPlanner.plan(document, 640, 360, output.first, output.second, caps, scaler = scaler)

    private val GraphPlan.names get() = passes.map { it.pass.desc }

    private val offsetPass = "//!HOOK MAIN\n//!BIND HOOKED\n//!OFFSET 0.5 -0.25\n//!DESC shift\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }\n"

    @Test fun `SSimDownscaler runs only with a scaler`() {
        val document = fixture("SSimDownscaler.glsl")
        assertTrue(plan(document, 320 to 180, null).passes.isEmpty())

        val plan = plan(document, 320 to 180, ShaderScaler.Bilinear)
        assertEquals(listOf("<scale-bilinear>") + document.passes.map { it.desc }, plan.names)
        assertEquals(320 to 180, plan.outputWidth to plan.outputHeight)
    }

    @Test fun `SSimSuperRes runs at the target size and compares with the source`() {
        val plan = plan(fixture("SSimSuperRes.glsl"), 1920 to 1080, ShaderScaler.Bicubic)
        assertEquals(listOf("<scale-bicubic-x>", "<scale-bicubic-y>"), plan.names.take(2))
        assertEquals(1920 to 360, plan.passes[0].outWidth to plan.passes[0].outHeight)
        assertEquals(1920 to 1080, plan.passes.last().run { outWidth to outHeight })
        assertEquals(640 to 360, plan.passes[3].outWidth to plan.passes[3].outHeight)
    }

    @Test fun `the frame gets the target size without any hook`() {
        val plan = plan(ShaderDocument.EMPTY, 1000 to 500, ShaderScaler.Lanczos)
        assertEquals(1000 to 500, plan.outputWidth to plan.outputHeight)
        assertEquals(ShaderStages.POST, plan.presentSlot)
        assertTrue(plan.canRenderDirectly())
    }

    @Test fun `the scaler takes what a shader left to do`() {
        val document = fixture("FSRCNNX_x2_8-0-4-1.glsl")
        val plan = plan(document, 1920 to 1080, ShaderScaler.Bilinear)
        assertEquals(listOf("<merge-planes>", "<scale-bilinear>"), plan.names.takeLast(2))
        assertEquals("<merge-planes>", plan(document, 1280 to 720, ShaderScaler.Bilinear).names.last())
    }

    @Test fun `a frame of the target size is not scaled`() {
        val plan = plan(ShaderDocument.EMPTY, 640 to 360, ShaderScaler.Lanczos)
        assertTrue(plan.passes.isEmpty())
        assertEquals(ShaderStages.MAIN, plan.presentSlot)
    }

    @Test fun `a direction that does not change has no pass`() {
        assertEquals(listOf("<scale-lanczos-x>"), plan(ShaderDocument.EMPTY, 800 to 360, ShaderScaler.Lanczos).names)
        assertEquals(listOf("<scale-lanczos-y>"), plan(ShaderDocument.EMPTY, 640 to 400, ShaderScaler.Lanczos).names)
    }

    @Test fun `scaling undoes the offset of the frame`() {
        val document = UserShaderParser.parse(offsetPass)
        for (scaler in listOf(ShaderScaler.Bilinear, ShaderScaler.Bicubic, ShaderScaler.Sgsr(), ShaderScaler.Custom("vec4 hook() { return MAIN_tex(MAIN_pos); }"))) {
            val scaled = plan(document, 1280 to 720, scaler)
            assertEquals(0f to 0f, scaled.offsetX to scaled.offsetY)
            val bodies = scaled.passes.drop(1).joinToString("") { it.pass.body }
            assertContains(bodies, "0.5")
            assertContains(bodies, "-0.25")
        }
        val same = plan(document, 640 to 360, ShaderScaler.Bilinear)
        assertEquals(0.5f to -0.25f, same.offsetX to same.offsetY)
    }

    @Test fun `a shrinking frame gets a wider kernel`() {
        assertContains(plan(ShaderDocument.EMPTY, 1280 to 720, ShaderScaler.Lanczos).passes[0].pass.body, "i = -2; i <= 3")
        assertContains(plan(ShaderDocument.EMPTY, 320 to 180, ShaderScaler.Lanczos).passes[0].pass.body, "i = -5; i <= 6")
    }

    @Test fun `SGSR enlarges and leaves the rest to bicubic`() {
        assertEquals(listOf("<scale-sgsr>"), plan(ShaderDocument.EMPTY, 1280 to 720, ShaderScaler.Sgsr()).names)
        assertEquals(listOf("<scale-bicubic-x>", "<scale-bicubic-y>"), plan(ShaderDocument.EMPTY, 1280 to 180, ShaderScaler.Sgsr()).names)
        val baseline = plan(ShaderDocument.EMPTY, 1280 to 720, ShaderScaler.Sgsr(), RuntimeCapabilities.BASELINE)
        assertFalse("MAIN_gather" in baseline.passes.single().pass.body)
    }

    @Test fun `parameters of the chain do not reach the scaler`() {
        val document = UserShaderParser.parse("//!PARAM scaler_kernel\n//!TYPE float\n1.0\n\n$offsetPass")
        val step = plan(document, 1280 to 720, ShaderScaler.Bicubic).passes.last()
        assertFalse("const float scaler_kernel" in ShaderPreamble.fragmentShader(step.pass, step.hook, document))
    }

    @Test fun `a scaler needs a target size`() {
        assertFailsWith<IllegalArgumentException> { UserShaderGlEffect(ShaderDocument.EMPTY).scaler = ShaderScaler.Bilinear }
        val effect = UserShaderGlEffect(ShaderDocument.EMPTY, targetSize = Size(1280, 720))
        assertTrue(effect.isNoOp(640, 360))
        effect.scaler = ShaderScaler.Bilinear
        assertFalse(effect.isNoOp(640, 360))
        assertTrue(effect.isNoOp(1280, 720))
        assertFailsWith<IllegalArgumentException> { ShaderScaler.Sgsr(0.5f) }
        assertFailsWith<IllegalArgumentException> { ShaderScaler.Custom(" ") }
    }
}
