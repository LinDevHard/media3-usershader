package com.rinwave.media3.usershader.internal.adaptive

import java.io.File
import java.io.IOException

/** What playback has shown about one shader so far. */
internal class PlaybackProfile(
    val times: TimeHistogram,
    val frames: Long,
    val sessions: Int,
    val thermalStatus: Int?,
    val lastMeasuredMs: Long,
)

/**
 * Adds up playback over sessions in one small text file, under the same keys as [ShaderProfileStore].
 * A line is `key frames sessions thermal time histogram`, the latest use last.
 */
internal class PlaybackProfileStore(private val file: File) {
    fun find(key: String): PlaybackProfile? = synchronized(lock) { read()[key] }

    /** Never throws: a lost update only makes the profile less exact. */
    fun add(deltas: Map<String, PlaybackDelta>, nowMs: Long): Unit = synchronized(lock) {
        val entries = read()
        for ((key, delta) in deltas) {
            val old = entries.remove(key)
            entries[key] = PlaybackProfile(
                times = (old?.times ?: TimeHistogram()) + delta.times,
                frames = (old?.frames ?: 0) + delta.times.total,
                sessions = (old?.sessions ?: 0) + if (delta.succeeded) 1 else 0,
                thermalStatus = delta.thermalStatus,
                lastMeasuredMs = nowMs,
            )
        }
        file.replaceText(
            entries.entries.toList().takeLast(ShaderProfileStore.MAX_ENTRIES).joinToString("") { (key, it) ->
                "$key ${it.frames} ${it.sessions} ${it.thermalStatus ?: "-"} ${it.lastMeasuredMs} ${it.times}\n"
            },
        )
    }

    fun clear() {
        synchronized(lock) { file.delete() }
    }

    private fun read(): LinkedHashMap<String, PlaybackProfile> {
        val entries = LinkedHashMap<String, PlaybackProfile>()
        val lines = try {
            if (file.isFile) file.readLines() else emptyList()
        } catch (_: IOException) {
            emptyList()
        }
        for (line in lines) {
            val fields = line.split(' ')
            if (fields.size != 6) continue
            entries[fields[0]] = PlaybackProfile(
                times = TimeHistogram.parse(fields[5]) ?: continue,
                frames = fields[1].toLongOrNull() ?: continue,
                sessions = fields[2].toIntOrNull() ?: continue,
                thermalStatus = fields[3].toIntOrNull(),
                lastMeasuredMs = fields[4].toLongOrNull() ?: continue,
            )
        }
        return entries
    }

    private companion object {
        /** For all instances, because they share the file. */
        val lock = Any()
    }
}

/** Replaces the file at once, so a reader never sees half of it. Does nothing when that fails. */
internal fun File.replaceText(text: String) {
    try {
        val folder = absoluteFile.parentFile ?: return
        if (!folder.isDirectory && !folder.mkdirs()) return
        val partial = File.createTempFile("new", null, folder)
        if (partial.runCatching { writeText(text) }.isFailure || !partial.renameTo(this)) partial.delete()
    } catch (_: IOException) {
        // See above.
    }
}
