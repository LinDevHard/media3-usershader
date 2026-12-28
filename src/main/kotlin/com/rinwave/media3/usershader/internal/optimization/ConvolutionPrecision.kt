package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.internal.glsl.GlslTokens
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.Macro
import com.rinwave.media3.usershader.internal.glsl.GlslTokens.edited

/** [source] with the [precision] that it got. [refusal] tells why that is less than requested. */
internal class LoweredSource(val source: String, val precision: ComputePrecision, val refusal: String?)

/** [LoweredSource] of a pass in the running graph, without the text. */
internal class LoweredPass(val description: String, val precision: ComputePrecision, val refusal: String?)

/**
 * Lowers the convolutions of a compute pass to `mediump`, one declaration at a time.
 *
 * A convolution is a variable that sums at least [MIN_TERMS] products of a constant kernel and a
 * variable, such as `sum += mat4(0.1, …) * feature;`. A colour matrix has fewer. GLSL ES gives
 * literals no precision of their own, so a kernel follows the feature that it is multiplied by.
 *
 * A variable keeps `highp` when its value can reach a coordinate, an index, a comparison or a
 * function not known to be harmless, when it leaves its function, or when it is computed from
 * positions, sizes or integers. Every condition on a float starts with a comparison or a call.
 * The default precision never changes, so whatever the scan does not recognize stays `highp`.
 * Local variables are lowered for the whole convolution or not at all.
 */
internal object ConvolutionPrecision {

    /** `mediump`, except where the driver has real 16-bit types: those accept no qualifier. */
    const val QUALIFIER = "us_mediump"
    private const val FLOAT16 = "GL_EXT_shader_explicit_arithmetic_types_float16"
    private const val DEFINITION =
        "\n#ifdef $FLOAT16\n#define $QUALIFIER\n#else\n#define $QUALIFIER mediump\n#endif"
    private const val DEFAULT_PRECISION = "precision highp float;"

    private const val MIN_TERMS = 4

    fun apply(source: String, precision: ComputePrecision): String = lower(source, precision).source

    fun lower(source: String, precision: ComputePrecision): LoweredSource {
        if (precision == ComputePrecision.HIGH) return LoweredSource(source, precision, null)
        val macros = mutableMapOf<String, MutableList<Macro>>()
        val tokens = GlslTokens.tokenize(source, macros)
        val lowering = lowering(GlslDependencies(tokens, macros), macros, precision)
        val edits = lowering.edits.toMutableMap()
        if (edits.values.any { it.second == "$QUALIFIER " }) {
            // The preamble puts this line after the extensions and before every declaration.
            edits[source.indexOf(DEFAULT_PRECISION) + DEFAULT_PRECISION.length] = 0 to DEFINITION
        }
        return LoweredSource(edited(source, edits), lowering.precision, lowering.refusal)
    }

    private class Lowering(val edits: Map<Int, Pair<Int, String>>, val precision: ComputePrecision, val refusal: String?)

    private fun lowering(source: GlslDependencies, macros: Map<String, List<Macro>>, precision: ComputePrecision): Lowering {
        val sums = mutableMapOf<String, Int>()
        val features = mutableSetOf<String>()
        for (assignment in source.assignments) {
            val multiplied = source.multiplicands(assignment.value).filter { it in source.floats }
            sums.merge(assignment.target, multiplied.size, Int::plus)
        }
        val accumulators = sums.filterValues { it >= MIN_TERMS }.keys
        for (assignment in source.assignments) {
            if (assignment.target in accumulators) features += source.multiplicands(assignment.value).filter { it in source.floats }
        }
        val shared = source.declarations.filter { it.shared }.flatMap { it.names }.toSet()
        for (assignment in source.assignments) {
            if (assignment.target in features) features += source.uses(assignment.value).direct.filter { it in shared && it in source.floats }
        }
        features -= accumulators

        val high = source.highOnly() + source.redeclared
        val lowerable = source.declarations.filter {
            it.lowerable && source.isFloat(it.type.text) && it.names.all { name -> name in features + accumulators && name !in high }
        }
        // A product in one precision and a sum in the other need a conversion for every term.
        // On Mali-G715 that made ArtCNN almost three times slower than `highp`.
        val kept = features + accumulators - lowerable.flatMap { it.names }.toSet()
        val whole = kept.isEmpty() && precision == ComputePrecision.MIXED
        val lowered = lowerable.filter { it.shared || whole }
        val reached = when {
            lowered.isEmpty() -> ComputePrecision.HIGH
            whole -> ComputePrecision.MIXED
            else -> ComputePrecision.MIXED_STORAGE
        }
        return Lowering(
            edits = lowered.associate { it.type.start to (0 to if (it.type.text in macros) "$QUALIFIER " else "mediump ") },
            precision = reached,
            refusal = when {
                reached == precision -> null
                accumulators.isEmpty() -> "it has no convolution"
                kept.isNotEmpty() -> "highp is needed for ${kept.sorted().joinToString()}"
                else -> "it keeps no feature maps in workgroup memory"
            },
        )
    }
}
