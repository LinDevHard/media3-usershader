package com.rinwave.media3.usershader

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class PresentedFramesTest {
    /** The list starts with the refresh period. Unused entries are 0, frames on their way Long.MAX_VALUE. */
    private fun list(vararg shown: Long) =
        "16666664\n0\t0\t0\n" + shown.joinToString("") { "${it - 5}\t$it\t${it - 2}\n" } + "900\t${Long.MAX_VALUE}\t${Long.MAX_VALUE}\n\n"

    @Test fun countsEveryFrameOnce() {
        val frames = PresentedFrames()
        assertFalse(frames.add("16666664\n0\t0\t0\n"))
        assertTrue(frames.add(list(100, 140, 180)))
        assertTrue(frames.add(list(140, 180, 260)))
        assertEquals(4, frames.count)
        assertEquals(listOf(40L, 40L, 80L), frames.intervals(0))
        assertEquals(listOf(80L), frames.intervals(3))
        assertTrue(frames.complete)
        frames.newLayer()
        frames.add(list(400))
        assertTrue(frames.complete)
        frames.add(list(900, 940))
        assertFalse(frames.complete, "the frames between 400 and 900 are unknown")
        frames.restart(1000)
        frames.add(list(940, 980, 1020))
        assertEquals(1, frames.count)
        assertTrue(frames.complete)
    }

    @Test fun findsTheLayerWithTheVideo() {
        val old = """
            Background for SurfaceView[app/app.Player]#9
            SurfaceView[app/app.Player]#7
            SurfaceView[app/app.Player](BLAST)#8
        """.trimIndent()
        assertEquals("SurfaceView[app/app.Player](BLAST)#8", PresentedFrames.findLayer(old, "Player"))
        val new = """
            RequestedLayerState{ddc6 SurfaceView[app/app.Player](BLAST)#7987 parentId=7986}
            RequestedLayerState{ddc7 SurfaceView[app/app.Player](BLAST)#7999 parentId=7998 z=-2}
            RequestedLayerState{ddc8 SurfaceView[app/app.Other](BLAST)#8001}
        """.trimIndent()
        assertEquals("ddc7 SurfaceView[app/app.Player](BLAST)#7999", PresentedFrames.findLayer(new, "Player"))
        assertEquals("ddc8 SurfaceView[app/app.Other](BLAST)#8001", PresentedFrames.findLayer(new, "Other"))
        assertNull(PresentedFrames.findLayer(new, "Missing"))
    }
}
