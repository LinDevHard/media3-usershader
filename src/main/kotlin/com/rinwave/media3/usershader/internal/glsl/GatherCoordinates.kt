package com.rinwave.media3.usershader.internal.glsl

/**
 * Moves the position of every `textureGather*` by 1/64 texel.
 *
 * RAVU and NNEDI3 gather at texel centres, which lie exactly between two possible 2x2 groups.
 * Mali and desktop GPUs take the group that starts at the texel. Adreno 730 takes the other one for
 * some pixels. Gather does not interpolate, so the small step changes nothing else.
 */
internal object GatherCoordinates {
    private val call = Regex("""(?<!\w)textureGather(?:Offsets?)?\s*\(\s*(\w+)\s*,\s*""")

    fun nudge(source: String): String {
        if ("textureGather" !in source) return source
        return buildString(source.length + 256) {
            var offset = 0
            for (match in call.findAll(source)) {
                val start = match.range.last + 1
                val end = argumentEnd(source, start)
                // Nested calls inside a position do not occur in practice; leave them alone.
                if (end == null || start < offset) continue
                append(source, offset, start)
                append('(').append(source, start, end).append(")$STEP / vec2(textureSize(${match.groupValues[1]}, 0))")
                offset = end
            }
            append(source, offset, source.length)
        }
    }

    /** Index of the `,` or `)` that ends the argument at [start], or null when the text ends first. */
    private fun argumentEnd(source: String, start: Int): Int? {
        var depth = 0
        for (i in start until source.length) {
            when (source[i]) {
                '(', '[' -> depth++
                ',' -> if (depth == 0) return i
                ')', ']' -> if (depth-- == 0) return i
            }
        }
        return null
    }

    private const val STEP = " + 0.015625"
}
