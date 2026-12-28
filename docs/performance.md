# Performance

How to measure a graph, and what makes it faster. [Adaptive shader choice](adaptive.md) uses the
same measurements to pick a shader for the device.

## GPU profiling and memory budget (0.2.0, fence timing since 0.3.0)

Set options before preparing the player or processing the first bitmap.
Both `UserShaderGlEffect` and `UserShaderImageProcessor` expose `diagnostics`.

```kotlin
val effect = UserShaderGlEffect(document)
val diagnostics = effect.diagnostics
diagnostics.maxGraphBytes = 128L * 1024 * 1024
diagnostics.profilingEnabled = true
player.setVideoEffects(listOf(effect))

// Read later, during playback
val plannedBytes = diagnostics.plannedMemory?.totalBytes
val lastGpuMs = diagnostics.gpuTimeNs?.div(1_000_000.0)
```

The budget defaults to unlimited. At configuration time the runtime counts
unique FP16 targets after reuse, bound LUTs, storage images and buffers.
The estimate excludes input and output frames, decoder surfaces, driver
overhead and CPU memory. If the plan exceeds the cap, the runtime skips
graph allocation, reports `degradedReason` and passes through the original
frame. The rejected estimate stays available in `plannedMemory`.

Profiling defaults to off. The runtime never waits for a result: the latest
time includes the presentation pass and may lag playback by a few frames. It
stays null until a valid sample arrives. `diagnostics.gpuTimingMethod` tells
how the current graph is timed:

- `FENCE` on Android 13 and later with `EGL_ANDROID_native_fence_sync`. Two
  fences bracket the graph, so compute passes count on every GPU. The result is
  elapsed time and includes gaps while the GPU waits for commands or serves
  another app. Short graphs therefore look slower than their GPU work: a 720p
  blur read 1.8 ms against about 0.4 ms from a timer query. The fences
  themselves added 0.7 to 1.7 ms per frame in that test, so turn profiling off
  after measuring.
- `TIMER_QUERY` elsewhere, with `GL_EXT_disjoint_timer_query`. It counts GPU
  work alone. The driver invalidates samples when timing is disrupted.
- `null` if neither works, or for compute graphs on Adreno without fences,
  where timer queries leave the compute passes out.

## Time per pass (0.4.0)

```kotlin
diagnostics.passProfilingEnabled = true
// Later, during playback
for (timing in diagnostics.passTimings) {
    Log.i("Shader", "${timing.pass.description}: ${timing.gpuTimeNs?.div(1_000_000.0)} ms")
}
```

Each frame times either the whole graph or one pass, in turn, so a graph of 20 passes
needs 21 frames for one round. A value is the median of up to 9 samples. The first pass
reads up to 3 ms too high when the GPU was idle before the frame. Pass times are for
comparison: their sum was 96 to 128 % of the graph time in our tests.

`diagnostics.timingSamples` tells how far to trust the numbers. It counts samples of the graph
and of single passes since the last configuration:

- `completed`: gave a time. `delayed` is the part that was not ready when the next frame started.
- `dropped`: the frame was not timed. Too many samples were still pending, eight with fences and four with timer queries, or the timer was not available.
- `disjoint`: the sample has no usable time, for example because the GPU changed its clock.

Many delayed or dropped samples mean that the GPU does not keep up with the video.

ArtCNN C4F16 from 720p to 1440p spends its time in five equal convolutions: 13 ms each on
Mali-G715 and 15 ms each on Adreno 730. To print such a table for a shader file:

```bash
adb push shader.glsl /data/local/tmp/
adb shell am instrument -r -w -e class com.rinwave.media3.usershader.ShaderBenchmark#passes \
  -e shader /data/local/tmp/shader.glsl \
  com.rinwave.media3.usershader.test/androidx.test.runner.AndroidJUnitRunner
```

## Faster repeated starts (0.4.0)

Keep compiled programs on disk, so that a shader which ran before starts without
the driver's compiler:

```kotlin
// Once per app, for example in the Application class or as a singleton.
val programCache = ShaderProgramCache(context)

effect.programCache = programCache
```

Set it before preparing the player. `UserShaderImageProcessor` has the same property.
Use one instance for all effects and players. Several instances in one process share the
folder and count its size together, so give them the same `maxBytes`.
The first start of a shader does not get faster. After an app restart, FSRCNNX is
ready in 20 ms instead of about 160 on Adreno 730, and in about 70 ms instead of 135
on Mali-G715. [Measurements](startup.md).

The cache takes up to 16 MiB in the app's code cache folder and drops what was unused
longest. Android empties the folder when the app is updated. A system or driver update
makes the old programs unused. Files that are damaged or that the driver refuses are
compiled again. `clear()` deletes everything. `diagnostics.programCacheHits` and
`programCacheMisses` count the programs of the latest configuration.

## Merging passes (0.4.0)

Set `effect.diagnostics.passMergingEnabled = true` before preparing the player to
draw neighbouring fragment passes at once. Passes that share an input write two
textures in one draw. A pass that reads the previous one only at its own pixel
gets the value directly. The library checks the source and leaves passes apart
when it cannot prove that this is safe, when they are too heavy, or when the
driver rejects the result. Compute passes are never merged.

At 1080p, FSRCNNX x2 8-0-4-1 takes 19% less time on Mali-G715 and 28% less on
Adreno 730. Many shaders gain a few percent, some nothing, and building the graph
can take longer. It is off by default because rounding differs slightly on
Adreno. [Measurements](pass-merging.md).

`ShaderGraphRuntimeStats.passes` and `passTimings` list merged passes as one, with
` + ` between their descriptions.

## Luma packing (0.4.0)

CuNNy and RAVU-Lite compute four luma pixels at once. The library keeps them in the
four channels of one texel instead of four texels, which saves 47 MiB of planned memory
from 1080p to 4K. CuNNy takes 3 to 6% less time, RAVU-Lite r3 38% less on Mali-G715 and
20% less on Adreno 730. The picture stays the same. This happens on its own
when the source proves that it is safe and the graph needs no more memory for it.
`ShaderGraphRuntimeStats.passes` then lists the last pass of the shader at half the
width and height.

Set `effect.diagnostics.lumaPackingEnabled = false` before preparing the player to
turn it off. [Measurements](luma-packing.md).

## Narrow targets (unreleased)

A fragment pass gets an `R16F` or `RG16F` texture instead of `RGBA16F` when the source
proves that only one or two channels matter, for example for luma and chroma planes. From
1080p to 4K, FSRCNNX x2 8-0-4-1 plans 117 MiB instead of 162. Light shaders take 5 to 25%
less time, heavy ones about the same. The picture stays the same. Results of compute
passes stay `RGBA16F`, because ES 3.1 cannot write narrower half-float images.

Set `effect.diagnostics.narrowTargetsEnabled = false` before preparing the player to
turn it off. [Measurements](narrow-targets.md).

## Compute precision (experimental)

```kotlin
effect.computePrecision = ComputePrecision.MIXED_STORAGE
```

Set it before creating the GL program. The default is `HIGH`.

`computePrecision` lowers only the convolutions of compute passes such as ArtCNN
and CuNNy. Coordinates, sizes, indices and colour conversions stay `highp`.
`MIXED_STORAGE` keeps feature maps in `mediump` workgroup memory. `MIXED` also
computes the convolutions in `mediump`. On Mali-G715 that halved the time of
ArtCNN with errors up to 3.4 of 255. On Adreno 730 it made CuNNy slower. See the
[measurements](compute-precision.md) and validate each shader and GPU.

## What was really optimized (0.4.0)

An optimization that cannot be proven safe, or that the driver rejects, is left out
and the picture stays right. `effect.diagnostics` tells what the running graph uses:

- `lumaPackingActive`
- `mergedPassCount`: the draws that merging saves
- `narrowTargetCount`: the textures with one or two channels (unreleased)
- `effectiveComputePrecision`: the lowest precision that any compute pass got
- `programCacheHits` and `programCacheMisses`

`optimizationRefusals` lists what was requested but not done, with the pass and the
reason. What you turned off is not listed. Log it, but do not compare the text: the
wording may change.

```kotlin
effect.diagnostics.optimizationRefusals.forEach { Log.i(TAG, "${it.optimization} ${it.pass}: ${it.reason}") }
```

`effect.diagnostics.snapshot()` (unreleased) returns these and all other results as one immutable object,
which suits a screen that updates once per second. It is null while no graph is ready, and never
mixes two graphs:

```kotlin
effect.diagnostics.snapshot()?.let { report ->
    val gpuMs = report.timing.gpuTimeNs?.div(1e6)
    val bytes = report.memory?.totalBytes
    val packed = report.optimizations.lumaPackingActive
}
```

Read single properties after the graph is configured. If the whole shader fell back to the original
video, all of them are off and `ShaderGraphRuntimeStats.degradedReason` has the cause.

## Frame pipeline

Set `effect.diagnostics.pipelineProfilingEnabled = true` before preparing Media3.
Read `effect.diagnostics.framePipeline` once a second. Shader Lab enables this
automatically. Each duration reports p50/p95 in nanoseconds over its latest 120
samples. A missing duration has no valid samples yet.

- `inputInterval` spans consecutive input queue entries. `queueToDraw` includes
  setup and the first frame's configuration.
- `drawWall` measures elapsed time on the GL thread including driver stalls and
  the initial context check. `presentWall` is the final output draw within it.
- `outputHold` tracks each output texture from draw completion to its return.
  `outputsInFlight` counts outstanding textures and `peakOutputsInFlight`
  records the high-water mark since configure or flush. `inputGap` measures
  time from the most recent return between submissions to the next queue
  entry, including playback pacing. Neither measures display latency.
- `graphGpu` includes presentation. `presentGpu` isolates it on separate frames.
  Sampling rotates through the graph, optional individual passes and presentation.
  Wall times remain available without a GPU timer.
- With native fences, each cycle starts with two whole-graph frames.
  `gpuQueueLatency` measures submission to the start fence signal, including
  fence insertion and driver overhead. A stale signal counts as zero.
  `gpuIdleEstimate` measures the positive part of the time from the previous
  graph's end fence to the next submission. Overlapping submissions count as
  zero. Only adjacent valid graph samples qualify. A missed sample, pass
  measurement or flush breaks the pair. This is a gap in this effect's work,
  not device-wide GPU idle time. Both fields are null with timer queries.

Flush resets frame counts and wall times. Configuration resets all windows.
The rolling windows overlap and percentiles cannot be added. For a device test
see [sustained playback](../tools/sustained-playback/README.md).

## Traffic and frame budget

After configuration, `effect.diagnostics.traffic` estimates logical intermediate
texture traffic per frame. Each pass writes its full target and reads
each distinct bound intermediate once. Presentation reads the final intermediate
once. Reusing storage saves memory but still incurs writes. External input and
output, LUTs, storage images and buffers are excluded. Actual bandwidth depends
on sampling, caches and compression. The estimate cannot diagnose saturation.

```kotlin
val diagnostics = effect.diagnostics
val targetFps = 23.976
val gibPerSecond = diagnostics.traffic?.gibPerSecond(targetFps)
val pressure = diagnostics.framePipeline?.analyze(targetFps)
```

Enable pipeline profiling before preparation for the second result. Pass the
intended cadence, including playback speed. Shader Lab skips rate-dependent
results when the video format has no frame rate. Each stage needs 20 samples
to enter `measured`. The `overBudget` set flags p95 above one frame interval
with 10% extra tolerance for input cadence only. Stages overlap. These alerts
point to timings to inspect, and cannot prove why frames were lost.

## Host timing and GPU trend

Set `effect.diagnostics.hostProfilingEnabled = true` before configuration.
Read `hostTimings` in graph order. Each pass reports active GL-thread CPU
time and elapsed wall time (including waits), plus compute dispatch, barrier
and flush wall times where available. Values are nanoseconds. Shader Lab
shows the highest wall p95 in microseconds. Compare with profiling disabled
to check overhead.

Pipeline profiling uses valid whole-graph GPU samples 11–40 for the baseline
median. From sample 70, `gpuChangePercent` compares the latest 30 samples
against that baseline. Positive means slower. Check thermal readings and
workload changes before attributing a slowdown to heat.

## Perfetto system tracing

Set `effect.diagnostics.tracingEnabled = true` before preparing the player.
This is off by default and independent of GPU profiling. Shader Lab enables
markers automatically. [Capture a trace](../tools/sustained-playback/README.md#perfetto)
and search for `UserShader.` on the GL thread.

- `queueInput` includes Media3 callbacks and lazy `configure`. Inside
  `drawFrame`, zero-based `fragment[i]` and `compute[i]` labels include
  shader descriptions. Review these names before sharing a trace.
- `dispatch`, `memoryBarrier`, `glFlush`, `present` and `firstFrameCheck`
  show elapsed host call time, including driver stalls and CPU scheduling.
  Use GPU profiling for device execution times.
- On API 29+, the async `outputHold` slice spans successful draw completion
  to `releaseOutput` or cancellation (flush, reconfigure or teardown).
  This measures output ownership, not when a frame reached the display.

## Pixel 9 Pro XL benchmark

Measured with 0.2.0 and timer queries, so later versions report higher GPU
times here. Android 17, Mali-G715, debug build. A separable blur samples three texels per
pass, first horizontally and then vertically, followed by presentation.
Each size uses a solid RGBA8 input, 12 warm-up frames and 60 measured frames.
Only the benchmark calls `glFinish()` after each frame. Wall time includes CPU
submission and the wait for GPU completion. These short offscreen measurements
exclude compilation, decoding, display and readback. Real playback for ten
minutes per shader is measured separately in [docs/sustained-playback.md](sustained-playback.md).

| Resolution | GPU p50 / p95 (ms) | Wall p50 / p95 (ms) | Graph (MiB) | GPU samples |
| --- | ---: | ---: | ---: | ---: |
| 1280×720 | 0.446 / 0.624 | 1.049 / 3.586 | 14.06 | 53 |
| 1920×1080 | 0.831 / 0.886 | 1.723 / 2.381 | 31.64 | 58 |
| 3840×2160 | 4.255 / 5.267 | 5.860 / 7.327 | 126.56 | 41 |

Wall percentiles cover all 60 frames. GPU percentiles use only fresh, valid
results available at the post-frame poll. Late or invalid samples can bias
the distribution. Repeat the test on your target devices.

Run on a connected device and inspect the `ShaderBench` log lines.

```bash
./gradlew :connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.benchmark=true \
  -Pandroid.testInstrumentationRunnerArguments.class=com.rinwave.media3.usershader.ShaderBenchmark
grep -h 'ShaderBench: ' build/outputs/androidTest-results/connected/debug/*/*Benchmark*.txt
```
