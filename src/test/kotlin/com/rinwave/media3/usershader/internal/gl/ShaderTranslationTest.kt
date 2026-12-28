package com.rinwave.media3.usershader.internal.gl

import android.opengl.GLES20
import android.opengl.GLES31
import com.rinwave.media3.usershader.ShaderTranslator
import com.rinwave.media3.usershader.UserShaderException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ShaderTranslationTest {
    private val fragment = listOf(GLES20.GL_VERTEX_SHADER to "vertex", GLES20.GL_FRAGMENT_SHADER to "desktop")

    @Test
    fun `a shader the driver accepts is not translated`() {
        val driver = Driver(rejected = emptySet())
        val translator = Translator()
        compileShaderProgram(fragment, driver) { translator }
        assertEquals(listOf("vertex", "desktop"), driver.compiled)
        assertEquals(emptyList(), translator.calls)
    }

    @Test
    fun `a rejected fragment or compute shader is compiled again after translation`() {
        for ((stages, compute) in listOf(fragment to false, listOf(GLES31.GL_COMPUTE_SHADER to "desktop") to true)) {
            val driver = Driver(rejected = setOf("desktop"))
            val translator = Translator()
            compileShaderProgram(stages, driver) { translator }
            assertEquals("translated desktop", driver.compiled.last())
            assertEquals(listOf("desktop" to compute), translator.calls)
        }
    }

    @Test
    fun `without a translator the driver's error stays`() {
        val error = assertFailsWith<UserShaderException> {
            compileShaderProgram(fragment, Driver(rejected = setOf("desktop"))) { null }
        }
        assertEquals("driver rejects desktop", error.message)
    }

    @Test
    fun `our own vertex shader is never translated`() {
        val translator = Translator()
        assertFailsWith<UserShaderException> {
            compileShaderProgram(fragment, Driver(rejected = setOf("vertex"))) { translator }
        }
        assertEquals(emptyList(), translator.calls)
    }

    @Test
    fun `a failed translation reports both errors`() {
        val error = assertFailsWith<UserShaderException> {
            compileShaderProgram(fragment, Driver(rejected = setOf("desktop"))) {
                ShaderTranslator { _, _ -> throw UserShaderException("no such function") }
            }
        }
        assertContains(error.message.orEmpty(), "driver rejects desktop")
        assertContains(error.message.orEmpty(), "no such function")
    }

    @Test
    fun `a translation the driver rejects reports both errors`() {
        val error = assertFailsWith<UserShaderException> {
            compileShaderProgram(fragment, Driver(rejected = setOf("desktop", "translated desktop"))) { Translator() }
        }
        assertContains(error.message.orEmpty(), "driver rejects desktop")
        assertContains(error.message.orEmpty(), "driver rejects translated desktop")
    }

    private class Translator : ShaderTranslator {
        val calls = mutableListOf<Pair<String, Boolean>>()
        override fun translate(source: String, compute: Boolean): String {
            calls += source to compute
            return "translated $source"
        }
    }

    private class Driver(val rejected: Set<String>) : ShaderCompilerApi {
        val compiled = mutableListOf<String>()
        override fun createProgram(): Int = 10
        override fun createShader(type: Int): Int = type
        override fun compileShader(shader: Int, source: String) {
            if (source in rejected) throw UserShaderException("driver rejects $source")
            compiled += source
        }
        override fun attachShader(program: Int, shader: Int) = Unit
        override fun linkProgram(program: Int) = Unit
        override fun deleteShader(shader: Int) = Unit
        override fun deleteProgram(program: Int) = Unit
    }
}
