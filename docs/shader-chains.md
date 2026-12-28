# Shader chains

## Merging files

Parse each file separately, set its parameters and merge in the intended order.
This example assumes the second shader declares `//!PARAM SHARPENING`.

```kotlin
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.ShaderDocument

fun buildChain(denoise: String, sharpen: String): ShaderDocument =
    ShaderDocument.merge(
        UserShaderParser.parse(denoise),
        UserShaderParser.parse(sharpen).withParameters("SHARPENING" to 0.6f),
    )
```

`withParameters` and `merge` without a list are available since 0.5.0. An unknown name or a non-finite value
throws `IllegalArgumentException`. The values stay fixed, so leave out what
[live parameters](#live-parameters-020) should change. Up to 0.4.1, pass
`merge(documents = listOf(…), parameterValues = listOf(…))` with one map per file in the same
order. That form still works and ignores unknown names.

Pass the merged document to either processor. Passes fire in pipeline
hook order, preserving file order within each hook. Inspect `document.params`
for parameter names, defaults, bounds and, for `ENUM`, `optionNames` (0.5.0). Recreate the effect or processor
to change fixed parameters or `targetSize`.

## Live parameters (0.2.0)

Use `DYNAMIC` for scalar values that can change while rendering. The same API
works with `UserShaderGlEffect` and `UserShaderImageProcessor`.

```kotlin
val document = UserShaderParser.parse("""
    //!PARAM strength
    //!TYPE DYNAMIC float
    //!MINIMUM 0
    //!MAXIMUM 1
    1.0
    //!HOOK MAIN
    //!BIND HOOKED
    vec4 hook() {
        vec4 c = HOOKED_tex(HOOKED_pos);
        float y = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722));
        return vec4(mix(c.rgb, vec3(y), strength), c.a);
    }
""".trimIndent())
val effect = UserShaderGlEffect(document)
player.setVideoEffects(listOf(effect))

// From the slider callback, without replacing the effect
effect.parameters["strength"] = 0.65f
```

- Read `effect.parameters.names` for available controls. The GL thread takes
  one snapshot per frame. Changes update uniforms without recompiling fragment
  or compute programs. Paused video needs another frame to show the change.
- Use `parameters.update(mapOf(...))` to change several values together.
  Unknown names, fixed names and non-finite values reject the entire update.
  `parameters.reset()` restores constructor overrides or shader defaults.
- Use numeric defaults for `DYNAMIC float`, `DYNAMIC int` and `DYNAMIC uint`.
  Overrides respect each declaration's bounds. Integer uniforms truncate fractions.
- Plain parameters, `DEFINE`, `CONSTANT` and values used in `WIDTH`, `HEIGHT` or
  `WHEN` stay fixed. In merged chains, per-file overrides stay pinned.
  Other declarations sharing a name must all support live updates.
  Use a fixed parameter wherever GLSL requires a compile-time constant.

For conditional upscaling, supply the actual display size using
`androidx.media3.common.util.Size`. This gives `//!WHEN` the intended
`OUTPUT` dimensions. The shader's `//!WIDTH` and `//!HEIGHT` determine the
result size. Without a target, the planner assumes 4× input for these gates.

## Supported shader format

The parser accepts mpv user-shader blocks with contiguous `//!` directives
followed by GLSL. The runtime supports:

- Pass directives `//!DESC`, `//!HOOK` (including several hooks per pass),
  `//!BIND`, `//!SAVE`, `//!WIDTH`, `//!HEIGHT`, `//!WHEN`, `//!COMPONENTS` and
  `//!OFFSET` (coordinates or `ALIGN`). Size and condition expressions use
  the supported RPN operators `+ - * / % > < >= <= = == !`.
- Frame hooks and virtual `LUMA`, `CHROMA` and `CHROMA_SCALED` planes.
  Per-bind texture helpers and the common frame, size and colour conversion
  globals are available. Texture gather needs ES 3.1.
- `//!TEXTURE` blocks with `//!SIZE`, `//!FORMAT`, `//!FILTER`, `//!BORDER` and
  hex texel data for 1D, 2D and 3D textures. 3D textures are `sampler3D`, as
  colour LUT shaders expect. 2D `//!STORAGE` images need ES 3.1.
- `//!PARAM` blocks with `//!TYPE` (`ENUM`, `DYNAMIC`, `CONSTANT`, `DEFINE`),
  `//!MINIMUM`, `//!MAXIMUM` and a default value. `ENUM` takes one option name
  per line; its value is the option index, starting at 0.
- `//!COMPUTE` passes and `//!BUFFER` blocks with `//!VAR`, optional hex
  initial data and optional `//!STORAGE` on ES 3.1. Use two positive block dimensions, optionally
  followed by two positive local workgroup dimensions. Starting with 0.1.2,
  the runtime checks workgroup and resource limits on the active GL context.
  Use unique texture and buffer names across all merged files.

See the [runtime plan](https://github.com/LinDevHard/sakuro/blob/b0a3b08f33e1f2d25f22cebba3c9197796310e27/docs/plans/user-shader-runtime-plan.md)
for the full feature matrix and implementation details.

### Compute compatibility

Place `#extension` directives at the start of each pass body. They may be inside
`#if` blocks that hold no code.
Compute `*_pos` uses the pixel center in the current output image, while
`*_pt` remains the reciprocal size of the bound input.

[ArtCNN C4F16](https://github.com/Artoriuz/ArtCNN/blob/0837e5326e710f49e2ab0a8d995da0708047442e/GLSL/ArtCNN_C4F16.glsl)
and [CuNNy 2x12 DS](https://github.com/funnyplanter/CuNNy/blob/906031bb00c15dd6a6bbbaa21c0eb0b724ca8437/mpv/ds/CuNNy-2x12-DS.glsl)
match libplacebo within 4 steps of 255 on Mali-G715 and Adreno 730. The
device tests cover a test pattern, checkerboards, an odd-sized picture and a
video frame. See the [compatibility survey](shader-compatibility.md) for
other variants.
