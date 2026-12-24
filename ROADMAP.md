# Media3 UserShader roadmap

Proposed priorities after 0.2.0. Version targets may change as device testing
reveals issues. See [CHANGELOG.md](CHANGELOG.md) for shipped features.

## P0 · 0.2.1 · Catch rendering regressions

1. **Reference images.** Pin the tested ArtCNN C4F16 and CuNNy 2x12 DS
   revisions. Generate libplacebo references for edges, gradients, checkerboards
   and natural frames. Include odd dimensions, 2× scaling and an inactive
   `WHEN` gate. Record the color conversion, crop and reference tool version.
   Check redistribution rights before committing any fixtures.
2. **Automated comparison.** Check output size, active passes and fallback
   status before comparing pixels. Save a difference image and report mean,
   maximum and edge errors. Establish tolerances separately for each fixture
   from repeated runs. Verify that the old input-size normalization fails.
3. **GLSL ES compatibility.** Cover guarded extension directives, reserved
   bindings, multiline comments, signed indexing and local constants. Replace
   spelling-dependent ArtCNN rewrites with scoped token handling only after
   the reference suite can detect changed output.
4. **Release checks.** Compare public Kotlin and JVM signatures with the
   previous release. Compile a consumer against the staged AAR, run an old
   client unchanged and check that the published POM and AAR resolve together.

Release gate: all mandatory fixtures pass on a physical Mali device and an
Adreno device. Report missing devices and skipped cases explicitly. Backport
critical fixes to 0.1.x only when a consumer still needs the old API.

## P1 · 0.3.0 · Explain and measure playback costs

- **Shader Lab.** Show active passes, actual output size, estimated graph MiB,
  timing availability, sample count and fallback reason. Support opening a
  local shader with an explicit trust prompt and a quick way to disable it.
- **Profiling.** Add per-pass timings as an optional mode. Report dropped,
  delayed and disjoint samples separately. Avoid nested GPU queries and
  blocking reads during playback. Keep diagnostics off by default.
- **Sustained tests.** Compare passthrough, blur, sharpening and CNN upscaling
  with actual clips at 720p, 1080p and 4K. Record input and output dimensions,
  frame rate, p50/p95, dropped frames, thermal state and memory over ten minutes.
  Keep offscreen results separate. Verify the expected passes ran.
- **Lifecycle.** Exercise seek, pause, surface replacement, backgrounding,
  resolution changes and repeated graph swaps. Track GL objects through
  teardown and verify resources return to baseline.

Release gate: reproducible results on two GPU families, a downloadable report
and a regression test for each confirmed resource leak.

## P2 · 0.4.0 · Optimize measured bottlenecks

- Measure cold compile time, first frame and repeated preset switches before
  introducing a bounded program cache. Isolate entries by GL context, source
  and capabilities. Invalidate on context loss and release on eviction.
- Prototype opt-in quality tiers selected by the host app. Test a smaller
  chain before passthrough when a plan exceeds its budget. Require sustained
  pressure to switch down and a recovery window before switching back.
- Evaluate narrower intermediate formats only where reference comparisons
  demonstrate acceptable precision. Report memory savings and timing changes.

Release gate: keep optimizations that improve a measured workload without
exceeding the fixture tolerances. Preserve deterministic behavior by default.

## Before 1.0

Document the supported shader subset, color and alpha behavior, threading,
ownership, error handling and migration policy. Validate Media3 upgrades in a
consumer project. Decide HDR and wide-gamut support only after obtaining
reference media and suitable displays. Publish a compatibility matrix and
a deprecation schedule before removing any legacy entry point.
