# mpv shader compatibility

Survey dates: 25 and 27 December 2026. Runtime: 0.4.0 before its release. Devices: Pixel 9 Pro XL
(Mali-G715, OpenGL ES 3.2) and Xiaomi 23046RP50C (Adreno 730, Android 15).

The corpus has 467 shader files: the mpv wiki's user shader list, and popular packs such as
Anime4K, mpv-prescalers, HDR toys and mpv_PlayKit. Large packs are sampled, one or more
variants per family. Many files are variants of one shader, so read the totals as
coverage of files, not as a share of what people use.

## Results

| Category | Files | Match libplacebo | Run, not confirmed | Do nothing or black | Fail | Match on Adreno | Fail on Adreno |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Anime4K | 50 | 44 | 6 | 0 | 0 | 44 | 0 |
| Neural upscalers | 57 | 35 | 0 | 0 | 22 | 35 | 22 |
| Classic upscalers | 102 | 93 | 3 | 0 | 6 | 94 | 5 |
| Sharpening, anti-ringing | 19 | 17 | 0 | 0 | 2 | 17 | 2 |
| Denoise, deblock | 26 | 11 | 2 | 0 | 13 | 11 | 13 |
| Deband | 5 | 2 | 2 | 0 | 1 | 2 | 1 |
| Chroma upscalers | 7 | 3 | 0 | 0 | 4 | 3 | 4 |
| Downscalers, SSIM | 10 | 10 | 0 | 0 | 0 | 10 | 0 |
| Grain, noise, misc | 21 | 12 | 6 | 0 | 3 | 13 | 3 |
| Colour, effects | 41 | 13 | 8 | 1 | 19 | 14 | 18 |
| HDR toys (SDR input only) | 91 | 77 | 6 | 0 | 8 | 77 | 7 |
| CRT, pixel art | 19 | 6 | 1 | 0 | 12 | 6 | 12 |
| Geometry, stretch | 11 | 2 | 3 | 0 | 6 | 2 | 6 |
| Anti-aliasing | 5 | 2 | 0 | 0 | 3 | 2 | 3 |
| Deinterlace | 3 | 0 | 0 | 0 | 3 | 0 | 3 |
| **Total** | **467** | **327** | **37** | **1** | **102** | **330** | **99** |

The first four result columns are for Mali. Both GPUs were measured again on 27 December 2026 with
`scaler = ShaderScaler.Bilinear`, the filter of the references.

- **Match**: mean difference from libplacebo at most 1 step of 255, and at most 2 % of
  pixels differ by more than 8 steps.
- **Run, not confirmed**: the shader compiles and draws, but this test does not prove the
  picture right. Reasons are listed under [Limits](#limits).
- **Fail**: the runtime falls back to passthrough, or rejects the file.

`UserShaderValidator.check` without a device accepts most of the failing files. They fail later, in the
GLES compiler. `UserShaderValidator.checkOnDevice` runs that compiler before import.

[tools/shader-survey](../tools/shader-survey/README.md) reproduces the survey.

## Changes since 0.2.0

In 0.2.0, 249 files matched and 118 failed. Since then:

- 16 of the failing files run, and 13 of them match or change nothing, as in libplacebo. The other
  three have no usable reference here. The "Fix" column names what was missing.
- 4:2:0 references and shaders without `//!OFFSET` on both sides confirmed most of the chroma, RAVU,
  NNEDI3, superxbr, ICBI and DCCI files. Those shaders ran before, but had no usable reference.
- No file that worked in 0.2.0 stopped working.

### Adreno 730

The full survey ran on both GPUs. Four files differ:

- `colorlevel_expand`, `NEDI_Fast_luma_RT` and `gamut-mapping_flores` compile on Adreno, whose compiler is
  less strict than Mali's. The first two match libplacebo.
- `noise_static_luma_strong` draws random grain, which happened to fall within the tolerance on Adreno.

0.3.0 fixes five shader families on Adreno:

- CuNNy drew noise, because the driver lost `barrier()` synchronization after an early loop exit.
- KrigBilateral did not compile.
- ArtCNN C4F32 drew noise. The driver breaks heavy compute passes with more than 24 KB of `shared`
  arrays, so larger `vec4` arrays are stored in half precision. A heavy synthetic pass without `shared`
  memory also drew noise, so other very heavy shaders may still fail.
- `gather_*` builds of RAVU and NNEDI3 drew up to 1.1 % wrong pixels at sharp edges. They gather exactly
  between texels, where Adreno may round either way. Every gather position now moves by 1/64 texel, and
  no surveyed `gather_*` build has 0.1 % of pixels over 8 steps.

- `AMD_FSR1_RT` drew 12 % wrong pixels. It asks for `mediump` on GLES, also for coordinates, and Adreno
  computes them with 16 bits. The runtime now keeps `highp` as the default precision. No other surveyed
  file uses `mediump`.

## What is missing

The counts are for Mali.

| Gap | Files | Examples | Possible fix | Fix |
| --- | ---: | --- | --- | --- |
| Desktop GLSL that GLSL ES rejects: `int` to `float` conversion, `{ }` initialisers, non-constant global `const`, `.x` on a scalar, `fma` | 68 | SGSR, NVScaler, NVSharpen, nlmeans, hdeband, CfL Prediction, JointBilateral, film grain, NLS, crt-royale | Add the [translator](#translating-desktop-glsl): 66 of them run | |
| SPIR-V intrinsics (`dp4a`) | 16 | CuNNy `-Q` builds | None in GLES; use the regular builds | |
| 3D `//!TEXTURE` | 0, was 6 | Colour LUTs, HDR toys `lut` | Bind `sampler3D` | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1) |
| `//!BUFFER` in a fragment pass | 5 | HDR toys dynamic tone mapping, Vibe Deblock | Allow it where the GPU reports fragment storage blocks | |
| `float16_t` without a fallback | 4 | AnimeJaNai, W2xEX, ESPCN, QuickSRNet | Add the [translator](#translating-desktop-glsl), which uses `float`: all 4 match | |
| `r16f` storage images | 4 | nlmeans temporal | Store as `r32f` | |
| Option names of `//!TYPE ENUM` parameters | 0, was 4 | HDR toys `bt2390`, `transform` | Emit each name as a constant; the names are pasted in as the value today | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1) |
| `linearize` defined by the shader | 0, was 2 | crt-lottes, gba | Also define a macro with that name, so `#ifndef linearize` works | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1) |
| `//!WHEN` that leaves extra RPN values | 0, was 1 | eq_yiq | Accept it as libplacebo does | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): the cause was `==` |
| Malformed or missing a companion file | 5 | lensfix-ewa, crt-guest-advanced | Not a runtime gap; libplacebo reports errors for the first three as well | |

Two more gaps produced no error:

- **Post-scale hooks ran at the source size.** Set a [`scaler`](video.md#output-scaling-040) to resize
  the frame between `PREKERNEL` and `POSTKERNEL`. On both GPUs, SSimDownscaler, `kSSIM_dscale_md`,
  `kSSIM_upscale_ms` and `kantiring_ms` then activate and match. SSimSuperRes and `unsharp_masking` have
  the target size and match too. No other file changed its result. Without a scaler they still never
  activate, or run at the source size.
- **Initial `//!BUFFER` data was ignored** (fixed in [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1)).
  `apple-vfr` draws a black frame. It is also meant to be driven by a companion script.

### Enabling GLES extensions is not enough

On a desktop validator, `GL_EXT_shader_implicit_conversions` and related extensions fix 33
files. The Pixel's driver does not support that extension: a prototype that enabled all of them
fixed 6 of the 72 that failed this way in 0.2.0. Translation works
better.

### Translating desktop GLSL

The optional [translator](getting-started.md#desktop-glsl-shaders) turns a rejected pass into SPIR-V with glslang
and back into GLSL ES with SPIRV-Cross. The tables on this page show the library without it.

| Check | Mali-G715 | Adreno 730 |
| --- | --- | --- |
| Files rejected for desktop GLSL (68) or `float16_t` (4) that now run | 70 of 72 | 70 of 72 |
| of those, match libplacebo, or change nothing as it does | 56 | 55 |
| of those, not confirmed: 5 random grain, 6 CRT, `dots`, 2 without a usable reference | 14 | 14 |
| of those, differ from libplacebo on this GPU only | 0 | 1: `ARM_SESR_M5_QAT_int8` |
| Working files that got worse when a prototype translated every pass | 0 of 365 | not measured |
| Translation time per file | median 6 ms, 1.7 s for the slowest; the first call adds 0.1 to 0.3 s | not measured |

The library takes 2.2 MB on arm64, 0.93 MB compressed.

`k7plus_modernAnime_v2` and `crt-royale-fb-intel` still fail in glslang. The CRT pictures look like the
reference, except `crt-gdv-mini`, where the reference itself has black areas.
`ARM_SESR_M5_QAT_int8` differs mostly near edges on Adreno, by more than 8 steps in 7.6 % of pixels. The cause
is not known; the network rounds to 8 bits after every layer, so small differences in arithmetic can grow.

## Limits

- Two GPUs, one still frame of 192x108. Speed, video playback and temporal behaviour were
  not measured.
- Grain shaders use random values and cannot match exactly.
- HDR toys ran on SDR input. A match there confirms the arithmetic, not HDR output.
- Eight shaders are off at their default settings and were not exercised.

## Sources

Files were fetched on the survey date. Revisions at that time: Anime4K `7684e95`, mpv-prescalers `b3f0a59`,
ArtCNN `0837e53`, CuNNy `906031b`, HDR toys `8e6c2cd`, mpv_PlayKit `0b844fb`, AN3223/dotfiles
`ba2f859`, bShaders `d7c79b2`, mpv-retro-shaders `f4ea211`, default-shader-pack `9ab0195`,
CRT-mpv `9d555c6`, Jinc `4ac5797`, mpv-apple-vfr `a9a9dfe`. The rest are the gists and repositories
linked from the [mpv wiki](https://github.com/mpv-player/mpv/wiki/User-Scripts#user-shaders).

## Every file

"Runs, not verified" means the picture differs from libplacebo for a reason listed above, or for one
that was not investigated. The GPU columns show the current state. "Fix" links the commit that repaired
the shader after 0.2.0 and names what was missing.

### Anime4K

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| bloc97 | `Anime4K_3DGraphics_AA_Upscale_x2_US.glsl` | matches | matches | |
| bloc97 | `Anime4K_3DGraphics_Upscale_x2_US.glsl` | matches | matches | |
| bloc97 | `Anime4K_AutoDownscalePre_x2.glsl` | runs, no reference | runs, no reference | |
| bloc97 | `Anime4K_AutoDownscalePre_x4.glsl` | runs, no reference | runs, no reference | |
| bloc97 | `Anime4K_Clamp_Highlights.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| bloc97 | `Anime4K_Darken_Fast.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| bloc97 | `Anime4K_Darken_HQ.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| bloc97 | `Anime4K_Darken_VeryFast.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| bloc97 | `Anime4K_Deblur_DoG.glsl` | matches | matches | |
| bloc97 | `Anime4K_Deblur_Original.glsl` | matches | matches | |
| bloc97 | `Anime4K_Denoise_Bilateral_Mean.glsl` | matches | matches | |
| bloc97 | `Anime4K_Denoise_Bilateral_Median.glsl` | matches | matches | |
| bloc97 | `Anime4K_Denoise_Bilateral_Mode.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_CNN_L.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_CNN_M.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_CNN_S.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_CNN_Soft_L.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_CNN_Soft_M.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_CNN_Soft_S.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_CNN_Soft_VL.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_CNN_VL.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_GAN_UL.glsl` | matches | matches | |
| bloc97 | `Anime4K_Restore_GAN_UUL.glsl` | matches | matches | |
| bloc97 | `Anime4K_Thin_Fast.glsl` | matches | matches | |
| bloc97 | `Anime4K_Thin_HQ.glsl` | matches | matches | |
| bloc97 | `Anime4K_Thin_VeryFast.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_CNN_x2_L.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_CNN_x2_M.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_CNN_x2_S.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_CNN_x2_UL.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_CNN_x2_VL.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_DTD_x2.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_Deblur_DoG_x2.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_Deblur_Original_x2.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_L.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_M.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_S.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_UL.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_VL.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_DoG_x2.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_GAN_x2_M.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_GAN_x2_S.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_GAN_x3_L.glsl` | matches | matches | |
| bloc97 | `Anime4K_Upscale_Original_x2.glsl` | matches | matches | |
| bloc97 | `Upscale_Shader.glsl` | matches | matches | |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_L.glsl` | matches | matches | |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_M.glsl` | matches | matches | |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_S.glsl` | matches | matches | |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_UL.glsl` | matches | matches | |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_VL.glsl` | matches | matches | |

### Neural upscalers

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| Artoriuz | `ArtCNN_C4F16.glsl` | matches | matches | |
| Artoriuz | `ArtCNN_C4F16_DN.glsl` | matches | matches | |
| Artoriuz | `ArtCNN_C4F16_DS.glsl` | matches | matches | |
| Artoriuz | `ArtCNN_C4F32.glsl` | matches | matches | [`0ab424d`](https://github.com/LinDevHard/media3-usershader/commit/0ab424d): noise on Adreno; [`b910c58`](https://github.com/LinDevHard/media3-usershader/commit/b910c58): GPU reset at 720p on Adreno |
| Artoriuz | `ArtCNN_C4F32_DN.glsl` | matches | matches | [`0ab424d`](https://github.com/LinDevHard/media3-usershader/commit/0ab424d): noise on Adreno |
| Artoriuz | `ArtCNN_C4F32_DS.glsl` | matches | matches | [`0ab424d`](https://github.com/LinDevHard/media3-usershader/commit/0ab424d): noise on Adreno |
| funnyplanter | `CuNNy-2x12-DS-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-2x12-DS.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-2x12-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-2x12-SOFT.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-3x12-DS-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-3x12-DS.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-3x12-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-3x12-SOFT.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-4x12-DS-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-4x12-DS.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-4x12-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-4x12-SOFT.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-4x16-DS-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-4x16-DS.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-4x16-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-4x16-SOFT.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-4x24-DS-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-4x24-DS.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-4x24-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-4x24-SOFT.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-4x32-DS-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-4x32-DS.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-4x32-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-4x32-SOFT.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-8x32-DS-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-8x32-DS.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-fast-DS.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-fast-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-fast-SOFT.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-faster-DS.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-faster-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-faster-SOFT.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| funnyplanter | `CuNNy-veryfast-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics | fails: needs SPIR-V intrinsics | |
| funnyplanter | `CuNNy-veryfast-SOFT.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): no noise on Adreno |
| hooke007 | `ACNet_F8B4.glsl` | matches | matches | |
| hooke007 | `ACNet_Legacy_gan.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `ARM_SESR_M5_QAT_int8.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches on Mali but differs on Adreno |
| hooke007 | `ARNet_F8B8.glsl` | matches | matches | |
| hooke007 | `AiUpscale_Fast_2x_Photo_RT.glsl` | matches | matches | |
| hooke007 | `AiUpscale_HQ_2x_Photo.glsl` | matches | matches | |
| hooke007 | `AiUpscale_Medium_2x_Photo.glsl` | matches | matches | |
| hooke007 | `Lornatang_espcn_T91_x2.glsl` | fails: requires float16 | fails: requires float16 | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches; [`47a70b7`](https://github.com/LinDevHard/media3-usershader/commit/47a70b7): noise on Adreno |
| hooke007 | `W2xEX_AnimeVideo_Mini_x2.glsl` | fails: requires float16 | fails: requires float16 | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `WebSR_CNN_S_x2.glsl` | matches | matches | |
| hooke007 | `WebSR_CNN_XS_x2.glsl` | matches | matches | |
| hooke007 | `k7_modernAnime_FHD_x2.glsl` | matches | matches | |
| hooke007 | `k7_modernAnime_FHD_x2_TEX.glsl` | matches | matches | |
| hooke007 | `k7plus_modernAnime_v2_FHD_x2.glsl` | fails: desktop GLSL | fails: desktop GLSL | |
| hooke007 | `the_database_AnimeJaNaiV3L1_HD_x2.glsl` | fails: requires float16 | fails: requires float16 | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| igv | `FSRCNNX_x2_16-0-4-1.glsl` | matches | matches | |
| igv | `FSRCNNX_x2_8-0-4-1.glsl` | matches | matches | |

### Classic upscalers

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| agyild | `FSR.glsl` | runs, no reference | runs, no reference | |
| agyild | `NVScaler.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| agyild | `NVSharpen.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| agyild | `SGSR.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| bjin | `compute_nnedi3-nns16-win8x4.hook` | matches | matches | |
| bjin | `compute_nnedi3-nns16-win8x6.hook` | matches | matches | |
| bjin | `compute_nnedi3-nns32-win8x4.hook` | matches | matches | |
| bjin | `compute_nnedi3-nns32-win8x6.hook` | matches | matches | |
| bjin | `compute_nnedi3-nns64-win8x4.hook` | matches | matches | |
| bjin | `compute_nnedi3-nns64-win8x6.hook` | matches | matches | |
| bjin | `compute_ravu-3x-r2-rgb.hook` | runs, not verified | runs, not verified | |
| bjin | `compute_ravu-3x-r2-yuv.hook` | matches | matches | |
| bjin | `compute_ravu-3x-r2.hook` | runs, not verified | runs, not verified | |
| bjin | `compute_ravu-3x-r3-rgb.hook` | matches | matches | |
| bjin | `compute_ravu-3x-r3-yuv.hook` | matches | matches | |
| bjin | `compute_ravu-3x-r3.hook` | matches | matches | |
| bjin | `compute_ravu-3x-r4-rgb.hook` | matches | matches | |
| bjin | `compute_ravu-3x-r4-yuv.hook` | matches | matches | |
| bjin | `compute_ravu-3x-r4.hook` | matches | matches | |
| bjin | `compute_ravu-lite-ar-r2.hook` | matches | matches | |
| bjin | `compute_ravu-lite-ar-r3.hook` | matches | matches | |
| bjin | `compute_ravu-lite-ar-r4.hook` | matches | matches | |
| bjin | `compute_ravu-lite-r2.hook` | matches | matches | |
| bjin | `compute_ravu-lite-r3.hook` | matches | matches | |
| bjin | `compute_ravu-lite-r4.hook` | matches | matches | |
| bjin | `compute_ravu-r2-rgb.hook` | matches | matches | |
| bjin | `compute_ravu-r2-yuv.hook` | matches | matches | |
| bjin | `compute_ravu-r2.hook` | matches | matches | |
| bjin | `compute_ravu-r3-rgb.hook` | matches | matches | |
| bjin | `compute_ravu-r3-yuv.hook` | matches | matches | |
| bjin | `compute_ravu-r3.hook` | matches | matches | |
| bjin | `compute_ravu-r4-rgb.hook` | matches | matches | |
| bjin | `compute_ravu-r4-yuv.hook` | matches | matches | |
| bjin | `compute_ravu-r4.hook` | matches | matches | |
| bjin | `gather_nnedi3-nns16-win8x4.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_nnedi3-nns16-win8x6.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_nnedi3-nns32-win8x4.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_nnedi3-nns32-win8x6.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_nnedi3-nns64-win8x4.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_nnedi3-nns64-win8x6.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-lite-ar-r2.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-lite-ar-r3.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-lite-ar-r4.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-lite-r2.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-lite-r3.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-lite-r4.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-r2.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-r3.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-r4.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `gather_ravu-zoom-r2.hook` | matches | matches | [`7a4430e`](https://github.com/LinDevHard/media3-usershader/commit/7a4430e): wrong pixels on Adreno |
| bjin | `nnedi3-nns16-win8x4.hook` | matches | matches | |
| bjin | `nnedi3-nns16-win8x6.hook` | matches | matches | |
| bjin | `nnedi3-nns32-win8x4.hook` | matches | matches | |
| bjin | `nnedi3-nns32-win8x6.hook` | matches | matches | |
| bjin | `nnedi3-nns64-win8x4.hook` | matches | matches | |
| bjin | `nnedi3-nns64-win8x6.hook` | matches | matches | |
| bjin | `ravu-lite-ar-r2.hook` | matches | matches | |
| bjin | `ravu-lite-ar-r3.hook` | matches | matches | |
| bjin | `ravu-lite-ar-r4.hook` | matches | matches | |
| bjin | `ravu-lite-r2.hook` | matches | matches | |
| bjin | `ravu-lite-r3.hook` | matches | matches | |
| bjin | `ravu-lite-r4.hook` | matches | matches | |
| bjin | `ravu-r2-rgb.hook` | matches | matches | |
| bjin | `ravu-r2-yuv.hook` | matches | matches | |
| bjin | `ravu-r2.hook` | matches | matches | |
| bjin | `ravu-r3-rgb.hook` | matches | matches | |
| bjin | `ravu-r3-yuv.hook` | matches | matches | |
| bjin | `ravu-r3.hook` | matches | matches | |
| bjin | `ravu-r4-rgb.hook` | matches | matches | |
| bjin | `ravu-r4-yuv.hook` | matches | matches | |
| bjin | `ravu-r4.hook` | matches | matches | |
| bjin | `ravu-zoom-r2.hook` | matches | matches | |
| garamond13 | `2d_image_resampling.glsl` | matches | matches | [`9079023`](https://github.com/LinDevHard/media3-usershader/commit/9079023): local `const` |
| garamond13 | `FastCatmullRom_CHROMA.glsl` | matches | matches | [`9079023`](https://github.com/LinDevHard/media3-usershader/commit/9079023): local `const` |
| garamond13 | `FastCatmullRom_LUMA.glsl` | matches | matches | [`9079023`](https://github.com/LinDevHard/media3-usershader/commit/9079023): local `const` |
| garamond13 | `FastCatmullRom_MAIN.glsl` | matches | matches | [`9079023`](https://github.com/LinDevHard/media3-usershader/commit/9079023): local `const` |
| garamond13 | `altDownscaleLuma.glsl` | matches | matches | |
| garamond13 | `altDownscaleLumaGaussian.glsl` | matches | matches | |
| garamond13 | `altDownscaleLumaGaussianUnsharp.glsl` | matches | matches | |
| garamond13 | `altDownscaleLumaUnsharp.glsl` | matches | matches | |
| garamond13 | `altUpscaleChroma.glsl` | matches | matches | |
| garamond13 | `altUpscaleChromaUnsharp.glsl` | matches | matches | |
| garamond13 | `altUpscaleLuma.glsl` | matches | matches | |
| garamond13 | `altUpscaleLumaUnsharp.glsl` | matches | matches | |
| garamond13 | `jincDownscaleLuma.glsl` | matches | matches | |
| garamond13 | `jincDownscaleLumaGaussian.glsl` | matches | matches | |
| garamond13 | `jincDownscaleLumaGaussianUnsharp.glsl` | matches | matches | |
| garamond13 | `jincDownscaleLumaUnsharp.glsl` | matches | matches | |
| garamond13 | `jincUpscaleLuma.glsl` | matches | matches | |
| garamond13 | `jincUpscaleLumaUnsharp.glsl` | matches | matches | |
| hooke007 | `DCCI_RT.glsl` | matches | matches | |
| hooke007 | `ICBI_RT.glsl` | matches | matches | |
| hooke007 | `Intel_RAISR_x2_lowres.glsl` | matches | matches | |
| hooke007 | `MWSR_up_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `Magic_Kernel_Classic.glsl` | matches | matches | |
| hooke007 | `Magic_Kernel_Sharp2013.glsl` | matches | matches | |
| hooke007 | `Magic_Kernel_Sharp2021.glsl` | matches | matches | |
| hooke007 | `Magic_Kernel_Sharp2021_lut.glsl` | matches | matches | |
| hooke007 | `NEDI_Fast_luma_RT.glsl` | fails: desktop GLSL | matches | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `NEDI_MPDN_luma.glsl` | matches | matches | |
| hooke007 | `QCOM_SGSR_RT.glsl` | matches | matches | |
| hooke007 | `QCOM_quicksrnet_small_x2.glsl` | fails: requires float16 | fails: requires float16 | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |

### Sharpening, anti-ringing

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| Artoriuz | `PixelClipper.glsl` | matches | matches | |
| agyild | `CAS-scaled.glsl` | matches | matches | |
| agyild | `CAS.glsl` | matches | matches | |
| garamond13 | `gaussianBlur.glsl` | matches | matches | |
| garamond13 | `unsharpMask.glsl` | matches | matches | |
| garamond13 | `unsharp_masking.glsl` | matches with a `scaler` | matches with a `scaler` | [`b2fdd4d`](https://github.com/LinDevHard/media3-usershader/commit/b2fdd4d) |
| haasn | `antiring.hook` | matches | matches | |
| hooke007 | `AMD_BCAS_RT.glsl` | matches | matches | |
| hooke007 | `AMD_CAS_luma_RT.glsl` | matches | matches | |
| hooke007 | `AMD_FSR1_RT.glsl` | matches | matches | [`9079023`](https://github.com/LinDevHard/media3-usershader/commit/9079023): local `const`; [`513ef55`](https://github.com/LinDevHard/media3-usershader/commit/513ef55): wrong picture on Adreno |
| hooke007 | `Adaptive_sharpen_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `LumaSharpen_RT.glsl` | matches | matches | |
| hooke007 | `aWarpSharp2_RT.glsl` | matches | matches | |
| hooke007 | `aWarpSharp3_RT.glsl` | matches | matches | |
| hooke007 | `kwarpline_RT.glsl` | matches | matches | |
| hooke007 | `unsharp_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| igv | `SSimSuperRes.glsl` | matches with a `scaler` | matches with a `scaler` | [`b2fdd4d`](https://github.com/LinDevHard/media3-usershader/commit/b2fdd4d) |
| igv | `adaptive-sharpen.glsl` | matches | matches | |
| voltmtr | `LumaSharpenHook.glsl` | matches | matches | |

### Denoise, deblock

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| AN3223 | `guided.glsl` | matches | matches | |
| AN3223 | `guided_fast.glsl` | matches | matches | |
| AN3223 | `guided_s.glsl` | matches | matches | |
| AN3223 | `guided_s_fast.glsl` | matches | matches | |
| AN3223 | `hdeband.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| AN3223 | `nlmeans.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| AN3223 | `nlmeans_light.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| AN3223 | `nlmeans_light_sharpen_denoise.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| AN3223 | `nlmeans_light_sharpen_only.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| AN3223 | `nlmeans_light_temporal.glsl` | fails: r16f storage image | fails: r16f storage image | |
| AN3223 | `nlmeans_light_temporal_sharpen_denoise.glsl` | fails: r16f storage image | fails: r16f storage image | |
| AN3223 | `nlmeans_sharpen_denoise.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| AN3223 | `nlmeans_sharpen_only.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| AN3223 | `nlmeans_temporal.glsl` | fails: r16f storage image | fails: r16f storage image | |
| AN3223 | `nlmeans_temporal_sharpen_denoise.glsl` | fails: r16f storage image | fails: r16f storage image | |
| hooke007 | `Fast_Guided_enh_luma_RT.glsl` | matches | matches | |
| hooke007 | `Fast_Guided_enh_rgb_RT.glsl` | matches | matches | |
| hooke007 | `Fast_Guided_smth_lite.glsl` | runs, not verified | runs, not verified | |
| hooke007 | `Fast_Guided_smth_luma_RT.glsl` | matches | matches | |
| hooke007 | `Fast_Guided_smth_rgb_RT.glsl` | matches | matches | |
| hooke007 | `knl_pro_luma_RT.glsl` | matches | matches | |
| hooke007 | `knl_pro_rgb_RT.glsl` | matches | matches | |
| hooke007 | `knlm2_RT.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| hooke007 | `knlm_lite_RT.glsl` | matches | matches | |
| hooke007 | `nlmeans.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| rodk92 | `Vibe_Deblock.glsl` | fails: buffer in a fragment pass | fails: buffer in a fragment pass | |

### Deband

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| hooke007 | `hdeband.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `hdeband_rgb_RT.glsl` | matches | matches | |
| hooke007 | `kgradfun_RT.glsl` | matches | matches | |
| hooke007 | `neo_f3kdb_luma_RT.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| hooke007 | `neo_f3kdb_rgb_RT.glsl` | runs, no visible change in this test | runs, no visible change in this test | |

### Chroma upscalers

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| Artoriuz | `CfL_Prediction.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| Artoriuz | `CfL_Prediction_Lite.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| Artoriuz | `FastBilateral.glsl` | matches | matches | |
| Artoriuz | `JointBilateral.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `CfL_Prediction_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `kACfL_RT.glsl` | matches | matches | |
| igv | `KrigBilateral.glsl` | matches | matches | [`45cfc5d`](https://github.com/LinDevHard/media3-usershader/commit/45cfc5d): compiles on Adreno |

### Downscalers, SSIM

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| bjin | `acme-0.5x.hook` | matches | matches | |
| hooke007 | `DPID_RT.glsl` | matches | matches | [`9079023`](https://github.com/LinDevHard/media3-usershader/commit/9079023): local `const` |
| hooke007 | `kDPID_luma_RT.glsl` | matches | matches | |
| hooke007 | `kSSIM_dscale_luma.glsl` | matches | matches | |
| hooke007 | `kSSIM_dscale_md.glsl` | matches with a `scaler` | matches with a `scaler` | [`b2fdd4d`](https://github.com/LinDevHard/media3-usershader/commit/b2fdd4d) |
| hooke007 | `kSSIM_dscale_rgb.glsl` | matches | matches | |
| hooke007 | `kSSIM_upscale_luma_RT.glsl` | matches | matches | |
| hooke007 | `kSSIM_upscale_ms_RT.glsl` | matches with a `scaler` | matches with a `scaler` | [`b2fdd4d`](https://github.com/LinDevHard/media3-usershader/commit/b2fdd4d) |
| hooke007 | `kSSIM_upscale_rgb_RT.glsl` | matches | matches | |
| igv | `SSimDownscaler.glsl` | matches with a `scaler` | matches with a `scaler` | [`b2fdd4d`](https://github.com/LinDevHard/media3-usershader/commit/b2fdd4d) |

### Grain, noise, misc

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| haasn | `filmgrain-smooth.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| haasn | `filmgrain.glsl` | runs, not verified | runs, not verified | |
| haasn | `noise.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| hooke007 | `FineDehalo_lite_RT.glsl` | matches | matches | |
| hooke007 | `FineSharp_RT.glsl` | matches | matches | |
| hooke007 | `darkside_RT.glsl` | off at default settings | off at default settings | |
| hooke007 | `denoise_gaussian_RT.glsl` | matches | matches | |
| hooke007 | `fast_gaussian_blur_RT.glsl` | matches | matches | |
| hooke007 | `harmony_RT.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| hooke007 | `kBFDN_RT.glsl` | matches | matches | |
| hooke007 | `kCCD_RT.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| hooke007 | `kGrainFactory_RT.glsl` | runs, not verified | runs, not verified | |
| hooke007 | `kantiring_ms_RT.glsl` | matches with a `scaler` | matches with a `scaler` | [`b2fdd4d`](https://github.com/LinDevHard/media3-usershader/commit/b2fdd4d) |
| hooke007 | `kgrain_ada_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| iwalton3 | `Anime4K_Denoise_Bilateral_Mean.glsl` | matches | matches | |
| iwalton3 | `Anime4K_Denoise_Bilateral_Median.glsl` | matches | matches | |
| iwalton3 | `Anime4K_Denoise_Bilateral_Mode.glsl` | matches | matches | |
| iwalton3 | `noise_static_chroma.hook` | matches | matches | |
| iwalton3 | `noise_static_chroma_strong.hook` | matches | matches | |
| iwalton3 | `noise_static_luma.hook` | matches | matches | |
| iwalton3 | `noise_static_luma_strong.hook` | runs, not verified | matches | |

### Colour, effects

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| HaHaWTH | `apple-vfr.glsl` | black output | black output | |
| butterw | `CrossHatch.hook.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `Ex_texture.hook.glsl` | fails: libplacebo reports errors too | fails: libplacebo reports errors too | |
| butterw | `NoChroma.hook` | matches | matches | |
| butterw | `Sobel_Edge.hook.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `Test_HW_Linear_Sampling.hook` | matches | matches | |
| butterw | `bDim-35.hook` | matches | matches | |
| butterw | `bLift.hook` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `bSat.hook.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `bShadows_next.hook` | matches | matches | |
| butterw | `bSide.hook.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `blurGauss.hook.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `blurGaussR.hook.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, no reference |
| butterw | `bw-4.hook.glsl` | matches | matches | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): 3D textures |
| butterw | `bw.hook.glsl` | matches | matches | |
| butterw | `clut_id4.hook` | runs, no visible change in this test | runs, no visible change in this test | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): 3D textures |
| butterw | `cs_wkgroups.hook.glsl` | fails: libplacebo reports errors too | fails: libplacebo reports errors too | |
| butterw | `deContrast.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `dots.hook.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| butterw | `gSmooth.hook.glsl` | matches | matches | |
| butterw | `grain.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| butterw | `grain_luma.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| butterw | `kodachrome-9.hook.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): 3D textures, then desktop GLSL; [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `sCurve.hk.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `sepia_paint-4.hook.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): 3D textures, then desktop GLSL; [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| butterw | `vibrance-15.hook` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `Edge_NC_RT.glsl` | matches | matches | |
| hooke007 | `Edge_RT.glsl` | matches | matches | |
| hooke007 | `Krell_pinkgirl_RT.glsl` | matches | matches | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): 3D textures |
| hooke007 | `color_temperature_RT.glsl` | matches | matches | |
| hooke007 | `colorlevel_expand.glsl` | fails: desktop GLSL | matches | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `eq_ColorBlindSim_RT.glsl` | off at default settings | off at default settings | |
| hooke007 | `eq_HDRR_faux_RT.glsl` | runs, not verified | runs, not verified | |
| hooke007 | `eq_HDRR_kfaux_RT.glsl` | matches | matches | |
| hooke007 | `eq_clarity_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `eq_classic_RT.glsl` | runs, not verified | runs, not verified | |
| hooke007 | `eq_ntsc_RT.glsl` | matches | matches | |
| hooke007 | `eq_rgb_RT.glsl` | off at default settings | off at default settings | |
| hooke007 | `eq_temperature_RT.glsl` | off at default settings | off at default settings | |
| hooke007 | `eq_yiq_RT.glsl` | off at default settings | off at default settings | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): `==` in expressions |
| hooke007 | `kVibrance_RT.glsl` | off at default settings | off at default settings | |

### HDR toys (SDR input only)

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| hdr-toys | `gamut-mapping_bottosson.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_bt2407-annex1.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_bt2407-annex2-zcam.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_bt2407-annex2.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_bt2407-annex3.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_bt2407-annex4-zcam.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_bt2407-annex4.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_bt2407-annex5.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_bt2407-annex6.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_clip.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_false.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_flores.glsl` | fails: desktop GLSL | runs, no reference | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, no reference |
| hdr-toys | `gamut-mapping_jedypod.glsl` | matches | matches | |
| hdr-toys | `gamut-mapping_xu.glsl` | matches | matches | |
| hdr-toys | `log_acescc.glsl` | matches | matches | |
| hdr-toys | `log_acescc_inv.glsl` | matches | matches | |
| hdr-toys | `log_acescct.glsl` | matches | matches | |
| hdr-toys | `log_acescct_inv.glsl` | matches | matches | |
| hdr-toys | `log_apple_log.glsl` | matches | matches | |
| hdr-toys | `log_apple_log_inv.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hdr-toys | `log_arri_logc3.glsl` | matches | matches | |
| hdr-toys | `log_arri_logc3_inv.glsl` | matches | matches | |
| hdr-toys | `log_arri_logc4.glsl` | matches | matches | |
| hdr-toys | `log_arri_logc4_inv.glsl` | matches | matches | |
| hdr-toys | `log_blackmagic_filmgen5.glsl` | matches | matches | |
| hdr-toys | `log_blackmagic_filmgen5_inv.glsl` | matches | matches | |
| hdr-toys | `log_canon_clog2.glsl` | matches | matches | |
| hdr-toys | `log_canon_clog2_inv.glsl` | matches | matches | |
| hdr-toys | `log_canon_clog3.glsl` | matches | matches | |
| hdr-toys | `log_canon_clog3_inv.glsl` | matches | matches | |
| hdr-toys | `log_davinci_intermediate.glsl` | matches | matches | |
| hdr-toys | `log_davinci_intermediate_inv.glsl` | matches | matches | |
| hdr-toys | `log_dji_dlog.glsl` | matches | matches | |
| hdr-toys | `log_dji_dlog_inv.glsl` | matches | matches | |
| hdr-toys | `log_filmlight_tlog.glsl` | matches | matches | |
| hdr-toys | `log_filmlight_tlog_inv.glsl` | matches | matches | |
| hdr-toys | `log_fujifilm_flog.glsl` | matches | matches | |
| hdr-toys | `log_fujifilm_flog2.glsl` | matches | matches | |
| hdr-toys | `log_fujifilm_flog2_inv.glsl` | matches | matches | |
| hdr-toys | `log_fujifilm_flog_inv.glsl` | matches | matches | |
| hdr-toys | `log_gopro_protune.glsl` | matches | matches | |
| hdr-toys | `log_gopro_protune_inv.glsl` | matches | matches | |
| hdr-toys | `log_kodak_cineon.glsl` | matches | matches | |
| hdr-toys | `log_kodak_cineon_inv.glsl` | matches | matches | |
| hdr-toys | `log_leica_llog.glsl` | matches | matches | |
| hdr-toys | `log_leica_llog_inv.glsl` | matches | matches | |
| hdr-toys | `log_nikon_nlog.glsl` | matches | matches | |
| hdr-toys | `log_nikon_nlog_inv.glsl` | matches | matches | |
| hdr-toys | `log_panasonic_vlog.glsl` | matches | matches | |
| hdr-toys | `log_panasonic_vlog_inv.glsl` | matches | matches | |
| hdr-toys | `log_red_log3g10.glsl` | matches | matches | |
| hdr-toys | `log_red_log3g10_inv.glsl` | matches | matches | |
| hdr-toys | `log_sony_slog2.glsl` | matches | matches | |
| hdr-toys | `log_sony_slog2_inv.glsl` | matches | matches | |
| hdr-toys | `log_sony_slog3.glsl` | matches | matches | |
| hdr-toys | `log_sony_slog3_inv.glsl` | matches | matches | |
| hdr-toys | `tone-mapping_astra.glsl` | fails: buffer in a fragment pass | fails: buffer in a fragment pass | |
| hdr-toys | `tone-mapping_bt2390.glsl` | matches | matches | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): `ENUM` names |
| hdr-toys | `tone-mapping_bt2446a.glsl` | matches | matches | |
| hdr-toys | `tone-mapping_bt2446b.glsl` | matches | matches | |
| hdr-toys | `tone-mapping_bt2446c.glsl` | matches | matches | [`9079023`](https://github.com/LinDevHard/media3-usershader/commit/9079023): local `const` |
| hdr-toys | `tone-mapping_false.glsl` | matches | matches | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): `ENUM` names |
| hdr-toys | `tone-mapping_linear.glsl` | matches | matches | |
| hdr-toys | `tone-mapping_reinhard.glsl` | matches | matches | |
| hdr-toys | `tone-mapping_st2094-10.glsl` | fails: buffer in a fragment pass | fails: buffer in a fragment pass | |
| hdr-toys | `tone-mapping_st2094-40.glsl` | fails: buffer in a fragment pass | fails: buffer in a fragment pass | |
| hdr-toys | `tone-mapping_st2094-50.glsl` | matches | matches | |
| hdr-toys | `tone-mapping_uwa005-1.glsl` | fails: buffer in a fragment pass | fails: buffer in a fragment pass | |
| hdr-toys | `transfer-function_bt1886.glsl` | matches | matches | |
| hdr-toys | `transfer-function_bt1886_inv.glsl` | matches | matches | |
| hdr-toys | `transfer-function_bt709.glsl` | matches | matches | |
| hdr-toys | `transfer-function_bt709_inv.glsl` | matches | matches | |
| hdr-toys | `transfer-function_hlg.glsl` | matches | matches | |
| hdr-toys | `transfer-function_hlg_inv.glsl` | matches | matches | |
| hdr-toys | `transfer-function_pq.glsl` | matches | matches | |
| hdr-toys | `transfer-function_pq_inv.glsl` | matches | matches | |
| hdr-toys | `transfer-function_srgb.glsl` | matches | matches | |
| hdr-toys | `transfer-function_srgb_inv.glsl` | matches | matches | |
| hdr-toys | `utils_clip_alpha.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| hdr-toys | `utils_clip_black.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| hdr-toys | `utils_clip_both.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| hdr-toys | `utils_clip_white.glsl` | runs, no visible change in this test | runs, no visible change in this test | |
| hdr-toys | `utils_edge_detection.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): `ENUM` names, then desktop GLSL; [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hdr-toys | `utils_exposure.glsl` | off at default settings | off at default settings | |
| hdr-toys | `utils_invert.glsl` | matches | matches | |
| hdr-toys | `utils_iptpqc2.glsl` | matches | matches | |
| hdr-toys | `utils_lut.glsl` | fails: published without LUT data | fails: published without LUT data | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): 3D textures |
| hdr-toys | `utils_pts.glsl` | matches | matches | |
| hdr-toys | `utils_range.glsl` | matches | matches | |
| hdr-toys | `utils_range_inv.glsl` | matches | matches | |
| hdr-toys | `utils_transform.glsl` | runs, no visible change in this test | runs, no visible change in this test | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): `ENUM` names |

### CRT, pixel art

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| SeiferLK | `crt.glsl` | matches | matches | |
| hhirtz | `crt-aperture.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| hhirtz | `crt-gdv-mini-ultra-trinitron.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hhirtz | `crt-gdv-mini.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| hhirtz | `crt-guest-advanced-ntsc.glsl` | fails: needs a companion file | fails: needs a companion file | |
| hhirtz | `crt-hyllian.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hhirtz | `crt-lottes.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): `linearize`, then desktop GLSL; [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hhirtz | `crt-royale-fb-intel.glsl` | fails: desktop GLSL | fails: desktop GLSL | |
| hhirtz | `crt-royale-kurozumi-intel.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| hhirtz | `crt-royale-kurozumi.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| hhirtz | `crt-royale-ntsc-composite-intel.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| hhirtz | `dot.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hhirtz | `gba.glsl` | runs, reference is black | runs, reference is black | [`ec1f0c1`](https://github.com/LinDevHard/media3-usershader/commit/ec1f0c1): `linearize` |
| hhirtz | `gizmo-crt.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, runs, not confirmed |
| hooke007 | `MMPX.glsl` | matches | matches | |
| hooke007 | `OmniScale_RT.glsl` | matches | matches | |
| hooke007 | `hqx_x2.glsl` | matches | matches | |
| hooke007 | `pixellate_RT.glsl` | matches | matches | |
| hooke007 | `superxbr.glsl` | matches | matches | |

### Geometry, stretch

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| NotMithical | `NLS-Next.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| bjin | `hyperview.hook` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, changes nothing, as in libplacebo |
| bjin | `lensfix-ewa.hook` | fails: libplacebo reports errors too | fails: libplacebo reports errors too | |
| bjin | `lensfix.hook` | matches | matches | |
| hooke007 | `AMD_FidelityFX_Lens_RT.glsl` | runs, not verified | runs, not verified | [`9079023`](https://github.com/LinDevHard/media3-usershader/commit/9079023): local `const` |
| hooke007 | `ASCII_art.glsl` | runs, not verified | runs, not verified | |
| hooke007 | `NLS_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, changes nothing, as in libplacebo |
| hooke007 | `mirror_RT.glsl` | matches | matches | |
| hooke007 | `rotate_RT.glsl` | off at default settings | off at default settings | |
| sarahzrf | `nonlinear_stretch.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, changes nothing, as in libplacebo |
| tesu | `un360.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |

### Anti-aliasing

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| hooke007 | `AXAA.glsl` | matches | matches | |
| hooke007 | `DLAA_RT.glsl` | matches | matches | |
| hooke007 | `FAAA_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `Intel_CMAA2_lite.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `SMAA_lite_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |

### Deinterlace

| Source | Shader | Mali-G715 | Adreno 730 | Fix |
| --- | --- | --- | --- | --- |
| hooke007 | `deint_swa.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `deint_swa_RT.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
| hooke007 | `deint_swa_luma.glsl` | fails: desktop GLSL | fails: desktop GLSL | [`69a862a`](https://github.com/LinDevHard/media3-usershader/commit/69a862a): with the translator, matches |
