# mpv shader compatibility

Survey date: 25 December 2026. Runtime: 0.2.0. Device: Pixel 9 Pro XL (Mali-G715,
OpenGL ES 3.2). The tables do not cover Adreno; see the partial check below.

The corpus has 467 shader files: the mpv wiki's user shader list, and popular packs such as
Anime4K, mpv-prescalers, HDR toys and mpv_PlayKit. Large packs are sampled, one or more
variants per family. Many files are variants of one shader, so read the totals as
coverage of files, not as a share of what people use.

## Results

| Category | Files | Match libplacebo | Run, not confirmed | Do nothing or black | Fail |
| --- | ---: | ---: | ---: | ---: | ---: |
| Anime4K | 50 | 43 | 7 | 0 | 0 |
| Neural upscalers | 57 | 35 | 0 | 0 | 22 |
| Classic upscalers | 102 | 43 | 49 | 0 | 10 |
| Sharpening, anti-ringing | 19 | 12 | 4 | 0 | 3 |
| Denoise, deblock | 26 | 7 | 6 | 0 | 13 |
| Deband | 5 | 1 | 3 | 0 | 1 |
| Chroma upscalers | 7 | 0 | 3 | 0 | 4 |
| Downscalers, SSIM | 10 | 5 | 1 | 3 | 1 |
| Grain, noise, misc | 21 | 9 | 8 | 1 | 3 |
| Colour, effects | 41 | 11 | 6 | 1 | 23 |
| HDR toys (SDR input only) | 91 | 74 | 5 | 0 | 12 |
| CRT, pixel art | 19 | 5 | 1 | 0 | 13 |
| Geometry, stretch | 11 | 2 | 2 | 0 | 7 |
| Anti-aliasing | 5 | 2 | 0 | 0 | 3 |
| Deinterlace | 3 | 0 | 0 | 0 | 3 |
| **Total** | **467** | **249** | **95** | **5** | **118** |

- **Match**: mean difference from libplacebo at most 1 step of 255, and at most 2 % of
  pixels differ by more than 8 steps.
- **Run, not confirmed**: the shader compiles and draws, but this test does not prove the
  picture right. Reasons are listed under [Limits](#limits).
- **Fail**: the runtime falls back to passthrough, or rejects the file.

`UserShaderValidator.check` without a device accepts 98 of the 118 failing files. They fail
later, in the GLES compiler, so an importing app reports no problem.

## Changes since the survey

The tables below describe 0.2.0. The unreleased code adds 3D textures, `ENUM` option names,
`linearize` guards, initial `//!BUFFER` data and `==` in expressions. A rerun of 460 of the 467
files on the same device found no new failures. The seven slowest neural shaders were not rerun.

- Eight files that failed now run: `bw-4`, `clut_id4`, `Krell_pinkgirl_RT`, `eq_yiq_RT`,
  `tone-mapping_bt2390`, `tone-mapping_false`, `utils_transform` and `gba`. All match libplacebo
  except `gba`, which was not compared because its output size differs from the reference.
- Four got past the listed gap and now fail on desktop GLSL: `kodachrome-9`, `sepia_paint-4`,
  `utils_edge_detection` and `crt-lottes`.
- `utils_lut` ships without LUT data and cannot run as published.

Chroma and `//!OFFSET` shaders now have usable references in the device tests: 4:2:0 planes for the
first, and output compared before the offset for the second. CuNNy fast DS, NNEDI3 (nns32) and
FastBilateral match libplacebo within 1 step of 255. KrigBilateral has one pixel 3 steps off. RAVU r3
differs by more than 2 steps on 0.7 % of pixels. The other files in these families were not compared again.

`UserShaderValidator.checkOnDevice` compiles a shader before import. In a run over 411 files it
rejected all 108 that still fail, plus `AMD_FSR1_RT` and `NVSharpen`, which fail only at some scales.

### Adreno 730

A partial check on a Xiaomi 23046RP50C (Android 15), not a rerun of the survey:

- The ten libplacebo references in the device tests pass. Anime4K S, FSRCNNX and FastBilateral
  differ slightly more than on Mali: at most 6 steps, on up to 0.14 % of pixels over 2 steps.
- All 18 CuNNy builds without SPIR-V intrinsics match the Mali output within 2 steps. CuNNy fast DS
  drew noise there before the unreleased fix.
- KrigBilateral did not compile there before the unreleased fix. It now has one pixel 3 steps off.

## What is missing

| Gap | Files | Examples | Possible fix |
| --- | ---: | --- | --- |
| Desktop GLSL that GLSL ES rejects: `int` to `float` conversion, `{ }` initialisers, non-constant `const`, `.x` on a scalar, `fma` | 72 | SGSR, NVScaler, NVSharpen, nlmeans, hdeband, CfL Prediction, JointBilateral, film grain, NLS, crt-royale | Translate with glslang and SPIRV-Cross, or rewrite the source |
| SPIR-V intrinsics (`dp4a`) | 16 | CuNNy `-Q` builds | None in GLES; use the regular builds |
| 3D `//!TEXTURE` | 6 | Colour LUTs, HDR toys `lut` | Bind `sampler3D` |
| `//!BUFFER` in a fragment pass | 5 | HDR toys dynamic tone mapping, Vibe Deblock | Allow it where the GPU reports fragment storage blocks |
| `float16_t` without a fallback | 4 | AnimeJaNai, W2xEX, ESPCN, QuickSRNet | Define the types as `mediump` |
| `r16f` storage images | 4 | nlmeans temporal | Store as `r32f` |
| Option names of `//!TYPE ENUM` parameters | 4 | HDR toys `bt2390`, `transform` | Emit each name as a constant; the names are pasted in as the value today |
| `linearize` defined by the shader | 2 | crt-lottes, gba | Also define a macro with that name, so `#ifndef linearize` works |
| `//!WHEN` that leaves extra RPN values | 1 | eq_yiq | Accept it as libplacebo does |
| Malformed or missing a companion file | 4 | lensfix-ewa, crt-guest-advanced | Not a runtime gap; libplacebo reports errors for the first three as well |

Two more gaps produce no error:

- **Post-scale hooks run at the source size.** The runtime has no scaler between
  `PREKERNEL` and `POSTKERNEL`. SSimDownscaler, `kSSIM_dscale_md`, `kSSIM_upscale_ms` and
  `kantiring_ms` therefore never activate. SSimSuperRes, PixelClipper, antiring and
  output-size CRT shaders run, but not at display resolution.
- **Initial `//!BUFFER` data is ignored.** The parser drops it and the buffer starts at zero.
  `apple-vfr` draws a black frame. It is also meant to be driven by a companion script.

### Enabling GLES extensions is not enough

On a desktop validator, `GL_EXT_shader_implicit_conversions` and related extensions fix 33
files. The Pixel's driver does not support that extension: a prototype that enabled all of them
fixed 6 of the 72 on the device. The desktop GLSL front end of glslang accepts at least 67 of the
72. Converting the result back to GLSL ES was not tested.

## Limits

- One GPU, one still frame of 192x108. Speed, video playback and temporal behaviour were
  not measured.
- RAVU, NNEDI3, superxbr, ICBI and DCCI use `//!OFFSET`. Their libplacebo reference is shifted by
  about half a pixel, so 47 files cannot be confirmed by pixels.
- Chroma shaders differ because the reference received full-resolution chroma and the
  runtime creates half-resolution chroma. They need a 4:2:0 reference.
- Grain shaders use random values and cannot match exactly.
- HDR toys ran on SDR input. A match there confirms the arithmetic, not HDR output.
- Seven shaders are off at their default settings and were not exercised.

## Sources

Files were fetched on the survey date. Revisions at that time: Anime4K `7684e95`, mpv-prescalers `b3f0a59`,
ArtCNN `0837e53`, CuNNy `906031b`, HDR toys `8e6c2cd`, mpv_PlayKit `0b844fb`, AN3223/dotfiles
`ba2f859`, bShaders `d7c79b2`, mpv-retro-shaders `f4ea211`, default-shader-pack `9ab0195`,
CRT-mpv `9d555c6`, Jinc `4ac5797`, mpv-apple-vfr `a9a9dfe`. The rest are the gists and repositories
linked from the [mpv wiki](https://github.com/mpv-player/mpv/wiki/User-Scripts#user-shaders).

## Every file

"Runs, not verified" means the picture differs from libplacebo for a reason listed above, or for one
that was not investigated.

### Anime4K

| Source | Shader | Result |
| --- | --- | --- |
| bloc97 | `Anime4K_3DGraphics_AA_Upscale_x2_US.glsl` | matches |
| bloc97 | `Anime4K_3DGraphics_Upscale_x2_US.glsl` | matches |
| bloc97 | `Anime4K_AutoDownscalePre_x2.glsl` | runs, no reference |
| bloc97 | `Anime4K_AutoDownscalePre_x4.glsl` | runs, no reference |
| bloc97 | `Anime4K_Clamp_Highlights.glsl` | runs, no visible change in this test |
| bloc97 | `Anime4K_Darken_Fast.glsl` | runs, no visible change in this test |
| bloc97 | `Anime4K_Darken_HQ.glsl` | runs, no visible change in this test |
| bloc97 | `Anime4K_Darken_VeryFast.glsl` | runs, no visible change in this test |
| bloc97 | `Anime4K_Deblur_DoG.glsl` | matches |
| bloc97 | `Anime4K_Deblur_Original.glsl` | matches |
| bloc97 | `Anime4K_Denoise_Bilateral_Mean.glsl` | matches |
| bloc97 | `Anime4K_Denoise_Bilateral_Median.glsl` | matches |
| bloc97 | `Anime4K_Denoise_Bilateral_Mode.glsl` | matches |
| bloc97 | `Anime4K_Restore_CNN_L.glsl` | matches |
| bloc97 | `Anime4K_Restore_CNN_M.glsl` | matches |
| bloc97 | `Anime4K_Restore_CNN_S.glsl` | matches |
| bloc97 | `Anime4K_Restore_CNN_Soft_L.glsl` | matches |
| bloc97 | `Anime4K_Restore_CNN_Soft_M.glsl` | matches |
| bloc97 | `Anime4K_Restore_CNN_Soft_S.glsl` | matches |
| bloc97 | `Anime4K_Restore_CNN_Soft_VL.glsl` | matches |
| bloc97 | `Anime4K_Restore_CNN_VL.glsl` | matches |
| bloc97 | `Anime4K_Restore_GAN_UL.glsl` | matches |
| bloc97 | `Anime4K_Restore_GAN_UUL.glsl` | matches |
| bloc97 | `Anime4K_Thin_Fast.glsl` | matches |
| bloc97 | `Anime4K_Thin_HQ.glsl` | matches |
| bloc97 | `Anime4K_Thin_VeryFast.glsl` | matches |
| bloc97 | `Anime4K_Upscale_CNN_x2_L.glsl` | matches |
| bloc97 | `Anime4K_Upscale_CNN_x2_M.glsl` | matches |
| bloc97 | `Anime4K_Upscale_CNN_x2_S.glsl` | matches |
| bloc97 | `Anime4K_Upscale_CNN_x2_UL.glsl` | matches |
| bloc97 | `Anime4K_Upscale_CNN_x2_VL.glsl` | matches |
| bloc97 | `Anime4K_Upscale_DTD_x2.glsl` | matches |
| bloc97 | `Anime4K_Upscale_Deblur_DoG_x2.glsl` | matches |
| bloc97 | `Anime4K_Upscale_Deblur_Original_x2.glsl` | matches |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_L.glsl` | matches |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_M.glsl` | matches |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_S.glsl` | matches |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_UL.glsl` | matches |
| bloc97 | `Anime4K_Upscale_Denoise_CNN_x2_VL.glsl` | matches |
| bloc97 | `Anime4K_Upscale_DoG_x2.glsl` | matches |
| bloc97 | `Anime4K_Upscale_GAN_x2_M.glsl` | matches |
| bloc97 | `Anime4K_Upscale_GAN_x2_S.glsl` | matches |
| bloc97 | `Anime4K_Upscale_GAN_x3_L.glsl` | runs, no visible change in this test |
| bloc97 | `Anime4K_Upscale_Original_x2.glsl` | matches |
| bloc97 | `Upscale_Shader.glsl` | matches |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_L.glsl` | matches |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_M.glsl` | matches |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_S.glsl` | matches |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_UL.glsl` | matches |
| iwalton3 | `Anime4K_Upscale_Denoise_CNN_x2_VL.glsl` | matches |

### Neural upscalers

| Source | Shader | Result |
| --- | --- | --- |
| Artoriuz | `ArtCNN_C4F16.glsl` | matches |
| Artoriuz | `ArtCNN_C4F16_DN.glsl` | matches |
| Artoriuz | `ArtCNN_C4F16_DS.glsl` | matches |
| Artoriuz | `ArtCNN_C4F32.glsl` | matches |
| Artoriuz | `ArtCNN_C4F32_DN.glsl` | matches |
| Artoriuz | `ArtCNN_C4F32_DS.glsl` | matches |
| funnyplanter | `CuNNy-2x12-DS-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-2x12-DS.glsl` | matches |
| funnyplanter | `CuNNy-2x12-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-2x12-SOFT.glsl` | matches |
| funnyplanter | `CuNNy-3x12-DS-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-3x12-DS.glsl` | matches |
| funnyplanter | `CuNNy-3x12-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-3x12-SOFT.glsl` | matches |
| funnyplanter | `CuNNy-4x12-DS-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-4x12-DS.glsl` | matches |
| funnyplanter | `CuNNy-4x12-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-4x12-SOFT.glsl` | matches |
| funnyplanter | `CuNNy-4x16-DS-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-4x16-DS.glsl` | matches |
| funnyplanter | `CuNNy-4x16-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-4x16-SOFT.glsl` | matches |
| funnyplanter | `CuNNy-4x24-DS-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-4x24-DS.glsl` | matches |
| funnyplanter | `CuNNy-4x24-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-4x24-SOFT.glsl` | matches |
| funnyplanter | `CuNNy-4x32-DS-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-4x32-DS.glsl` | matches |
| funnyplanter | `CuNNy-4x32-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-4x32-SOFT.glsl` | matches |
| funnyplanter | `CuNNy-8x32-DS-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-8x32-DS.glsl` | matches |
| funnyplanter | `CuNNy-fast-DS.glsl` | matches |
| funnyplanter | `CuNNy-fast-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-fast-SOFT.glsl` | matches |
| funnyplanter | `CuNNy-faster-DS.glsl` | matches |
| funnyplanter | `CuNNy-faster-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-faster-SOFT.glsl` | matches |
| funnyplanter | `CuNNy-veryfast-SOFT-Q.glsl` | fails: needs SPIR-V intrinsics |
| funnyplanter | `CuNNy-veryfast-SOFT.glsl` | matches |
| hooke007 | `ACNet_F8B4.glsl` | matches |
| hooke007 | `ACNet_Legacy_gan.glsl` | fails: desktop GLSL |
| hooke007 | `ARM_SESR_M5_QAT_int8.glsl` | fails: desktop GLSL |
| hooke007 | `ARNet_F8B8.glsl` | matches |
| hooke007 | `AiUpscale_Fast_2x_Photo_RT.glsl` | matches |
| hooke007 | `AiUpscale_HQ_2x_Photo.glsl` | matches |
| hooke007 | `AiUpscale_Medium_2x_Photo.glsl` | matches |
| hooke007 | `Lornatang_espcn_T91_x2.glsl` | fails: requires float16 |
| hooke007 | `W2xEX_AnimeVideo_Mini_x2.glsl` | fails: requires float16 |
| hooke007 | `WebSR_CNN_S_x2.glsl` | matches |
| hooke007 | `WebSR_CNN_XS_x2.glsl` | matches |
| hooke007 | `k7_modernAnime_FHD_x2.glsl` | matches |
| hooke007 | `k7_modernAnime_FHD_x2_TEX.glsl` | matches |
| hooke007 | `k7plus_modernAnime_v2_FHD_x2.glsl` | fails: desktop GLSL |
| hooke007 | `the_database_AnimeJaNaiV3L1_HD_x2.glsl` | fails: requires float16 |
| igv | `FSRCNNX_x2_16-0-4-1.glsl` | matches |
| igv | `FSRCNNX_x2_8-0-4-1.glsl` | matches |

### Classic upscalers

| Source | Shader | Result |
| --- | --- | --- |
| agyild | `FSR.glsl` | runs, no reference |
| agyild | `NVScaler.glsl` | fails: desktop GLSL |
| agyild | `NVSharpen.glsl` | fails: desktop GLSL |
| agyild | `SGSR.glsl` | fails: desktop GLSL |
| bjin | `compute_nnedi3-nns16-win8x4.hook` | runs, reference shifted |
| bjin | `compute_nnedi3-nns16-win8x6.hook` | runs, reference shifted |
| bjin | `compute_nnedi3-nns32-win8x4.hook` | runs, reference shifted |
| bjin | `compute_nnedi3-nns32-win8x6.hook` | runs, reference shifted |
| bjin | `compute_nnedi3-nns64-win8x4.hook` | runs, reference shifted |
| bjin | `compute_nnedi3-nns64-win8x6.hook` | runs, reference shifted |
| bjin | `compute_ravu-3x-r2-rgb.hook` | runs, reference shifted |
| bjin | `compute_ravu-3x-r2-yuv.hook` | runs, reference shifted |
| bjin | `compute_ravu-3x-r2.hook` | runs, reference shifted |
| bjin | `compute_ravu-3x-r3-rgb.hook` | matches |
| bjin | `compute_ravu-3x-r3-yuv.hook` | runs, reference shifted |
| bjin | `compute_ravu-3x-r3.hook` | matches |
| bjin | `compute_ravu-3x-r4-rgb.hook` | matches |
| bjin | `compute_ravu-3x-r4-yuv.hook` | runs, reference shifted |
| bjin | `compute_ravu-3x-r4.hook` | matches |
| bjin | `compute_ravu-lite-ar-r2.hook` | matches |
| bjin | `compute_ravu-lite-ar-r3.hook` | matches |
| bjin | `compute_ravu-lite-ar-r4.hook` | matches |
| bjin | `compute_ravu-lite-r2.hook` | matches |
| bjin | `compute_ravu-lite-r3.hook` | matches |
| bjin | `compute_ravu-lite-r4.hook` | matches |
| bjin | `compute_ravu-r2-rgb.hook` | runs, reference shifted |
| bjin | `compute_ravu-r2-yuv.hook` | runs, reference shifted |
| bjin | `compute_ravu-r2.hook` | runs, reference shifted |
| bjin | `compute_ravu-r3-rgb.hook` | runs, reference shifted |
| bjin | `compute_ravu-r3-yuv.hook` | runs, reference shifted |
| bjin | `compute_ravu-r3.hook` | runs, reference shifted |
| bjin | `compute_ravu-r4-rgb.hook` | runs, reference shifted |
| bjin | `compute_ravu-r4-yuv.hook` | runs, reference shifted |
| bjin | `compute_ravu-r4.hook` | runs, reference shifted |
| bjin | `gather_nnedi3-nns16-win8x4.hook` | runs, reference shifted |
| bjin | `gather_nnedi3-nns16-win8x6.hook` | runs, reference shifted |
| bjin | `gather_nnedi3-nns32-win8x4.hook` | runs, reference shifted |
| bjin | `gather_nnedi3-nns32-win8x6.hook` | runs, reference shifted |
| bjin | `gather_nnedi3-nns64-win8x4.hook` | runs, reference shifted |
| bjin | `gather_nnedi3-nns64-win8x6.hook` | runs, reference shifted |
| bjin | `gather_ravu-lite-ar-r2.hook` | matches |
| bjin | `gather_ravu-lite-ar-r3.hook` | matches |
| bjin | `gather_ravu-lite-ar-r4.hook` | matches |
| bjin | `gather_ravu-lite-r2.hook` | matches |
| bjin | `gather_ravu-lite-r3.hook` | matches |
| bjin | `gather_ravu-lite-r4.hook` | matches |
| bjin | `gather_ravu-r2.hook` | runs, reference shifted |
| bjin | `gather_ravu-r3.hook` | runs, reference shifted |
| bjin | `gather_ravu-r4.hook` | runs, reference shifted |
| bjin | `gather_ravu-zoom-r2.hook` | matches |
| bjin | `nnedi3-nns16-win8x4.hook` | runs, reference shifted |
| bjin | `nnedi3-nns16-win8x6.hook` | runs, reference shifted |
| bjin | `nnedi3-nns32-win8x4.hook` | runs, reference shifted |
| bjin | `nnedi3-nns32-win8x6.hook` | runs, reference shifted |
| bjin | `nnedi3-nns64-win8x4.hook` | runs, reference shifted |
| bjin | `nnedi3-nns64-win8x6.hook` | runs, reference shifted |
| bjin | `ravu-lite-ar-r2.hook` | matches |
| bjin | `ravu-lite-ar-r3.hook` | matches |
| bjin | `ravu-lite-ar-r4.hook` | matches |
| bjin | `ravu-lite-r2.hook` | matches |
| bjin | `ravu-lite-r3.hook` | matches |
| bjin | `ravu-lite-r4.hook` | matches |
| bjin | `ravu-r2-rgb.hook` | runs, reference shifted |
| bjin | `ravu-r2-yuv.hook` | runs, reference shifted |
| bjin | `ravu-r2.hook` | runs, reference shifted |
| bjin | `ravu-r3-rgb.hook` | runs, reference shifted |
| bjin | `ravu-r3-yuv.hook` | runs, reference shifted |
| bjin | `ravu-r3.hook` | runs, reference shifted |
| bjin | `ravu-r4-rgb.hook` | runs, reference shifted |
| bjin | `ravu-r4-yuv.hook` | runs, reference shifted |
| bjin | `ravu-r4.hook` | runs, reference shifted |
| bjin | `ravu-zoom-r2.hook` | matches |
| garamond13 | `2d_image_resampling.glsl` | fails: desktop GLSL |
| garamond13 | `FastCatmullRom_CHROMA.glsl` | fails: desktop GLSL |
| garamond13 | `FastCatmullRom_LUMA.glsl` | fails: desktop GLSL |
| garamond13 | `FastCatmullRom_MAIN.glsl` | fails: desktop GLSL |
| garamond13 | `altDownscaleLuma.glsl` | matches |
| garamond13 | `altDownscaleLumaGaussian.glsl` | matches |
| garamond13 | `altDownscaleLumaGaussianUnsharp.glsl` | matches |
| garamond13 | `altDownscaleLumaUnsharp.glsl` | matches |
| garamond13 | `altUpscaleChroma.glsl` | runs, not verified |
| garamond13 | `altUpscaleChromaUnsharp.glsl` | runs, not verified |
| garamond13 | `altUpscaleLuma.glsl` | matches |
| garamond13 | `altUpscaleLumaUnsharp.glsl` | matches |
| garamond13 | `jincDownscaleLuma.glsl` | matches |
| garamond13 | `jincDownscaleLumaGaussian.glsl` | matches |
| garamond13 | `jincDownscaleLumaGaussianUnsharp.glsl` | matches |
| garamond13 | `jincDownscaleLumaUnsharp.glsl` | matches |
| garamond13 | `jincUpscaleLuma.glsl` | matches |
| garamond13 | `jincUpscaleLumaUnsharp.glsl` | matches |
| hooke007 | `DCCI_RT.glsl` | runs, reference shifted |
| hooke007 | `ICBI_RT.glsl` | runs, reference shifted |
| hooke007 | `Intel_RAISR_x2_lowres.glsl` | matches |
| hooke007 | `MWSR_up_RT.glsl` | fails: desktop GLSL |
| hooke007 | `Magic_Kernel_Classic.glsl` | matches |
| hooke007 | `Magic_Kernel_Sharp2013.glsl` | matches |
| hooke007 | `Magic_Kernel_Sharp2021.glsl` | matches |
| hooke007 | `Magic_Kernel_Sharp2021_lut.glsl` | matches |
| hooke007 | `NEDI_Fast_luma_RT.glsl` | fails: desktop GLSL |
| hooke007 | `NEDI_MPDN_luma.glsl` | matches |
| hooke007 | `QCOM_SGSR_RT.glsl` | matches |
| hooke007 | `QCOM_quicksrnet_small_x2.glsl` | fails: requires float16 |

### Sharpening, anti-ringing

| Source | Shader | Result |
| --- | --- | --- |
| Artoriuz | `PixelClipper.glsl` | runs, not verified |
| agyild | `CAS-scaled.glsl` | matches |
| agyild | `CAS.glsl` | matches |
| garamond13 | `gaussianBlur.glsl` | matches |
| garamond13 | `unsharpMask.glsl` | matches |
| garamond13 | `unsharp_masking.glsl` | runs, not verified |
| haasn | `antiring.hook` | runs, not verified |
| hooke007 | `AMD_BCAS_RT.glsl` | matches |
| hooke007 | `AMD_CAS_luma_RT.glsl` | matches |
| hooke007 | `AMD_FSR1_RT.glsl` | fails: desktop GLSL |
| hooke007 | `Adaptive_sharpen_RT.glsl` | fails: desktop GLSL |
| hooke007 | `LumaSharpen_RT.glsl` | matches |
| hooke007 | `aWarpSharp2_RT.glsl` | matches |
| hooke007 | `aWarpSharp3_RT.glsl` | matches |
| hooke007 | `kwarpline_RT.glsl` | matches |
| hooke007 | `unsharp_RT.glsl` | fails: desktop GLSL |
| igv | `SSimSuperRes.glsl` | runs, no visible change in this test |
| igv | `adaptive-sharpen.glsl` | matches |
| voltmtr | `LumaSharpenHook.glsl` | matches |

### Denoise, deblock

| Source | Shader | Result |
| --- | --- | --- |
| AN3223 | `guided.glsl` | runs, not verified |
| AN3223 | `guided_fast.glsl` | runs, not verified |
| AN3223 | `guided_s.glsl` | runs, not verified |
| AN3223 | `guided_s_fast.glsl` | runs, not verified |
| AN3223 | `hdeband.glsl` | fails: desktop GLSL |
| AN3223 | `nlmeans.glsl` | fails: desktop GLSL |
| AN3223 | `nlmeans_light.glsl` | fails: desktop GLSL |
| AN3223 | `nlmeans_light_sharpen_denoise.glsl` | fails: desktop GLSL |
| AN3223 | `nlmeans_light_sharpen_only.glsl` | fails: desktop GLSL |
| AN3223 | `nlmeans_light_temporal.glsl` | fails: r16f storage image |
| AN3223 | `nlmeans_light_temporal_sharpen_denoise.glsl` | fails: r16f storage image |
| AN3223 | `nlmeans_sharpen_denoise.glsl` | fails: desktop GLSL |
| AN3223 | `nlmeans_sharpen_only.glsl` | fails: desktop GLSL |
| AN3223 | `nlmeans_temporal.glsl` | fails: r16f storage image |
| AN3223 | `nlmeans_temporal_sharpen_denoise.glsl` | fails: r16f storage image |
| hooke007 | `Fast_Guided_enh_luma_RT.glsl` | matches |
| hooke007 | `Fast_Guided_enh_rgb_RT.glsl` | matches |
| hooke007 | `Fast_Guided_smth_lite.glsl` | runs, not verified |
| hooke007 | `Fast_Guided_smth_luma_RT.glsl` | matches |
| hooke007 | `Fast_Guided_smth_rgb_RT.glsl` | matches |
| hooke007 | `knl_pro_luma_RT.glsl` | matches |
| hooke007 | `knl_pro_rgb_RT.glsl` | matches |
| hooke007 | `knlm2_RT.glsl` | runs, no visible change in this test |
| hooke007 | `knlm_lite_RT.glsl` | matches |
| hooke007 | `nlmeans.glsl` | fails: desktop GLSL |
| rodk92 | `Vibe_Deblock.glsl` | fails: buffer in a fragment pass |

### Deband

| Source | Shader | Result |
| --- | --- | --- |
| hooke007 | `hdeband.glsl` | fails: desktop GLSL |
| hooke007 | `hdeband_rgb_RT.glsl` | matches |
| hooke007 | `kgradfun_RT.glsl` | runs, not verified |
| hooke007 | `neo_f3kdb_luma_RT.glsl` | runs, no visible change in this test |
| hooke007 | `neo_f3kdb_rgb_RT.glsl` | runs, no visible change in this test |

### Chroma upscalers

| Source | Shader | Result |
| --- | --- | --- |
| Artoriuz | `CfL_Prediction.glsl` | fails: desktop GLSL |
| Artoriuz | `CfL_Prediction_Lite.glsl` | fails: desktop GLSL |
| Artoriuz | `FastBilateral.glsl` | runs, not verified |
| Artoriuz | `JointBilateral.glsl` | fails: desktop GLSL |
| hooke007 | `CfL_Prediction_RT.glsl` | fails: desktop GLSL |
| hooke007 | `kACfL_RT.glsl` | runs, not verified |
| igv | `KrigBilateral.glsl` | runs, not verified |

### Downscalers, SSIM

| Source | Shader | Result |
| --- | --- | --- |
| bjin | `acme-0.5x.hook` | runs, not verified |
| hooke007 | `DPID_RT.glsl` | fails: desktop GLSL |
| hooke007 | `kDPID_luma_RT.glsl` | matches |
| hooke007 | `kSSIM_dscale_luma.glsl` | matches |
| hooke007 | `kSSIM_dscale_md.glsl` | never activates |
| hooke007 | `kSSIM_dscale_rgb.glsl` | matches |
| hooke007 | `kSSIM_upscale_luma_RT.glsl` | matches |
| hooke007 | `kSSIM_upscale_ms_RT.glsl` | never activates |
| hooke007 | `kSSIM_upscale_rgb_RT.glsl` | matches |
| igv | `SSimDownscaler.glsl` | never activates |

### Grain, noise, misc

| Source | Shader | Result |
| --- | --- | --- |
| haasn | `filmgrain-smooth.glsl` | fails: desktop GLSL |
| haasn | `filmgrain.glsl` | runs, not verified |
| haasn | `noise.glsl` | fails: desktop GLSL |
| hooke007 | `FineDehalo_lite_RT.glsl` | matches |
| hooke007 | `FineSharp_RT.glsl` | matches |
| hooke007 | `darkside_RT.glsl` | off at default settings |
| hooke007 | `denoise_gaussian_RT.glsl` | matches |
| hooke007 | `fast_gaussian_blur_RT.glsl` | matches |
| hooke007 | `harmony_RT.glsl` | runs, no visible change in this test |
| hooke007 | `kBFDN_RT.glsl` | matches |
| hooke007 | `kCCD_RT.glsl` | runs, no visible change in this test |
| hooke007 | `kGrainFactory_RT.glsl` | runs, not verified |
| hooke007 | `kantiring_ms_RT.glsl` | never activates |
| hooke007 | `kgrain_ada_RT.glsl` | fails: desktop GLSL |
| iwalton3 | `Anime4K_Denoise_Bilateral_Mean.glsl` | matches |
| iwalton3 | `Anime4K_Denoise_Bilateral_Median.glsl` | matches |
| iwalton3 | `Anime4K_Denoise_Bilateral_Mode.glsl` | matches |
| iwalton3 | `noise_static_chroma.hook` | runs, not verified |
| iwalton3 | `noise_static_chroma_strong.hook` | runs, not verified |
| iwalton3 | `noise_static_luma.hook` | matches |
| iwalton3 | `noise_static_luma_strong.hook` | runs, not verified |

### Colour, effects

| Source | Shader | Result |
| --- | --- | --- |
| HaHaWTH | `apple-vfr.glsl` | black output |
| butterw | `CrossHatch.hook.glsl` | fails: desktop GLSL |
| butterw | `Ex_texture.hook.glsl` | fails: libplacebo reports errors too |
| butterw | `NoChroma.hook` | matches |
| butterw | `Sobel_Edge.hook.glsl` | fails: desktop GLSL |
| butterw | `Test_HW_Linear_Sampling.hook` | matches |
| butterw | `bDim-35.hook` | matches |
| butterw | `bLift.hook` | fails: desktop GLSL |
| butterw | `bSat.hook.glsl` | fails: desktop GLSL |
| butterw | `bShadows_next.hook` | matches |
| butterw | `bSide.hook.glsl` | fails: desktop GLSL |
| butterw | `blurGauss.hook.glsl` | fails: desktop GLSL |
| butterw | `blurGaussR.hook.glsl` | fails: desktop GLSL |
| butterw | `bw-4.hook.glsl` | fails: 3D texture |
| butterw | `bw.hook.glsl` | matches |
| butterw | `clut_id4.hook` | fails: 3D texture |
| butterw | `cs_wkgroups.hook.glsl` | fails: libplacebo reports errors too |
| butterw | `deContrast.glsl` | fails: desktop GLSL |
| butterw | `dots.hook.glsl` | fails: desktop GLSL |
| butterw | `gSmooth.hook.glsl` | matches |
| butterw | `grain.glsl` | fails: desktop GLSL |
| butterw | `grain_luma.glsl` | fails: desktop GLSL |
| butterw | `kodachrome-9.hook.glsl` | fails: 3D texture |
| butterw | `sCurve.hk.glsl` | fails: desktop GLSL |
| butterw | `sepia_paint-4.hook.glsl` | fails: 3D texture |
| butterw | `vibrance-15.hook` | fails: desktop GLSL |
| hooke007 | `Edge_NC_RT.glsl` | matches |
| hooke007 | `Edge_RT.glsl` | matches |
| hooke007 | `Krell_pinkgirl_RT.glsl` | fails: 3D texture |
| hooke007 | `color_temperature_RT.glsl` | matches |
| hooke007 | `colorlevel_expand.glsl` | fails: desktop GLSL |
| hooke007 | `eq_ColorBlindSim_RT.glsl` | off at default settings |
| hooke007 | `eq_HDRR_faux_RT.glsl` | runs, not verified |
| hooke007 | `eq_HDRR_kfaux_RT.glsl` | matches |
| hooke007 | `eq_clarity_RT.glsl` | fails: desktop GLSL |
| hooke007 | `eq_classic_RT.glsl` | runs, not verified |
| hooke007 | `eq_ntsc_RT.glsl` | matches |
| hooke007 | `eq_rgb_RT.glsl` | off at default settings |
| hooke007 | `eq_temperature_RT.glsl` | off at default settings |
| hooke007 | `eq_yiq_RT.glsl` | fails: WHEN leaves extra RPN values |
| hooke007 | `kVibrance_RT.glsl` | off at default settings |

### HDR toys (SDR input only)

| Source | Shader | Result |
| --- | --- | --- |
| hdr-toys | `gamut-mapping_bottosson.glsl` | matches |
| hdr-toys | `gamut-mapping_bt2407-annex1.glsl` | matches |
| hdr-toys | `gamut-mapping_bt2407-annex2-zcam.glsl` | matches |
| hdr-toys | `gamut-mapping_bt2407-annex2.glsl` | matches |
| hdr-toys | `gamut-mapping_bt2407-annex3.glsl` | matches |
| hdr-toys | `gamut-mapping_bt2407-annex4-zcam.glsl` | matches |
| hdr-toys | `gamut-mapping_bt2407-annex4.glsl` | matches |
| hdr-toys | `gamut-mapping_bt2407-annex5.glsl` | matches |
| hdr-toys | `gamut-mapping_bt2407-annex6.glsl` | matches |
| hdr-toys | `gamut-mapping_clip.glsl` | matches |
| hdr-toys | `gamut-mapping_false.glsl` | matches |
| hdr-toys | `gamut-mapping_flores.glsl` | fails: desktop GLSL |
| hdr-toys | `gamut-mapping_jedypod.glsl` | matches |
| hdr-toys | `gamut-mapping_xu.glsl` | matches |
| hdr-toys | `log_acescc.glsl` | matches |
| hdr-toys | `log_acescc_inv.glsl` | matches |
| hdr-toys | `log_acescct.glsl` | matches |
| hdr-toys | `log_acescct_inv.glsl` | matches |
| hdr-toys | `log_apple_log.glsl` | matches |
| hdr-toys | `log_apple_log_inv.glsl` | fails: desktop GLSL |
| hdr-toys | `log_arri_logc3.glsl` | matches |
| hdr-toys | `log_arri_logc3_inv.glsl` | matches |
| hdr-toys | `log_arri_logc4.glsl` | matches |
| hdr-toys | `log_arri_logc4_inv.glsl` | matches |
| hdr-toys | `log_blackmagic_filmgen5.glsl` | matches |
| hdr-toys | `log_blackmagic_filmgen5_inv.glsl` | matches |
| hdr-toys | `log_canon_clog2.glsl` | matches |
| hdr-toys | `log_canon_clog2_inv.glsl` | matches |
| hdr-toys | `log_canon_clog3.glsl` | matches |
| hdr-toys | `log_canon_clog3_inv.glsl` | matches |
| hdr-toys | `log_davinci_intermediate.glsl` | matches |
| hdr-toys | `log_davinci_intermediate_inv.glsl` | matches |
| hdr-toys | `log_dji_dlog.glsl` | matches |
| hdr-toys | `log_dji_dlog_inv.glsl` | matches |
| hdr-toys | `log_filmlight_tlog.glsl` | matches |
| hdr-toys | `log_filmlight_tlog_inv.glsl` | matches |
| hdr-toys | `log_fujifilm_flog.glsl` | matches |
| hdr-toys | `log_fujifilm_flog2.glsl` | matches |
| hdr-toys | `log_fujifilm_flog2_inv.glsl` | matches |
| hdr-toys | `log_fujifilm_flog_inv.glsl` | matches |
| hdr-toys | `log_gopro_protune.glsl` | matches |
| hdr-toys | `log_gopro_protune_inv.glsl` | matches |
| hdr-toys | `log_kodak_cineon.glsl` | matches |
| hdr-toys | `log_kodak_cineon_inv.glsl` | matches |
| hdr-toys | `log_leica_llog.glsl` | matches |
| hdr-toys | `log_leica_llog_inv.glsl` | matches |
| hdr-toys | `log_nikon_nlog.glsl` | matches |
| hdr-toys | `log_nikon_nlog_inv.glsl` | matches |
| hdr-toys | `log_panasonic_vlog.glsl` | matches |
| hdr-toys | `log_panasonic_vlog_inv.glsl` | matches |
| hdr-toys | `log_red_log3g10.glsl` | matches |
| hdr-toys | `log_red_log3g10_inv.glsl` | matches |
| hdr-toys | `log_sony_slog2.glsl` | matches |
| hdr-toys | `log_sony_slog2_inv.glsl` | matches |
| hdr-toys | `log_sony_slog3.glsl` | matches |
| hdr-toys | `log_sony_slog3_inv.glsl` | matches |
| hdr-toys | `tone-mapping_astra.glsl` | fails: buffer in a fragment pass |
| hdr-toys | `tone-mapping_bt2390.glsl` | fails: ENUM option names |
| hdr-toys | `tone-mapping_bt2446a.glsl` | matches |
| hdr-toys | `tone-mapping_bt2446b.glsl` | matches |
| hdr-toys | `tone-mapping_bt2446c.glsl` | fails: desktop GLSL |
| hdr-toys | `tone-mapping_false.glsl` | fails: ENUM option names |
| hdr-toys | `tone-mapping_linear.glsl` | matches |
| hdr-toys | `tone-mapping_reinhard.glsl` | matches |
| hdr-toys | `tone-mapping_st2094-10.glsl` | fails: buffer in a fragment pass |
| hdr-toys | `tone-mapping_st2094-40.glsl` | fails: buffer in a fragment pass |
| hdr-toys | `tone-mapping_st2094-50.glsl` | matches |
| hdr-toys | `tone-mapping_uwa005-1.glsl` | fails: buffer in a fragment pass |
| hdr-toys | `transfer-function_bt1886.glsl` | matches |
| hdr-toys | `transfer-function_bt1886_inv.glsl` | matches |
| hdr-toys | `transfer-function_bt709.glsl` | matches |
| hdr-toys | `transfer-function_bt709_inv.glsl` | matches |
| hdr-toys | `transfer-function_hlg.glsl` | matches |
| hdr-toys | `transfer-function_hlg_inv.glsl` | matches |
| hdr-toys | `transfer-function_pq.glsl` | matches |
| hdr-toys | `transfer-function_pq_inv.glsl` | matches |
| hdr-toys | `transfer-function_srgb.glsl` | matches |
| hdr-toys | `transfer-function_srgb_inv.glsl` | matches |
| hdr-toys | `utils_clip_alpha.glsl` | runs, no visible change in this test |
| hdr-toys | `utils_clip_black.glsl` | runs, no visible change in this test |
| hdr-toys | `utils_clip_both.glsl` | runs, no visible change in this test |
| hdr-toys | `utils_clip_white.glsl` | runs, no visible change in this test |
| hdr-toys | `utils_edge_detection.glsl` | fails: ENUM option names |
| hdr-toys | `utils_exposure.glsl` | off at default settings |
| hdr-toys | `utils_invert.glsl` | matches |
| hdr-toys | `utils_iptpqc2.glsl` | matches |
| hdr-toys | `utils_lut.glsl` | fails: 3D texture |
| hdr-toys | `utils_pts.glsl` | matches |
| hdr-toys | `utils_range.glsl` | matches |
| hdr-toys | `utils_range_inv.glsl` | matches |
| hdr-toys | `utils_transform.glsl` | fails: ENUM option names |

### CRT, pixel art

| Source | Shader | Result |
| --- | --- | --- |
| SeiferLK | `crt.glsl` | matches |
| hhirtz | `crt-aperture.glsl` | fails: desktop GLSL |
| hhirtz | `crt-gdv-mini-ultra-trinitron.glsl` | fails: desktop GLSL |
| hhirtz | `crt-gdv-mini.glsl` | fails: desktop GLSL |
| hhirtz | `crt-guest-advanced-ntsc.glsl` | fails: needs a companion file |
| hhirtz | `crt-hyllian.glsl` | fails: desktop GLSL |
| hhirtz | `crt-lottes.glsl` | fails: `linearize` redefined |
| hhirtz | `crt-royale-fb-intel.glsl` | fails: desktop GLSL |
| hhirtz | `crt-royale-kurozumi-intel.glsl` | fails: desktop GLSL |
| hhirtz | `crt-royale-kurozumi.glsl` | fails: desktop GLSL |
| hhirtz | `crt-royale-ntsc-composite-intel.glsl` | fails: desktop GLSL |
| hhirtz | `dot.glsl` | fails: desktop GLSL |
| hhirtz | `gba.glsl` | fails: `linearize` redefined |
| hhirtz | `gizmo-crt.glsl` | fails: desktop GLSL |
| hooke007 | `MMPX.glsl` | matches |
| hooke007 | `OmniScale_RT.glsl` | matches |
| hooke007 | `hqx_x2.glsl` | matches |
| hooke007 | `pixellate_RT.glsl` | matches |
| hooke007 | `superxbr.glsl` | runs, reference shifted |

### Geometry, stretch

| Source | Shader | Result |
| --- | --- | --- |
| NotMithical | `NLS-Next.glsl` | fails: desktop GLSL |
| bjin | `hyperview.hook` | fails: desktop GLSL |
| bjin | `lensfix-ewa.hook` | fails: libplacebo reports errors too |
| bjin | `lensfix.hook` | matches |
| hooke007 | `AMD_FidelityFX_Lens_RT.glsl` | fails: desktop GLSL |
| hooke007 | `ASCII_art.glsl` | runs, not verified |
| hooke007 | `NLS_RT.glsl` | fails: desktop GLSL |
| hooke007 | `mirror_RT.glsl` | matches |
| hooke007 | `rotate_RT.glsl` | off at default settings |
| sarahzrf | `nonlinear_stretch.glsl` | fails: desktop GLSL |
| tesu | `un360.glsl` | fails: desktop GLSL |

### Anti-aliasing

| Source | Shader | Result |
| --- | --- | --- |
| hooke007 | `AXAA.glsl` | matches |
| hooke007 | `DLAA_RT.glsl` | matches |
| hooke007 | `FAAA_RT.glsl` | fails: desktop GLSL |
| hooke007 | `Intel_CMAA2_lite.glsl` | fails: desktop GLSL |
| hooke007 | `SMAA_lite_RT.glsl` | fails: desktop GLSL |

### Deinterlace

| Source | Shader | Result |
| --- | --- | --- |
| hooke007 | `deint_swa.glsl` | fails: desktop GLSL |
| hooke007 | `deint_swa_RT.glsl` | fails: desktop GLSL |
| hooke007 | `deint_swa_luma.glsl` | fails: desktop GLSL |
