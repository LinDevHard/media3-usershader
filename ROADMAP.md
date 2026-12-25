# Media3 UserShader roadmap

Proposed priorities after 0.2.0. Version targets may change as device testing
reveals issues. See [CHANGELOG.md](CHANGELOG.md) for shipped features.

Priorities draw on two sets of measurements from December 2026:

- the [shader compatibility survey](docs/shader-compatibility.md): 467 files on Mali-G715,
  of which 249 match libplacebo and 118 fail;
- the [Sakuro upscaling benchmark](https://github.com/LinDevHard/sakuro/blob/3d24010f3ba9eea7b7c053d28a996309f9010f12/docs/research/shader-upscaling.md):
  quality and cost on Mali-G715 and Adreno 730.

## P0 · 0.2.1 · Catch rendering regressions

1. **Reference images.** Pin the tested ArtCNN C4F16, CuNNy 2x12 DS and
   CuNNy fast DS revisions. Generate libplacebo references for edges,
   gradients, checkerboards and natural frames. Include odd dimensions, 2×
   scaling and an inactive `WHEN` gate. Record the color conversion, crop and reference tool version.
   Check redistribution rights before committing any fixtures.
2. **Automated comparison.** Check output size, active passes and fallback
   status before comparing pixels. Save a difference image and report mean,
   maximum and edge errors. Establish tolerances separately for each fixture
   from repeated runs. Verify that the old input-size normalization fails.
   Add a 4:2:0 reference for chroma shaders and an unshifted one for
   `//!OFFSET` doublers, which the survey could not confirm. Add the survey
   runner to `tools/`: it was a one-off script and is not in the repository.
3. **GLSL ES compatibility.** Cover guarded extension directives, reserved
   bindings, multiline comments, signed indexing and local constants. Replace
   spelling-dependent ArtCNN rewrites with scoped token handling only after
   the reference suite can detect changed output.
4. **Broken output on Adreno.** CuNNy fast DS draws noise there without an
   error, and so does ArtCNN C4F32 with `mediump`. Both render correctly with
   direct texture reads instead of `shared` memory. Find the cause.
5. **`//!OFFSET` filter.** Replace the bilinear correction in the present pass,
   which blurs RAVU r3. Keep the change if RAVU r3 scores at least as high as
   RAVU Lite.
6. **Import check.** `UserShaderValidator` accepts 98 of the 118 failing files
   because it never compiles them. Offer a check that compiles on the device
   and returns the driver's message.
7. **Small format gaps.** Emit `//!TYPE ENUM` option names as constants, let a
   shader define its own `linearize`, load initial `//!BUFFER` data and accept
   the `//!WHEN` expressions libplacebo accepts.
8. **Release checks.** Compare public Kotlin and JVM signatures with the
   previous release. Compile a consumer against the staged AAR, run an old
   client unchanged and check that the published POM and AAR resolve together.

Release gate: all mandatory fixtures pass on a physical Mali device and an
Adreno device. Report missing devices and skipped cases explicitly. Backport
critical fixes to 0.1.x only when a consumer still needs the old API.

## P1 · 0.3.0 · Explain and measure playback costs

- **Shader Lab.** Show active passes, actual output size, estimated graph MiB,
  timing availability, sample count and fallback reason. Support opening a
  local shader with an explicit trust prompt and a quick way to disable it.
- **Profiling.** Time the graph with fences first: on Adreno the current timer
  leaves out compute passes and reported 0.51 ms for a 213 ms chain. Document
  this in the README. Then add per-pass timings as an optional mode. Report
  dropped, delayed and disjoint samples separately. Avoid nested GPU queries
  and blocking reads during playback. Keep diagnostics off by default.
- **Sustained tests.** Compare passthrough, blur, sharpening and CNN upscaling
  with actual clips at 720p, 1080p and 4K. Record input and output dimensions,
  frame rate, p50/p95, dropped frames, thermal state and memory over ten minutes.
  Keep offscreen results separate. Verify the expected passes ran.
- **Opt-in `mediump` compute.** It made ArtCNN C4F16 1.9 times faster on Mali and
  5.2 times on Adreno. Keep it off by default: FSR 1 loses quality, and the
  fastest variant depends on the GPU. The same mode can supply `float16_t` to
  the 4 surveyed files that require it.
- **Heavy shaders.** ArtCNN C4F32 at 720p reset the GPU context on Adreno. Detect
  context loss, report it and let the host app recover playback.
- **Desktop GLSL prototype.** GLSL ES rejects 72 surveyed files, including SGSR,
  NVScaler and nlmeans. Enabling GLES extensions fixed only 6 on the Pixel.
  Try glslang with SPIRV-Cross, and record how many files then match
  libplacebo, the added binary size and the translation time. Ship it only if
  those costs are acceptable.
- **Compute target memory.** Reuse compute targets when a pass is known to write
  every pixel. Today each keeps its own; ArtCNN C4F16 needs 241 MiB at 720p.
- **Lifecycle.** Exercise seek, pause, surface replacement, backgrounding,
  resolution changes and repeated graph swaps. Track GL objects through
  teardown and verify resources return to baseline.

Release gate: reproducible results on two GPU families, a downloadable report
and a regression test for each confirmed resource leak.

## P2 · 0.4.0 · Optimize bottlenecks and widen compatibility

- Measure cold compile time, first frame and repeated preset switches before
  introducing a bounded program cache. Isolate entries by GL context, source
  and capabilities. Invalidate on context loss and release on eviction.
- Run post-scale hooks at the target size. This needs a scaler between
  `PREKERNEL` and `POSTKERNEL`. Without it SSimDownscaler never activates, and
  SSimSuperRes and output-size CRT shaders run at the source size.
- Support 3D `//!TEXTURE` data, used by colour LUTs (6 surveyed files).
- Allow `//!BUFFER` in fragment passes where the GPU reports support (5 files), and
  store `r16f` images as `r32f` (4 files).
- Prototype merging passes that work on single pixels. CNN passes read
  neighbouring pixels and cannot be merged this way.
- Prototype opt-in quality tiers selected by the host app. Test a smaller
  chain before passthrough when a plan exceeds its budget. Require sustained
  pressure to switch down and a recovery window before switching back.
- Evaluate narrower intermediate formats only where reference comparisons
  demonstrate acceptable precision. Report memory savings and timing changes.

Release gate: rerun the compatibility survey with no new failures. Keep
optimizations that improve a measured workload without exceeding the fixture
tolerances. Preserve deterministic behavior by default.

## Later, if measurements justify it

- **Memory barriers.** Narrow them only if profiling shows a cost.
- **Vulkan backend.** It would allow 8-bit `dp4a` shaders such as the CuNNy `-Q`
  builds (16 surveyed files). This is a separate, large project.

## Before 1.0

Document the supported shader subset, color and alpha behavior, threading,
ownership, error handling and migration policy. Validate Media3 upgrades in a
consumer project. Decide HDR and wide-gamut support only after obtaining
reference media and suitable displays. Repeat the compatibility
survey on Adreno, then publish the matrix and a deprecation schedule before removing any legacy entry point.
