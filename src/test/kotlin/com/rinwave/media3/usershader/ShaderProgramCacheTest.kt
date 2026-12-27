package com.rinwave.media3.usershader

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class ShaderProgramCacheTest {
    private val folder: File = Files.createTempDirectory("programs").toFile()
    private fun cache(maxBytes: Long = 1 shl 20) = ShaderProgramCache(folder, maxBytes)
    private fun files() = folder.listFiles()!!.toList()

    @AfterTest fun cleanUp() { folder.deleteRecursively() }

    private val lookups = mutableListOf<CacheLookup>()
    private fun lookUp(lookup: CacheLookup) { lookups += lookup }
    private var adapted = 0
    private fun stages(text: String = "main", options: String = "") =
        listOf(StageSource(1, "vertex"), StageSource(2, text, options) { adapted++; "adapted $it" })

    @Test fun theSecondStartNeitherAdaptsNorCompiles() {
        loadOrCompile(stages(), cache(), Driver())
        assertEquals(1, adapted)
        val restarted = Driver()
        loadOrCompile(stages(), cache(), restarted, ::lookUp)
        assertEquals(1, adapted)
        assertEquals(emptyList(), restarted.compiled)
        assertEquals(listOf(CacheLookup.HIT), lookups)
    }

    @Test fun withoutCacheOrBinariesItJustCompiles() {
        loadOrCompile(stages(), null, Driver(), ::lookUp)
        assertEquals(emptyList(), lookups)
        loadOrCompile(stages(), cache(), Driver(identity = null), ::lookUp)
        assertEquals(listOf(CacheLookup.UNSUPPORTED), lookups)
        assertEquals(emptyList(), files())
        assertEquals(2, adapted)
    }

    @Test fun anythingThatChangesTheProgramChangesTheKey() {
        fun key(driver: String = "a", stages: List<StageSource> = stages()) = ShaderProgramCache.key(driver, stages)
        val keys = listOf(
            key(), key("b"), key(stages = stages("other")), key(stages = stages(options = "mixed")),
            key(stages = stages().reversed()), key(stages = listOf(StageSource(1, "vertexma"), StageSource(2, "in"))),
        )
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(key(), key())
    }

    @Test fun damagedFilesAreReplaced() {
        for (damage in listOf<(ByteArray) -> ByteArray>(
            { it.copyOf(it.size - 1) }, { it.copyOf(5) }, { ByteArray(0) }, { it.also { b -> b[b.size - 1] = 99 } }, { it.also { b -> b[0] = 0 } },
        )) {
            loadOrCompile(stages(), cache(), Driver())
            files().single().run { writeBytes(damage(readBytes())) }
            val driver = Driver()
            loadOrCompile(stages(), cache(), driver)
            assertEquals(2, driver.compiled.size)
            assertEquals(emptyList(), Driver().also { loadOrCompile(stages(), cache(), it) }.compiled)
        }
    }

    @Test fun aRefusedProgramIsCompiledAgain() {
        loadOrCompile(stages(), cache(), Driver())
        val driver = Driver(accepts = false)
        val program = loadOrCompile(stages(), cache(), driver, ::lookUp)
        assertEquals(listOf(CacheLookup.REJECTED), lookups)
        assertEquals(2, driver.compiled.size)
        assertEquals(setOf(program), driver.live)
        assertEquals(1, files().size)
    }

    @Test fun diagnosticsCountLookupsAndNameEachProblemOnce() {
        val diagnostics = ShaderDiagnostics()
        for (lookup in listOf(CacheLookup.ABSENT, CacheLookup.HIT, CacheLookup.REJECTED, CacheLookup.REJECTED)) diagnostics.countProgram(lookup)
        assertEquals(1 to 3, diagnostics.programCacheHits to diagnostics.programCacheMisses)
        assertEquals(
            listOf(OptimizationRefusal(ShaderOptimization.PROGRAM_CACHE, null, "the driver rejected a stored program")),
            diagnostics.optimizationRefusals,
        )
        diagnostics.resetPlanning()
        assertEquals(0 to 0, diagnostics.programCacheHits to diagnostics.programCacheMisses)
        assertEquals(emptyList(), diagnostics.optimizationRefusals)
    }

    @Test fun oldestUseGoesFirst() {
        val cache = cache(maxBytes = 1000)
        fun binary() = ShaderProgramCache.Binary(1, ByteArray(284)) // 300 bytes on disk
        for (key in listOf("a", "b", "c")) cache.store(key, binary())
        for ((key, time) in listOf("a" to 1L, "b" to 2L, "c" to 3L)) File(folder, key).setLastModified(time * 1000)
        assertNotNull(cache.load("a"))
        cache.store("d", binary())
        assertEquals(setOf("a", "d"), files().map { it.name }.toSet())
        cache.store("huge", ShaderProgramCache.Binary(1, ByteArray(2000)))
        assertEquals(setOf("a", "d"), files().map { it.name }.toSet())
        cache.clear()
        assertEquals(emptyList(), files())
    }

    @Test fun aFolderThatCannotBeWrittenOnlyCostsTime() {
        val blocked = File(folder, "file").apply { writeText("") }
        val driver = Driver()
        loadOrCompile(stages(), ShaderProgramCache(File(blocked, "programs"), 1000), driver)
        assertEquals(2, driver.compiled.size)
    }

    private class Driver(val identity: String? = "driver", val accepts: Boolean = true) : ShaderCompilerApi {
        val compiled = mutableListOf<String>()
        val live = mutableSetOf<Int>()
        private var next = 1
        override fun createProgram() = next++.also { live += it }
        override fun createShader(type: Int) = type
        override fun compileShader(shader: Int, source: String) { compiled += source }
        override fun attachShader(program: Int, shader: Int) = Unit
        override fun linkProgram(program: Int) = Unit
        override fun deleteShader(shader: Int) = Unit
        override fun deleteProgram(program: Int) { live -= program }
        override val binaryIdentity get() = identity
        override fun binary(program: Int) = ShaderProgramCache.Binary(7, byteArrayOf(1, 2, 3))
        override fun loadBinary(program: Int, binary: ShaderProgramCache.Binary) =
            accepts && binary.format == 7 && binary.bytes.contentEquals(byteArrayOf(1, 2, 3))
    }
}
