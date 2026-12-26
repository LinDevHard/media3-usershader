package com.rinwave.usershader.demo

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderParser

/** A shader file that the user picked. Parsing it runs nothing on the GPU. */
internal class LocalShader(val name: String, val bytes: Int, val document: ShaderDocument) {
    companion object {
        private const val MAX_BYTES = 16 * 1024 * 1024

        /** Call off the main thread. Throws when the file cannot be read or is not an mpv shader. */
        fun read(resolver: ContentResolver, uri: Uri): LocalShader {
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "shader"
            val data = checkNotNull(resolver.openInputStream(uri)) { "The file cannot be opened" }.use { input ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(chunk)
                    if (count < 0) break
                    buffer.write(chunk, 0, count)
                    check(buffer.size() <= MAX_BYTES) { "The file is larger than 16 MiB" }
                }
                buffer.toByteArray()
            }
            val document = UserShaderParser.parse(data.decodeToString())
            check(!document.isEmpty) { "The file has no mpv shader passes" }
            return LocalShader(name, data.size, document)
        }
    }
}
