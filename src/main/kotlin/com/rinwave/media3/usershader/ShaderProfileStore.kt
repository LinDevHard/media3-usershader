package com.rinwave.media3.usershader

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Remembers measured shaders in one small text file. A line is `key time memory`, the latest use last.
 *
 * A measurement that begins leaves a mark, and only a result removes it. So a shader that makes
 * the driver kill the process, or that fails twice, is not tried again. The file is in the code
 * cache, which Android empties with every update of the app and thus of this library.
 */
internal class ShaderProfileStore(private val file: File) {
    fun find(key: String): Measurement? = synchronized(lock) {
        val entry = read()[key] ?: return null
        when {
            entry.timeNs > 0 -> Measurement.Timed(entry.timeNs, entry.bytes)
            entry.timeNs <= -ATTEMPTS -> Measurement.Unsupported("failed when it was measured earlier")
            else -> null
        }
    }

    fun begin(key: String) = change { entries ->
        val attempts = entries.remove(key)?.timeNs?.coerceIn(-ATTEMPTS, 0) ?: 0
        entries[key] = Entry(attempts - 1, 0)
    }

    fun finish(key: String, result: Measurement) = change { entries ->
        when (result) {
            is Measurement.Timed -> entries.replaceLast(key, Entry(result.gpuTimeNs, result.memoryBytes))
            is Measurement.Unsupported -> if (result.final) entries.replaceLast(key, Entry(-ATTEMPTS, 0))
            // Cheap to find out again, and the first depends on the limit.
            is Measurement.OverMemory, Measurement.Inactive -> entries.remove(key)
        }
    }

    fun clear() {
        synchronized(lock) { file.delete() }
    }

    private class Entry(val timeNs: Long, val bytes: Long)

    private fun LinkedHashMap<String, Entry>.replaceLast(key: String, entry: Entry) {
        remove(key)
        put(key, entry)
    }

    private fun read(): LinkedHashMap<String, Entry> {
        val entries = LinkedHashMap<String, Entry>()
        val lines = try {
            if (file.isFile) file.readLines() else emptyList()
        } catch (_: IOException) {
            emptyList()
        }
        for (line in lines) {
            val fields = line.split(' ')
            val time = fields.getOrNull(1)?.toLongOrNull() ?: continue
            val bytes = fields.getOrNull(2)?.toLongOrNull() ?: continue
            if (fields.size == 3) entries[fields[0]] = Entry(time, bytes)
        }
        return entries
    }

    /** Never throws: without the file the next start only measures again. */
    private fun change(edit: (LinkedHashMap<String, Entry>) -> Unit): Unit = synchronized(lock) {
        val entries = read()
        edit(entries)
        try {
            val folder = file.absoluteFile.parentFile ?: return
            if (!folder.isDirectory && !folder.mkdirs()) return
            val partial = File.createTempFile("new", null, folder)
            val lines = entries.entries.toList().takeLast(MAX_ENTRIES)
            val written = partial.runCatching {
                writeText(lines.joinToString("") { (key, entry) -> "$key ${entry.timeNs} ${entry.bytes}\n" })
            }
            if (written.isFailure || !partial.renameTo(file)) partial.delete()
        } catch (_: IOException) {
            // See above.
        }
    }

    internal companion object {
        const val MAX_ENTRIES = 256
        private const val ATTEMPTS = 2L

        /** For all instances, because they share the file. */
        private val lock = Any()

        fun key(parts: List<String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (part in parts) {
                val bytes = part.toByteArray()
                digest.update("${bytes.size}:".toByteArray())
                digest.update(bytes)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
