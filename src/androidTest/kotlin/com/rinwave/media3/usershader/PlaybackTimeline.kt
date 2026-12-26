package com.rinwave.media3.usershader

import android.content.Context
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/** Test-only event capture. Dump after measurement to avoid per-frame log I/O. */
@UnstableApi
internal class PlaybackTimeline {
    private val start = System.nanoTime()
    private val events = ArrayList<String>()

    @Synchronized fun mark(stage: String, pts: Long, fbo: Int = -1) {
        if (events.size < 12000) events.add("$stage,$pts,${(System.nanoTime() - start) / 1000},$fbo")
    }

    @Synchronized fun snapshot(): List<String> = events.toList()

    fun observe(effect: GlEffect): GlEffect = object : GlEffect {
        override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
            val program = effect.toGlShaderProgram(context, useHdr)
            return object : GlShaderProgram by program {
                override fun queueInputFrame(provider: GlObjectsProvider, input: GlTextureInfo, pts: Long) {
                    mark("in", pts)
                    program.queueInputFrame(provider, input, pts)
                }

                override fun setOutputListener(listener: GlShaderProgram.OutputListener) {
                    program.setOutputListener(object : GlShaderProgram.OutputListener by listener {
                        override fun onOutputFrameAvailable(output: GlTextureInfo, pts: Long) {
                            mark("out", pts, output.fboId)
                            listener.onOutputFrameAvailable(output, pts)
                        }
                    })
                }

                override fun releaseOutputFrame(output: GlTextureInfo) {
                    mark("return", -1, output.fboId)
                    program.releaseOutputFrame(output)
                }

                override fun flush() {
                    mark("flush", -1)
                    program.flush()
                }
            }
        }
    }
}
