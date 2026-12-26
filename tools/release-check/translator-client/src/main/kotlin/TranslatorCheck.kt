package com.rinwave.releasecheck.translator

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.rinwave.media3.usershader.UserShaderValidator

/** Compiles a desktop GLSL shader inside the minified app itself, so no test library changes what R8 keeps. */
class TranslatorCheck : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val shader = """
            //!HOOK MAIN
            //!BIND HOOKED
            vec4 hook() { float halves[2] = { 1, 1 }; return HOOKED_tex(HOOKED_pos) * (halves[0] + halves[1]) / 2; }
        """.trimIndent()
        val result = Bundle()
        result.putString("translator", UserShaderValidator.checkOnDevice(shader).toString())
        finish(Activity.RESULT_OK, result)
    }
}
