package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.internal.glsl.GlslTokens
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Token
import com.rinwave.media3.usershader.internal.parser.ComputeLayout

/**
 * Gives a heavy pass a smaller workgroup where that is faster.
 *
 * On Adreno 730 a convolution of ArtCNN C4F16 takes 80 ms with 12x16 invocations per group and
 * 15 ms with 12x8. Mali-G715 is the other way round, 12 ms against 17 ms. ArtCNN C4F32, whose
 * arrays only fit when [SharedMemory] packs them, gets slower on Adreno too and stays as it is.
 *
 * The size changes only when the source shows that the picture does not depend on it: positions
 * come from `gl_WorkGroupSize`, and no number in the pass could be a size written by hand.
 */
internal object WorkgroupSize {
    private const val ADRENO_THREADS = 128
    /** Kernel sizes and offsets are below this, sizes of workgroups are not. */
    private const val SMALL_NUMBER = 8
    private val vectors = setOf("ivec2", "uvec2")
    private val unsupported = setOf("gl_LocalInvocationIndex", "gl_NumWorkGroups")

    fun fastThreads(renderer: String): Int = if ("Adreno" in renderer) ADRENO_THREADS else Int.MAX_VALUE

    /** [layout], or one with at most [threads] invocations that draws the same picture. */
    fun fit(body: String, layout: ComputeLayout, threads: Int, memoryLimit: Int): ComputeLayout {
        var smaller = layout
        while (smaller.threadsWidth.toLong() * smaller.threadsHeight > threads) smaller = halved(smaller) ?: return layout
        if (smaller == layout) return layout
        val memory = SharedMemory.bytes(body, layout) ?: return layout
        val safe = memory in 1..memoryLimit.toLong() && isIndependentOfSize(body) &&
            ComputeCoverage.isComplete(body, layout) && ComputeCoverage.isComplete(body, smaller)
        return if (safe) smaller else layout
    }

    private fun halved(layout: ComputeLayout): ComputeLayout? = when {
        layout.threadsHeight >= layout.threadsWidth ->
            if (layout.threadsHeight % 2 != 0 || layout.blockHeight % 2 != 0) null
            else layout.copy(blockHeight = layout.blockHeight / 2, threadsHeight = layout.threadsHeight / 2)
        layout.threadsWidth % 2 != 0 || layout.blockWidth % 2 != 0 -> null
        else -> layout.copy(blockWidth = layout.blockWidth / 2, threadsWidth = layout.threadsWidth / 2)
    }

    private fun isIndependentOfSize(body: String): Boolean {
        val macros = mutableMapOf<String, MutableList<GlslTokens.Macro>>()
        val tokens = GlslTokens.tokenize(body, macros)
        val hidden = macros.values.flatten().flatMap { it.body }
        if (hidden.any { it.startsWith("gl_") || isLarge(it) }) return false
        if (tokens.any { it.text in unsupported || isLarge(it.text) }) return false
        // 4 * 4 could be a size as well.
        if (tokens.windowed(3).any { (a, operator, b) -> a.isNumber && b.isNumber && operator.text in setOf("*", "<<") && !isFloat(a.text) && !isFloat(b.text) }) return false
        val sizes = sizeConstants(tokens)
        return tokens.indices.all { tokens[it].text != "gl_WorkGroupID" || isScaledBySize(tokens, it, sizes) }
    }

    private fun isFloat(number: String) = !number.startsWith("0x", ignoreCase = true) && number.any { it in ".eE" }

    private fun isLarge(text: String): Boolean {
        if (!text[0].isDigit() || isFloat(text)) return false
        return (text.trimEnd('u', 'U').toIntOrNull() ?: return true) >= SMALL_NUMBER
    }

    /** Names of `const ivec2 name = ivec2(gl_WorkGroupSize);`. */
    private fun sizeConstants(tokens: List<Token>): Set<String> {
        val text = tokens.map { it.text }
        return text.indices.filter { i ->
            text[i] == "const" && text.getOrNull(i + 1) in vectors && text.getOrNull(i + 3) == "=" &&
                conversionEnd(text, i + 4, "gl_WorkGroupSize")?.let { text.getOrNull(it) } == ";"
        }.map { text[it + 2] }.toSet()
    }

    /** The index after `ivec2(name)` or `ivec2(name.xy)` at [from], or null. */
    private fun conversionEnd(text: List<String>, from: Int, name: String): Int? {
        if (text.getOrNull(from) !in vectors || text.getOrNull(from + 1) != "(" || text.getOrNull(from + 2) != name) return null
        val swizzled = text.getOrNull(from + 3) == "." && text.getOrNull(from + 4) == "xy"
        val close = if (swizzled) from + 5 else from + 3
        return if (text.getOrNull(close) == ")") close + 1 else null
    }

    /** True for `ivec2(gl_WorkGroupID) * size`, the first pixel of the group. */
    private fun isScaledBySize(tokens: List<Token>, at: Int, sizes: Set<String>): Boolean {
        val text = tokens.subList(maxOf(at - 2, 0), minOf(at + 8, tokens.size)).map { it.text }
        val end = conversionEnd(text, 0, "gl_WorkGroupID") ?: return false
        return text.getOrNull(end) == "*" && text.getOrNull(end + 1) in sizes && text.getOrNull(end + 2) in setOf(";", "+", "-", ")")
    }
}
