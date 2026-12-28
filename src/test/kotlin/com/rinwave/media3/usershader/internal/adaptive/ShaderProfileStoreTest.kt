package com.rinwave.media3.usershader.internal.adaptive

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class ShaderProfileStoreTest {
    private val folder = Files.createTempDirectory("profiles").toFile()
    private val file = File(folder, "sub/times")
    /** A new instance, as after a restart. */
    private val store get() = ShaderProfileStore(file)
    private val result = Measurement.Timed(5, 6)

    @AfterTest fun cleanUp() { folder.deleteRecursively() }

    @Test fun keepsTimesAcrossRestarts() {
        assertNull(store.find("a"))
        store.begin("a")
        store.finish("a", result)
        assertEquals(result, store.find("a"))
        store.clear()
        assertNull(store.find("a"))
    }

    @Test fun givesUpAfterTwoUnfinishedMeasurements() {
        store.begin("a")
        assertNull(store.find("a"))
        store.begin("a")
        assertIs<Measurement.Unsupported>(store.find("a"))
    }

    @Test fun oneFailureMayBeAccidentalButALostContextIsNot() {
        store.begin("a")
        store.finish("a", Measurement.Unsupported("driver"))
        assertNull(store.find("a"))
        store.begin("b")
        store.finish("b", Measurement.Unsupported("lost", final = true))
        assertIs<Measurement.Unsupported>(store.find("b"))
    }

    @Test fun whatDependsOnTheLimitIsNotKept() {
        for (other in listOf(Measurement.OverMemory(9), Measurement.Inactive)) repeat(3) {
            store.begin("a")
            store.finish("a", other)
            assertNull(store.find("a"))
        }
    }

    @Test fun survivesDamageAndStaysSmall() {
        file.parentFile!!.mkdirs()
        file.writeText("garbage\na x 1\nb 5 6\nc 5")
        assertEquals(result, store.find("b"))
        assertNull(store.find("a"))
        repeat(ShaderProfileStore.MAX_ENTRIES + 5) { store.finish("k$it", result) }
        assertNull(store.find("b"))
        assertEquals(ShaderProfileStore.MAX_ENTRIES, file.readLines().size)
        assertEquals(listOf("times"), file.parentFile!!.list()!!.toList())
    }
}
