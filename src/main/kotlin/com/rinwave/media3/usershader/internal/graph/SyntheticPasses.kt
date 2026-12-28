package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.internal.parser.UserShaderPass
import kotlin.math.exp

/** The passes that the planner inserts between those of the shaders: colour states and virtual planes. */
internal object SyntheticPasses {

    /** A generated pass from [binds] to [save]. */
    fun pass(
        desc: String,
        binds: List<String>,
        save: String,
        size: Pair<Int, Int>,
        body: String,
    ): PlannedPass {
        val (width, height) = size
        val pass = UserShaderPass(
            desc = desc,
            hooks = listOf(binds.first()),
            binds = binds,
            save = save,
            width = null,
            height = null,
            components = 4,
            condition = null,
            offset = null,
            compute = null,
            body = body,
        )
        return PlannedPass(pass, hook = binds.first(), stage = binds.first(), width, height)
    }

    // mpv sigmoid defaults (`sigmoid-center`, `sigmoid-slope`).
    private const val SIGMOID_CENTER = 0.75f
    private const val SIGMOID_SLOPE = 6.5f
    private val SIGMOID_OFFSET = 1f / (1f + exp(SIGMOID_SLOPE * SIGMOID_CENTER))
    private val SIGMOID_SCALE = 1f / (1f + exp(SIGMOID_SLOPE * (SIGMOID_CENTER - 1f))) - SIGMOID_OFFSET

    const val LINEARIZE_BODY =
        "vec4 hook() { return linearize(clamp(MAIN_tex(MAIN_pos), 0.0, 1.0)); }"

    const val DELINEARIZE_BODY =
        "vec4 hook() { return delinearize(clamp(LINEAR_tex(LINEAR_pos), 0.0, 1.0)); }"

    // mpv pass_sigmoidize: v = center - log(1/(x*scale + offset) - 1)/slope (x is linear).
    val SIGMOIDIZE_BODY = """
        vec4 hook() {
          vec4 c = clamp(LINEAR_tex(LINEAR_pos), 0.0, 1.0);
          c.rgb = vec3($SIGMOID_CENTER) -
              log(vec3(1.0) / (c.rgb * $SIGMOID_SCALE + $SIGMOID_OFFSET) - vec3(1.0)) / $SIGMOID_SLOPE;
          return c;
        }
    """.trimIndent()

    // mpv pass_unsigmoidize: x = (1/(1 + exp(slope*(center - v))) - offset)/scale.
    val DESIGMOIDIZE_BODY = """
        vec4 hook() {
          vec4 c = SIGMOID_tex(SIGMOID_pos);
          c.rgb = (vec3(1.0) / (vec3(1.0) + exp(vec3($SIGMOID_SLOPE) * (vec3($SIGMOID_CENTER) - c.rgb))) -
              $SIGMOID_OFFSET) / $SIGMOID_SCALE;
          return c;
        }
    """.trimIndent()

    // Virtual planes: BT.709 full-range Y'CbCr over the electrical RGB frame.
    // The decompose/merge pair is exactly inverse, so an identity plane chain
    // costs only the chroma subsampling round-trip.
    const val EXTRACT_LUMA_BODY =
        "vec4 hook() { return vec4(dot(MAIN_tex(MAIN_pos).rgb, vec3(0.2126, 0.7152, 0.0722)), 0.0, 0.0, 1.0); }"

    val EXTRACT_CHROMA_BODY = """
        vec4 hook() {
          vec3 c = MAIN_tex(MAIN_pos).rgb;
          float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
          return vec4((c.b - y) / 1.8556 + 0.5, (c.r - y) / 1.5748 + 0.5, 0.0, 1.0);
        }
    """.trimIndent()

    const val SCALE_CHROMA_BODY =
        "vec4 hook() { return CHROMA_tex(CHROMA_pos); }"

    // LUMA has the size of the output. Adreno misses the centre of the texel a little when it filters.
    private const val MERGE_LUMA = "texelFetch(LUMA_raw, ivec2(gl_FragCoord.xy), 0).x"

    /** The channel of a 2x2 block that [com.rinwave.media3.usershader.internal.optimization.packedLuma] stored in one texel. */
    private const val UNPACK_LUMA =
        "texelFetch(LUMA_raw, ivec2(gl_FragCoord.xy) / 2, 0)[2 * (int(gl_FragCoord.y) & 1) + (int(gl_FragCoord.x) & 1)]"

    fun isPlaneMerge(pass: UserShaderPass): Boolean =
        pass.binds.size == 2 && pass.binds[0] == ShaderStages.LUMA && pass.body == mergeBody(pass.binds[1])

    fun unpackingMerge(pass: UserShaderPass): String = pass.body.replace(MERGE_LUMA, UNPACK_LUMA)

    fun mergeBody(chroma: String) = """
        vec4 hook() {
          float y = $MERGE_LUMA;
          vec2 cbcr = ${chroma}_tex(${chroma}_pos).xy - vec2(0.5);
          return vec4(
              y + 1.5748 * cbcr.y,
              y - 0.1873 * cbcr.x - 0.4681 * cbcr.y,
              y + 1.8556 * cbcr.x,
              1.0);
        }
    """.trimIndent()
}
