# Changelog

## 0.5.0

**Before you update, read the [migration guide](docs/migration.md#from-041-to-050).** Public enums have new values, so a `when` without `else` over `SelectionReason` or `ShaderOptimization` no longer compiles, and `ShaderSelection.candidates` can have several entries for one candidate.

- Add the optional artifact `media3-usershader-exoplayer`. `ExoPlayerFeedback` tells `AdaptiveShaderEffect` about dropped frames, the playback speed and the frame rate of the video. A lighter shader now also takes over when the player keeps losing frames although the GPU time fits or cannot be measured. [What it does](docs/adaptive.md#feedback-from-exoplayer).
- `AdaptiveShaderEffect.targetFps` can change during playback, and `reportDroppedFrames` takes lost frames from any player. `SelectionReason` has the new values `RECOVERED`, `FRAMES_DROPPED` and `RATE_CHANGED`, and `ShaderOptimization` has `NARROW_TARGETS`.
- `AdaptiveShaderEffect` measures each shader on four pictures instead of one flat colour, and the slowest counts. Shaders that skip flat areas looked much faster than they are. Saved times are measured again. GPU and wall times are never mixed, also when the slowest picture is measured a second time. [Comparison with real frames](docs/adaptive.md#why-one-colour-is-not-enough).
- Add `diagnostics.snapshot()`, which returns all results of the running graph as one immutable object and never mixes two graphs. [Example](docs/performance.md#what-was-really-optimized-040).
- Add `ShaderConfig`, one immutable object with the settings of `UserShaderGlEffect`, `UserShaderImageProcessor` and `AdaptiveShaderEffect`. The existing constructors and properties still work. `UserShaderImageProcessor` can now lower the compute precision. [Example](docs/configuration.md#shaderconfig-050).
- Add `ShaderDocument.withParameters`, which sets the parameters of one file of a chain and rejects unknown names, and `ShaderDocument.merge(first, second, …)`. The list of maps for `merge` still works. [Example](docs/shader-chains.md).
- Add `ShaderParam.optionNames`, the option names of an `ENUM` parameter.
- `AdaptiveShaderEffect` also takes a fractional `targetFps`, such as 23.976.
- Add `AdaptiveShaderEffect.profiles`. Playback now collects the GPU times of the running shader after the first 30 seconds: p50 and p95, the number of frames, the thermal status, successful sessions and the time of the last update. The choice of a shader does not use them yet. [What is kept](docs/adaptive.md#what-playback-adds-to-a-profile).
- Add experimental `AdaptiveShaderEffect.qualityRecoveryEnabled`, off by default. After a step down it returns to the heavier shader once there has been room to spare for 90 seconds, waits longer after each return that fails, and gives up after three. [Conditions](docs/adaptive.md#returning-to-the-heavier-shader).
- Store only the channels that a shader uses in the targets of its fragment passes: `R16F` or `RG16F` instead of `RGBA16F`, where the source proves that nothing reads the rest. From 1080p to 4K, FSRCNNX x2 8-0-4-1 plans 117 MiB instead of 162 and `ravu-lite-r4` 38 instead of 99. Light shaders take 5 to 25 % less time, heavy ones about the same. The picture stays the same. It is on by default, and `diagnostics.narrowTargetsEnabled = false` turns it off. `diagnostics.narrowTargetCount` tells how many textures are narrow. [Measurements](docs/narrow-targets.md).
- Add `allowedPrecisions` to `ShaderCandidate`. `AdaptiveShaderEffect` measures the shader in each `ComputePrecision` you allow, in your order, before it moves on to the next shader. Precisions that change nothing for a shader are not measured. `ShaderSelection.computePrecision` and `CandidateReport.computePrecision` tell which one an entry is about. [How it chooses](docs/adaptive.md#several-precisions-of-one-shader).
- `ShaderCandidate`, `UserShaderGlEffect` and `UserShaderImageProcessor` copy `paramValues`. A map changed after the call could give a shader the saved times of other parameters, or change a graph when it was built again.

## 0.4.1

- `AdaptiveShaderEffect` plans the graph of each candidate again when the video size changes. A shader whose `//!WHEN` turned it off at the new size stayed selected and showed the original frames, although a later candidate would run. Its report is now `INACTIVE`, memory is planned instead of scaled with the pixels, and an earlier time counts only if the same passes run at both sizes.

## 0.4.0

- Add `scaler` to `UserShaderGlEffect` and `UserShaderImageProcessor`, off by default. It resizes the frame to `targetSize` between the `PREKERNEL` and `POSTKERNEL` hooks, as mpv does, so SSimDownscaler, `kSSIM_dscale_md`, `kSSIM_upscale_ms` and `kantiring_ms` run, and SSimSuperRes works at the target size. Choose `ShaderScaler.Bilinear`, `Bicubic`, `Lanczos`, `Sgsr` or `Custom` with your own GLSL.
- `UserShaderValidator.checkOnDevice` also compiles the passes that run only after a scaler.
- Add `AdaptiveShaderEffect`, which measures a list of shaders on the device and runs the first that fits the frame time and a memory limit. It remembers the results and moves on to a lighter shader when the GPU stays too slow or the device too hot. [How it chooses](docs/adaptive.md).
- Add `diagnostics.lumaPackingActive`, `mergedPassCount` and `effectiveComputePrecision`, which tell what the running graph uses, and `optimizationRefusals`, which tells why a requested optimization was left out.
- Keep the four luma pixels that CuNNy and RAVU-Lite compute together in one texel. At 1080p this plans 47 MiB less, with the same picture. CuNNy takes 3 to 6 % less time on Mali-G715 and Adreno 730, RAVU-Lite r3 takes 38 % less on Mali and 20 % less on Adreno. It is on by default, and `diagnostics.lumaPackingEnabled = false` turns it off. [Measurements](docs/luma-packing.md).
- Read luma without filtering when the planes are merged. Adreno 730 is now closer to libplacebo for shaders that change luma. The picture on Mali-G715 stays the same.
- Add `diagnostics.frameCounts`: frames received, skipped by pacing on purpose and drawn. A repeated clip or a seek does not reset it.
- Time every frame with fences while the GPU is up to eight samples behind, before four. ArtCNN at full rate lost a third of its samples or more.
- Add `ShaderProgramCache`, off by default, which keeps compiled programs on disk. A graph that ran before the app restarted is ready 4 to 40 times sooner on Adreno 730, for example ArtCNN C4F16 in 0.05 to 0.07 s instead of 0.8 to 2.2, and 1.3 to 4 times sooner on Mali-G715. `diagnostics.programCacheHits` and `programCacheMisses` count its programs. [Measurements](docs/startup.md).
- Prepare shaders faster. On Adreno 730 this takes 65 ms instead of 174 for FSRCNNX x2 8-0-4-1 with merged passes. The generated GLSL is the same.
- Add `diagnostics.passMergingEnabled`, off by default. It draws neighbouring fragment passes at once where their source allows it. FSRCNNX x2 8-0-4-1 at 1080p runs 9 draws instead of 17 and takes 19 % less time on Mali-G715 and 28 % less on Adreno 730. [Measurements and picture differences](docs/pass-merging.md).
- Add opt-in fixed and adaptive playback pacing, stride and skip counters, and a timestamp matching tool for Media3 release callbacks.
- Add experimental `computePrecision`. It lowers only the convolutions of compute passes and never coordinates, indices, conditions or colour conversions. On Mali-G715, `MIXED` halves the time of ArtCNN C4F16. See the [timing and RGB error measurements](docs/compute-precision.md) before enabling it.
- Allow one to three output textures and select capacity for the next program from [measured playback trials](docs/output-buffering.md). The default remains one.
- Add the optional artifact `media3-usershader-translator`. It translates passes that the GPU driver rejects from desktop GLSL to GLSL ES, so SGSR, NVScaler, nlmeans, CfL Prediction and crt-royale run. Adding the dependency is enough. On Adreno 730 the same 70 of 72 rejected files run.
- Add `ShaderTranslator`, the interface that the library looks up for this.
- Submit every compute pass to the GPU separately. Adreno 730 resets the GPU when one submission takes about 2 s, so ArtCNN C4F32 at 720p lost its context. It now finishes, at 3 s a frame.
- Run ArtCNN C4F16 about 5 times faster on Adreno 730, with the same picture: 83 ms a frame from 720p to 1440p instead of about 410. Passes with large workgroups get smaller ones there when the source shows that the result does not depend on the size.
- Add `diagnostics.passProfilingEnabled` and `passTimings`, which give the GPU time of every pass.
- Add `UserShaderImageProcessor.processAll`, which prepares the next image while the GPU works on the last one.
- Reuse the textures, framebuffer and read-back buffer of `UserShaderImageProcessor` for images of the same size.
- Let the last pass of an SDR video graph write straight into the Media3 frame instead of copying it there. This saves a full-frame copy and usually the largest target: Anime4K x2 S from 1080p to 4K plans 31 MiB instead of 94. Graphs that end in a compute pass or use `//!OFFSET`, HDR, comparison and images still copy. `diagnostics.directRenderingEnabled` turns it off and `directRenderingActive` reports it. The picture is the same within 0.002 per channel on [both GPUs](docs/direct-output.md).
- Add `diagnostics.framePipeline`, `hostTimings` and `traffic`, which show where frame time and memory traffic go, and `tracingEnabled` for Perfetto.
- Add `diagnostics.timingSamples`, which counts completed, delayed, dropped and disjoint timing samples separately.
- Shader Lab shows the running graph and its costs, opens your own shader file after asking for consent, and has a switch that turns the shader off.
- Reuse the targets of compute passes whose source proves that they write every pixel. At 720p the targets of ArtCNN C4F16 take 93 MiB instead of 240, and those of CuNNy 4x32 DS 177 instead of 346. Other compute passes keep their own target.
- Copy the finished frame pixel by pixel instead of through a filter, which mixed in neighbouring pixels on Adreno 730. Its pictures are now closer to libplacebo, by up to 2 steps of 255.
- Report a GPU reset as `GpuContextLostException`. Before, `UserShaderImageProcessor` returned an empty picture, and on Adreno the app process could be killed.
- Add device tests for seeking, surface replacement, backgrounding, resolution changes, repeated graph swaps and GPU object leaks.

## 0.3.0

- Support 3D `//!TEXTURE` data as `sampler3D`, used by colour LUT shaders. Three `//!SIZE` values always declare a volume, including `n n 1`. 3D `STORAGE` images are still rejected.
- Give `//!TYPE ENUM` option names their index in GLSL and in size and `//!WHEN` expressions. `ShaderParam.minimum` and `maximum` now cover the option range.
- Expose `linearize` and `delinearize` as macros so that shaders with their own `#ifndef linearize` fallback compile.
- Load initial `//!BUFFER` data. Data that is not hexadecimal or has the wrong length is now an error, as in libplacebo.
- Accept `==` in expressions as `=`.
- Add `UserShaderValidator.checkOnDevice`, which compiles an imported shader with the device's driver and reports its error.
- Time the graph with fences on Android 13 and later, so `gpuTimeNs` covers compute passes on every GPU. It is now elapsed time and reads higher for short graphs. `gpuTimingMethod` names the method in use.
- Fix noise from CuNNy on Adreno. Its driver loses `barrier()` synchronization after a loop that some invocations leave early.
- Fix KrigBilateral on Adreno, whose preprocessor rejects macro names as macro arguments and some comments inside `#define`.
- Fix noise from ArtCNN C4F32 on Adreno 730. Its driver breaks heavy compute passes with more than 24 KB of `shared` arrays. On Adreno, larger `vec4` arrays are now stored in half precision.
- Fix wrong pixels at sharp edges from `gather_*` builds of RAVU and NNEDI3 on Adreno. They gather exactly between texels, so the runtime now moves every `textureGather*` position by 1/64 texel.
- Ignore requests for a lower default precision, such as `precision mediump float`. AMD FSR 1 lowered its texture positions this way and drew a wrong picture on Adreno. It now takes 17 % longer there.
- Undo `//!OFFSET` with a bicubic filter instead of a bilinear one, which blurred RAVU, NNEDI3 and similar shaders.
- Accept local `const` values that are known only at run time, and invocation ids mixed with signed numbers. This replaces the ArtCNN-specific rewrite and makes eight more surveyed shaders compile, including FSR 1 and DPID.
- Accept leading `#extension` directives inside `#if` blocks.
- Compare ArtCNN C4F16, CuNNy 2x12 DS, CuNNy fast DS, KrigBilateral, FastBilateral, RAVU r3 and NNEDI3 with libplacebo in the device tests, and add a live-action frame.

## 0.2.0

- Emit leading GLSL extension directives before declarations. Normalize compute `*_pos` by the current pass output dimensions while keeping `*_pt` in input texels.
- Adapt ArtCNN tiled compute indexing to GLSL ES and escape reserved sampler names used by CuNNy.
- Add asynchronous GPU timings, a configurable graph memory budget and on-device 720p, 1080p and 4K benchmarks.
- Update dynamic shader parameters without rebuilding video or bitmap programs. Try the Intensity slider in Shader Lab.
- Rename `MpvUserShaderParser` to `UserShaderParser`. Keep the deprecated entry point for source and binary compatibility.
- Add `UserShaderGlEffect.withComparison` for a live split between the original and processed frame.
- Add an Android demo with a bundled clip, local video picker and draggable comparison divider.

## 0.1.3

- Emit leading GLSL extension directives before declarations. Normalize compute `*_pos` by the current pass output dimensions while keeping `*_pt` in input texels.
- Adapt ArtCNN tiled compute indexing to GLSL ES and escape reserved sampler names used by CuNNy.
- Keep the 0.1.x public API and Media3 1.11.2.

## 0.1.2

- License the original Media3 UserShader code under Apache-2.0. Include the license and attribution in the distribution and update Maven metadata.
- Versions 0.1.0 and 0.1.1 retain their original GPL v3 terms.
- Reject malformed parameter ranges, resource name collisions, invalid compute dimensions and oversized buffer arrays.
- Check active compute passes against GPU workgroup, dispatch, image and buffer limits before compiling or allocating the graph.
- Resolve shader bindings and constant uniforms at configuration time. Keep the input texture, frame counter and random values dynamic.
- Improve diagnostics for unsupported hooks and clarify RGB and alpha limitations.
- Update Media3 to 1.11.2. No public API changes.

## 0.1.1

- Reject malformed RPN, non-finite arithmetic and out-of-range dimensions through the shader validation API.
- Check output, intermediate, LUT and storage image dimensions against the GPU limit before allocating graph textures. Prevent overflow when validating LUT byte counts.
- Reuse same-size RGBA16F targets after their last read. Compute passes and fragment passes containing `discard` retain dedicated targets.
- Restore the caller's EGL display, context and read/draw surfaces after GPU probes, image processing and close.
- Add CI checks and manual, tag-gated Maven Central publishing.

No public API changes. Android API 26 and Media3 1.11.1 remain the baseline.

## 0.1.0

Initial standalone release of the Media3 shader runtime and bitmap processor.
