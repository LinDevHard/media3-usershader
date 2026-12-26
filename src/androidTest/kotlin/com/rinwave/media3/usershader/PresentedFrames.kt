package com.rinwave.media3.usershader

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi

/**
 * Collects when SurfaceFlinger showed each frame of a layer, from `dumpsys SurfaceFlinger --latency`.
 * That list holds only the latest 64 or 128 frames, so it has to be read every second or so.
 *
 * `--timestats` looks simpler, but with ArtCNN on Adreno 730 it missed most frames that this list has,
 * and on a Pixel with many layers in its table it left out new ones.
 */
internal class PresentedFrames {
    private val times = sortedSetOf<Long>()
    private var latest = emptySet<Long>()
    private var startNs = 0L

    /** False when frames left the list between two reads, so that the count is too low. */
    var complete = true
        private set
    val count: Int get() = times.size

    /** False until the layer has shown a frame. */
    val known: Boolean get() = latest.isNotEmpty()

    /** Counts only frames shown after [startNs], also when the list tells about earlier ones later. */
    fun restart(startNs: Long) {
        this.startNs = startNs
        times.clear()
        complete = true
    }

    /** Each line has the desired, the actual and the ready time. Returns false when the layer has no frames. */
    fun add(latency: String): Boolean {
        val shown = latency.lineSequence().mapNotNull { line ->
            line.trim().split(Regex("\\s+")).takeIf { it.size == 3 }?.get(1)?.toLongOrNull()
        }.filter { it != 0L && it != Long.MAX_VALUE }.toSet()
        if (shown.isEmpty()) return false
        if (latest.isNotEmpty() && latest.none { it in shown }) complete = false
        latest = shown
        shown.filterTo(times) { it >= startNs }
        return true
    }

    /** The surface was replaced, so its list starts again. */
    fun newLayer() { latest = emptySet() }

    /** Nanoseconds between the frames from number [from] on. */
    fun intervals(from: Int): List<Long> = times.drop((from - 1).coerceAtLeast(0)).zipWithNext { a, b -> b - a }

    companion object {
        /** The newest layer with buffers of the [activity]'s SurfaceView in the output of `--list`. */
        fun findLayer(list: String, activity: String): String? = list.lineSequence()
            .filter { "SurfaceView[" in it && activity in it && "(BLAST)" in it && "Background" !in it }
            .map { it.removePrefix("RequestedLayerState{").substringBefore(" parentId=").removeSuffix("}") }
            .maxByOrNull { it.substringAfterLast('#').toIntOrNull() ?: 0 }
    }
}

/** Asks the system about the screen with the rights of `adb shell`, which an app does not have. */
@RequiresApi(31)
internal class DisplayProbe(instrumentation: Instrumentation, private val activity: String) {
    // Do not switch off the user's accessibility services for the length of the run.
    private val shell = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val frequency = listOf("/sys/class/misc/mali0/device/cur_freq", "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq")
        .firstOrNull { run("cat $it").trim().toLongOrNull() != null }
    private var layer: String? = null
    val presented = PresentedFrames()

    fun poll() {
        if (layer?.let { presented.add(latency(it)) } == true) return
        val found = PresentedFrames.findLayer(run("dumpsys SurfaceFlinger --list"), activity) ?: return
        if (found != layer) presented.newLayer()
        layer = found
        presented.add(latency(found))
    }

    /** Null where the shell may not read it, as on Adreno 730 with Android 15. */
    fun gpuMhz(): Int? {
        val value = frequency?.let { run("cat $it").trim().toLongOrNull() } ?: return null
        // Mali reports kHz, kgsl Hz.
        return (if (value > 10_000_000) value / 1_000_000 else value / 1000).toInt()
    }

    private fun latency(name: String) = run("dumpsys SurfaceFlinger --latency '$name'")

    /** Through `sh`, because layer names contain spaces. */
    private fun run(command: String): String {
        val (output, input) = shell.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write("$command 2>/dev/null\n".toByteArray()) }
        return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
    }
}
