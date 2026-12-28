# Media3 UserShader roadmap

Proposed priorities after 0.4.0. Version targets may change as device testing
reveals issues. See [CHANGELOG.md](CHANGELOG.md) for shipped features.

`[x]` is done and in `main`, though not necessarily released. `[ ]` is still open.
Partly finished work is split into separate lines.

Priorities draw on two sets of measurements from December 2026:

- the [shader compatibility survey](docs/shader-compatibility.md): 467 files on Mali-G715,
  of which 327 match libplacebo and 102 fail (249 and 118 in 0.2.0);
- the [Sakuro upscaling benchmark](https://github.com/LinDevHard/sakuro/blob/3d24010f3ba9eea7b7c053d28a996309f9010f12/docs/research/shader-upscaling.md):
  quality and cost on Mali-G715 and Adreno 730.

## P0 · 0.3.0 · Catch rendering regressions

**Reference images**

- [x] Generate libplacebo references for ten shaders, including CuNNy fast DS, with 2× scaling,
  chroma and `//!OFFSET` cases.
- [x] Add references for ArtCNN C4F16 and CuNNy 2x12 DS at pinned revisions.
- [x] Add checkerboards, odd dimensions, a frame of the demo clip and an inactive `WHEN` gate.
- [x] Record the reference tool versions and the licenses of the added shaders.
- [x] Add a live-action frame: a street from *Tears of Steel* (CC BY 3.0), for eleven shaders. It showed
  that `fwidth` in adaptive-sharpen depends on the GPU.

**Automated comparison**

- [x] Check output size and fallback status before comparing pixels. Report mean, maximum and
  edge errors, with separate tolerances for each shader.
- [x] Test on a device that compute positions follow the output size, not the input size.
- [x] Check which passes ran, and save a difference image when a comparison fails.
- [x] Compare the picture before and after [each optimization](docs/development.md#pictures-before-and-after-optimizations)
  on every reference case. Passes on Mali-G715.
- [ ] Run that comparison on Adreno 730.
- [x] Add the survey runner to [tools/shader-survey](tools/shader-survey/README.md).
- [x] Rerun the surveyed chroma and `//!OFFSET` files with the 4:2:0 and unshifted references.

**GLSL ES compatibility**

- [x] Cover reserved bindings, multiline comments, signed indexing and local constants.
- [x] Support 3D textures, `ENUM` names, `linearize` guards, initial buffer data and `==`.
- [x] Compile a shader with the device's driver before import (`checkOnDevice`).
- [x] Accept extension directives inside `#if` blocks.
- [x] Replace spelling-dependent ArtCNN rewrites with scoped token handling. It also made eight other
  surveyed files compile.

**Broken output on Adreno**

- [x] Fix CuNNy noise: the driver lost `barrier()` synchronization after an early loop exit.
- [x] Fix KrigBilateral, which did not compile.
- [x] Fix `gather_*` builds of RAVU and NNEDI3: up to 1.1 % of pixels were wrong at sharp edges. They
  gather exactly between texels, where the GPU may round either way.
- [x] Fix ArtCNN C4F32, which drew noise with and without `mediump`. The cause is not the one in
  CuNNy: the driver breaks heavy passes with more than 24 KB of `shared` arrays.

- [x] Fix AMD FSR 1, which lowered the precision of its texture positions. The runtime now keeps `highp`
  as the default. It costs FSR 1 17 % of its speed on Adreno and nothing on Mali.

**`//!OFFSET` filter**

- [x] Replace the bilinear correction in the present pass, which blurred RAVU r3, with a bicubic one.
  RAVU r3 still scores below RAVU Lite, but so does an ideal shift, so the rest of the gap is not
  ours. VMAF-NEG on Mali, 20 frames per column:

  | Output step | 540p clean | 540p CRF 27 | 720p CRF 27 |
  | --- | ---: | ---: | ---: |
  | RAVU r3, bilinear (before) | 81.4 | 71.1 | 77.1 |
  | RAVU r3, bicubic (now) | 88.7 | 77.4 | 81.8 |
  | RAVU r3, ideal shift (FFT, offline) | 87.9 | 76.4 | 80.9 |
  | RAVU Lite r3, no shift | 89.9 | 79.9 | 84.0 |

**Release checks**

[tools/release-check](tools/release-check/README.md) does all three. CI runs it without a device.

- [x] Compare public Kotlin and JVM signatures of every published artifact with the previous release.
- [x] Compile a consumer against the staged AAR and run an old client unchanged.
- [x] Check that the published POM and AAR resolve together.

Release gate: all mandatory fixtures pass on a physical Mali device and an
Adreno device. Report missing devices and skipped cases explicitly. Backport
critical fixes to 0.1.x only when a consumer still needs the old API.

## P1 · 0.4.0 · Explain and measure playback costs

- [x] **Shader Lab.** Show active passes, actual output size, estimated graph MiB,
  timing availability, sample count and fallback reason. Support opening a
  local shader with an explicit trust prompt and a quick way to disable it.
- [x] **Graph timing.** Time the whole graph with fences, compute included. Checked on
  Mali-G715 and Adreno 730.
- [x] **Per-pass timings.** An optional mode that times one pass per frame, without nested
  GPU queries or blocking reads. Off by default.
- [x] **Lost samples.** Report dropped, delayed and disjoint samples separately.
- [x] **Frame diagnostics.** Expose GL thread CPU and wall time, compute call durations,
  fence queue latency, estimated idle gaps, GPU trends, traffic estimates and frame budget
  alerts. Add Perfetto markers and Shader Lab reporting.
- [x] **Frames up to the screen.** The playback test counts source, submitted, drawn, released and
  shown frames, tells intentional skips from drops, checks the surface and display, and uses every GPU
  sample once. See [how](tools/sustained-playback/README.md).
- [x] **Direct output.** Skip the copy for eligible SDR fragment graphs. Compare Anime4K
  1080p to 4K on both GPUs in [short playback runs](docs/direct-output.md).
- [x] **Adreno image differences.** The copy was wrong, not direct output: its filtered read mixed in
  neighbouring pixels on Adreno 730. It now fetches exact pixels, and both paths agree within 0.002.
- [x] **Direct output over time on Adreno.** Ten minutes per mode at a steady 24 fps, with 13 % less GPU
  time than the copy. See [the results](docs/direct-output.md#ten-minutes-on-adreno).
- [x] **Slow convolutions on Adreno.** Smaller workgroups make ArtCNN C4F16 about 5 times faster on
  Adreno 730: 83 ms a frame at 720p instead of about 410. Mali keeps the size in the shader.
- [x] **Sustained tests.** Ten minutes each of passthrough, blur, sharpening and CNN upscaling at 720p,
  1080p and 4K, plus five heavier upscalers, on Adreno 730. See [the results](docs/sustained-playback.md).
- [x] **Batches of images.** `UserShaderImageProcessor` reuses its textures and buffers, and
  `processAll` works on the next image while the GPU finishes the last one.
- [x] **Opt-in `mediump` compute.** [`computePrecision`](docs/compute-precision.md) lowers only the convolutions of
  compute passes. It is off by default, because the fastest variant depends on the GPU. The 4 surveyed
  files that need `float16_t` run with the translator.
- [x] **Heavy shaders.** ArtCNN C4F32 at 720p no longer resets the GPU on Adreno. A
  context loss is detected and reported, and the host app can recover with a new player.
- [x] **Desktop GLSL prototype.** glslang with SPIRV-Cross makes 70 of 72 rejected files
  run on Mali, and 56 of them match libplacebo. It costs 0.93 MB compressed per ABI and
  usually a few milliseconds per file. See the
  [results](docs/shader-compatibility.md#translating-desktop-glsl).
- [x] **Desktop GLSL translator.** A separate optional artifact, `media3-usershader-translator`,
  so the core library stays free of native code. It translates only what the driver rejects.
- [x] **Translator on Adreno.** On Adreno 730 it runs the same 70 of 72 files as on Mali. The
  workaround for large `shared` arrays now also covers `f16vec4`, which ESPCN needs.
- [x] **Compute target memory.** Reuse compute targets when the source proves that a pass
  writes every pixel. At 720p the targets of ArtCNN C4F16 take 93 MiB instead of 240.
- [x] **Lifecycle.** Exercise seek, pause, surface replacement, backgrounding,
  resolution changes and repeated graph swaps. Track GL objects through
  teardown and verify resources return to baseline.

Release gate: reproducible results on two GPU families
and a regression test for each confirmed resource leak.

## P2 · 0.5.0 · Optimize bottlenecks and widen compatibility

- [x] Compare [output buffer capacities](docs/output-buffering.md) and add a host selector for the next program.
- [x] Test [adaptive pacing and mixed precision](docs/frame-pacing.md) on Mali-G715 and Adreno 730. Both reached about 12 releases/s with ArtCNN at half cadence.
- [x] Explain the missing release callbacks at strides above two. The app had [lost its surface](docs/frame-pacing.md#lost-callbacks-were-a-lost-surface); strides 3 and 4 release every frame.
- [ ] Repeat adaptive pacing with long thermal runs, seeks and playback speed changes.
- [x] Limit [reduced precision](docs/compute-precision.md) to the convolutions of compute passes and check coordinates and conditions in SPIR-V.
- [x] Compare registers, spilling and cycles of each precision with [Arm's Mali Offline Compiler](tools/shader-precision/README.md).
- [x] Try to reduce the register pressure of ArtCNN. Splitting its large passes by result cut the spilling, but took 28 % longer on
  Mali-G715 and 68 % longer on Adreno 730. [Rejected](docs/compute-precision.md#splitting-artcnn-by-result-rejected).
- [ ] Compare mixed precision on full-resolution video frames with fine lines, gradients and motion before recommending it per shader.
- [x] Measure cold and repeated starts, prepare shaders faster and add an opt-in
  `ShaderProgramCache` on disk, bounded in size and separate for every driver.
  [Results on both GPUs](docs/startup.md).
- [ ] Shorten the very first start. ArtCNN C4F16 needs 1.6 s on Mali-G715 and 2.8 s on
  Adreno 730, nearly all of it in the driver. Try compiling before playback or in parallel.
- [x] Run post-scale hooks at the target size, with a selectable
  [scaler](docs/video.md#output-scaling-040) between `PREKERNEL` and `POSTKERNEL`.
- [ ] Allow `//!BUFFER` in fragment passes where the GPU reports support (5 files), and
  store `r16f` images as `r32f` (4 files).
- [x] Merge neighbouring fragment passes, opt-in with `diagnostics.passMergingEnabled`.
  [Results on both GPUs](docs/pass-merging.md). Compute passes stay separate: none of the
  76 surveyed files with several of them has a pair that works on single pixels.
- [ ] Turn pass merging on by default. First explain why ten surveyed shaders differ by more
  than 0.002 on Adreno 730.
- [x] Store the four luma pixels of a CuNNy or RAVU-Lite invocation in one texel, and read luma without
  filtering when the planes are merged. [Results on both GPUs](docs/luma-packing.md).
  ArtCNN C4F16 could skip its last pass the same way, but gains only about 1 %.
- [x] Choose among shaders by measuring them, within a frame time and memory budget, and switch
  down under sustained pressure: [`AdaptiveShaderEffect`](docs/adaptive.md).
- [x] Switch back to the heavier shader after a recovery window, without going back and forth, opt-in with
  [`qualityRecoveryEnabled`](docs/adaptive.md#returning-to-the-heavier-shader).
- [x] Collect sustained GPU times during playback next to the cold measurement:
  [`AdaptiveShaderEffect.profiles`](docs/adaptive.md#what-playback-adds-to-a-profile).
- [x] Measure on four pictures instead of a flat colour, so that shaders with branches are not
  [underestimated](docs/adaptive.md#why-one-colour-is-not-enough).
- [x] React to frames that the player loses, to the playback speed and to the frame rate, in an optional
  [ExoPlayer artifact](docs/adaptive.md#feedback-from-exoplayer).
- [ ] Repeat the comparison of measured pictures and the ExoPlayer feedback on Adreno 730.
- [ ] Use the sustained times in the choice. They cannot simply replace the cold ones: without any heat the median was
  up to 3.4 times as long on Adreno 730, probably because the GPU lowers its clock when there is time left.
- [ ] Tune the recovery window and the required headroom on devices that are really hot, before it can become the default.
- [ ] Check `AdaptiveShaderEffect` in long runs that really heat the device. So far the load was simulated.
- [x] Store one or two channels in `R16F` and `RG16F` targets where the source proves that a fragment pass needs
  no more. The picture is identical. [Results on both GPUs](docs/narrow-targets.md).
- [ ] Evaluate 8-bit intermediate formats only where reference comparisons demonstrate acceptable precision.
  Feature maps of neural networks are out: they hold negative values and values above one.

Moved from 0.4.0:

- [ ] **GPU clock on Adreno.** `adb` cannot read it on the test tablet. Try another device or a
  Qualcomm profiler.
- [ ] **Direct output over time on Mali.** Repeat the paired runs for ten minutes per mode.
  Check p95, frame losses, graphics memory and temperature.
- [ ] **ArtCNN C4F32 on Adreno.** Smaller workgroups make it slower. In C4F16, a pass that writes one
  result of four took 3 ms instead of 82, so splitting heavy passes by result may help here.
- [ ] **Sustained tests on Mali.** Repeat the same runs on Mali-G715.
- [ ] **8K output on Adreno.** Anime4K x2 S from 4K loses 8 % of the frames although its GPU time
  fits. Find out why.
- [ ] **Downloadable report.** Save what Shader Lab shows on the screen to a file.

Release gate: rerun the compatibility survey with no new failures. Keep
optimizations that improve a measured workload without exceeding the fixture
tolerances. Preserve deterministic behavior by default.

## Later, if measurements justify it

- [ ] **Memory barriers.** Narrow them only if profiling shows a cost.
- [ ] **Vulkan backend.** It would allow 8-bit `dp4a` shaders such as the CuNNy `-Q`
  builds (16 surveyed files). This is a separate, large project.

## Before 1.0

- [ ] Document the supported shader subset, color and alpha behavior, threading,
  ownership, error handling and migration policy.
- [ ] Validate Media3 upgrades in a consumer project.
- [ ] Decide HDR and wide-gamut support, after obtaining reference media and suitable displays.
- [x] Repeat the full compatibility survey on Adreno and publish the
  [matrix](docs/shader-compatibility.md).
- [ ] Publish a deprecation schedule before removing any legacy entry point.
