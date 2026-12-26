package com.rinwave.media3.usershader

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * Keeps linked shader programs on disk, so that a graph which ran before starts without
 * preparing its GLSL and without the driver's compiler.
 *
 * Android has a shader cache of its own, but some drivers miss it after a restart of the
 * process, and it cannot save the preparation. The first start of a shader stays as slow as
 * without a cache, or slightly slower.
 *
 * A program depends on the driver, so an update of the system or of the driver starts from
 * scratch. Android empties the folder when the app is updated. A file that is damaged or that
 * the driver refuses is deleted, and the shader is compiled as usual.
 *
 * Set it as `programCache` of [UserShaderGlEffect] or [UserShaderImageProcessor]. One instance
 * can serve several of them, on any thread.
 */
public class ShaderProgramCache internal constructor(private val directory: File, private val maxBytes: Long) {

    /** Uses a folder in the app's [Context.getCodeCacheDir] and keeps the files there below [maxBytes] in total. */
    @JvmOverloads
    public constructor(context: Context, maxBytes: Long = DEFAULT_BYTES) :
        this(File(context.codeCacheDir, FOLDER), maxBytes)

    init {
        require(maxBytes > 0) { "maxBytes must be positive, was $maxBytes" }
    }

    /** Bytes on disk, or -1 before the first look. */
    private var size = -1L

    /** Deletes every stored program. Running graphs are not affected. */
    @Synchronized public fun clear() {
        directory.listFiles()?.forEach { it.delete() }
        size = 0
    }

    internal class Binary(val format: Int, val bytes: ByteArray)

    @Synchronized internal fun load(key: String): Binary? {
        val file = File(directory, key)
        if (!file.isFile) return null
        val binary = try {
            DataInputStream(file.inputStream().buffered()).use { read(it, file.length()) }
        } catch (_: IOException) {
            null
        }
        // The time of the last use decides what goes first.
        if (binary == null) remove(key) else file.setLastModified(System.currentTimeMillis())
        return binary
    }

    private fun read(input: DataInputStream, length: Long): Binary? {
        if (length < HEADER_BYTES || length > maxBytes || input.readInt() != MAGIC) return null
        val format = input.readInt()
        val checksum = input.readLong()
        val bytes = ByteArray((length - HEADER_BYTES).toInt()).also(input::readFully)
        return if (checksum(bytes) == checksum) Binary(format, bytes) else null
    }

    /** Never throws: a full disk only means that the next start compiles again. */
    @Synchronized internal fun store(key: String, binary: Binary) {
        val length = HEADER_BYTES + binary.bytes.size
        if (length > maxBytes) return
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return
            if (size < 0) size = files().sumOf { it.length() }
            val content = ByteArrayOutputStream(length)
            DataOutputStream(content).run {
                writeInt(MAGIC)
                writeInt(binary.format)
                writeLong(checksum(binary.bytes))
                write(binary.bytes)
            }
            // Another process may read the folder: a file appears there complete or not at all.
            val partial = File.createTempFile("new", null, directory)
            val file = File(directory, key)
            val replaced = file.length()
            if (partial.runCatching { writeBytes(content.toByteArray()) }.isFailure || !partial.renameTo(file)) {
                partial.delete()
                return
            }
            size += length - replaced
            if (size > maxBytes) trim(keep = file)
        } catch (_: IOException) {
            // See above.
        }
    }

    @Synchronized internal fun remove(key: String) {
        val file = File(directory, key)
        val length = file.length()
        if (file.delete() && size >= 0) size -= length
    }

    /** Leaves some room, so that the next programs do not trim again. */
    private fun trim(keep: File) {
        val files = files().filter { it != keep }.sortedBy { it.lastModified() }
        size = files.sumOf { it.length() } + keep.length()
        for (file in files) {
            if (size <= maxBytes - maxBytes / 4) return
            val length = file.length()
            if (file.delete()) size -= length
        }
    }

    private fun files(): List<File> = directory.listFiles()?.filter { it.isFile }.orEmpty()

    internal companion object {
        const val DEFAULT_BYTES: Long = 16L * 1024 * 1024
        private const val FOLDER = "usershader-programs"
        private const val MAGIC = 0x55535031 // "USP1"
        private const val HEADER_BYTES = 16

        private fun checksum(bytes: ByteArray) = CRC32().apply { update(bytes) }.value

        /** [driver] and everything that decides what the driver gets to compile. */
        fun key(driver: String, stages: List<StageSource>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (text in listOf(driver) + stages.flatMap { listOf(it.type.toString(), it.options, it.raw) }) {
                val bytes = text.toByteArray()
                digest.update("${bytes.size}:".toByteArray())
                digest.update(bytes)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
