# Media3 UserShader

[![Android CI](https://github.com/LinDevHard/media3-usershader/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/LinDevHard/media3-usershader/actions/workflows/android.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.lindevhard/media3-usershader)](https://central.sonatype.com/artifact/io.github.lindevhard/media3-usershader)

Run mpv/libplacebo-style `.glsl` and `.hook` shaders on Android. Apply a
multi-pass chain as a single Media3 `GlEffect` in ExoPlayer, or use the same
chain to process a `Bitmap` offscreen. You supply the shader text. The AAR
contains no native libraries or bundled shader packs. An optional
[translator](#desktop-glsl-shaders) with native code runs shaders written in desktop GLSL.

**Requirements** · Android 8.0 (API 26) or newer · OpenGL ES 3.0 with renderable
RGBA16F textures · ES 3.1 for compute, image storage, SSBOs and texture gather.

[Before/After demo](#beforeafter-demo) · [Installation](#installation) · [Video](#video) · [Bitmaps](#bitmaps) · [Shader chains](#shader-chains) · [Troubleshooting](#troubleshooting) · [Changelog](CHANGELOG.md) · [Roadmap](ROADMAP.md)

## Installation

Apache-2.0 applies from 0.1.2 onward. If Central is still syncing, build
the matching tag locally with `git checkout v0.4.1` and `./gradlew publishToMavenLocal`.

| Version | Source | License | Media3 baseline |
| --- | --- | --- | --- |
| [0.4.1](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.4.1) | Maven Central | [Apache-2.0](LICENSE) | 1.11.2 |
| [0.4.0](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.4.0) | Maven Central | [Apache-2.0](LICENSE) | 1.11.2 |
| [0.3.0](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.3.0) | Maven Central | [Apache-2.0](LICENSE) | 1.11.2 |
| [0.2.0](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.2.0) | Maven Central | [Apache-2.0](LICENSE) | 1.11.2 |
| [0.1.3](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.1.3) | Maven Central | [Apache-2.0](LICENSE) | 1.11.2 |
| [0.1.2](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.1.2) | Maven Central | [Apache-2.0](LICENSE) | 1.11.2 |
| [0.1.1](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.1.1) | Maven Central | [GPL v3](https://github.com/LinDevHard/media3-usershader/blob/v0.1.1/LICENSE) | 1.11.1 |

### Maven Central

Enable `google()` and `mavenCentral()` in your settings. In the app module:

```kotlin
dependencies {
    implementation("io.github.lindevhard:media3-usershader:0.4.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2") // video only
}
```

The library exports `media3-common` and `media3-effect`. Keep Media3 versions
aligned throughout your app. Bitmap processing does not require ExoPlayer.

### Desktop GLSL shaders

Many mpv shaders use desktop GLSL that Android drivers reject, such as
SGSR, NVScaler, nlmeans, CfL Prediction and crt-royale. The optional
translator, available since 0.4.0, converts them to GLSL ES with glslang and
SPIRV-Cross. Use the same version as the library:

```kotlin
implementation("io.github.lindevhard:media3-usershader-translator:0.4.1")
```

No code is needed. The library finds the translator itself and uses it only
for passes that the driver rejected, in video, bitmaps and `checkOnDevice`.
In the shader survey on Mali-G715 and Adreno 730, 70 of the 72 files rejected for
desktop GLSL or `float16_t` ran with it
([details](docs/shader-compatibility.md#translating-desktop-glsl)).

- It adds about 0.9 MB of compressed native code per ABI. Ship an app bundle,
  so each device downloads one.
- Translation usually takes a few milliseconds per file, but up to 1.7 s for the
  largest neural networks, each time the graph is configured. It runs on the GL thread.
- It parses the shader with native code inside your process. Consider that
  before you let users open shaders from unknown sources.

## Before/After demo

<img src="docs/demo.png" width="280" alt="Shader Lab showing the original sunset on the left and Moonlight on the right">

**0.4.1** · Build [Shader Lab](demo) from `v0.4.1` with JDK 21,
Android SDK 37 and a connected device or emulator.

```bash
git clone --branch v0.4.1 https://github.com/LinDevHard/media3-usershader.git
cd media3-usershader
./gradlew :demo:installDebug
adb shell am start -n com.rinwave.usershader.demo/.MainActivity
```

Drag the divider across the looping sample or choose **Open video** to try
a local file. Switch between Moonlight, Mono and Amber and adjust **Intensity** during playback. Both halves use the
same decoded frame. The [sample generator](tools/sample.py), clip and presets
stay outside the published AAR.

A panel under the presets shows the active passes, output size, estimated memory,
GPU time, samples and the slowest passes, or the reason why the shader does not run.
**Open shader** loads your own `.glsl` file and asks for your consent before running it. The switch next to
it turns the shader off. After a restart the app returns to a preset, so a broken shader does not
run again by itself.

The comparison API requires 0.2.0. Given a
`UserShaderGlEffect` named `effect`, set it before preparing the player.

```kotlin
val split = java.util.concurrent.atomic.AtomicInteger(50)
player.setVideoEffects(listOf(effect.withComparison { split.get() / 100f }))
// In a slider callback, change the percentage of the original frame.
split.set(30)
```

The GL thread reads the fraction on each rendered frame without rebuilding
the graph. Zero shows only the processed frame, one shows only the original.
A paused player needs a new frame to display changes.

### Local Maven build

Run `./gradlew :publishToMavenLocal` from the desired checkout. The translator is
`:translator:publishToMavenLocal`; Gradle then also needs NDK 28.2.13676358 and CMake 3.22.1. Use the version
in its `build.gradle.kts` and add this to the consuming project's
`dependencyResolutionManagement.repositories` block in `settings.gradle.kts`.

```kotlin
mavenLocal {
    content {
        includeModule("io.github.lindevhard", "media3-usershader")
        includeModule("io.github.lindevhard", "media3-usershader-translator")
    }
}
```

## Migrating to 0.2.0

The examples below use `UserShaderParser` from 0.2.0.
**On 0.1.x**, use `MpvUserShaderParser` in both imports and calls.
When upgrading, rename the import and replace `MpvUserShaderParser.parse(source)`
with `UserShaderParser.parse(source)`. The deprecated entry point remains
available for existing binaries. Shader files and parsing behavior are unchanged.

## Video

Try a grayscale pass first. The change is easy to see, and the shader
needs no external textures. The example uses a trusted, inline shader.

```kotlin
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.UserShaderGlEffect

private val grayscale = UserShaderParser.parse(
    """
    //!DESC Grayscale
    //!HOOK MAIN
    //!BIND HOOKED
    vec4 hook() {
        vec4 color = HOOKED_tex(HOOKED_pos);
        float gray = dot(color.rgb, vec3(0.2126, 0.7152, 0.0722));
        return vec4(vec3(gray), color.a);
    }
    """.trimIndent(),
)

@UnstableApi
fun enableGrayscale(player: ExoPlayer) {
    val effect = UserShaderGlEffect(grayscale) { stats ->
        stats.degradedReason?.let { Log.w("UserShader", it) }
    }
    player.setVideoEffects(listOf(effect))
}
```

Call `enableGrayscale(player)` on the player's application thread **before
the first `player.prepare()`**. To start without a shader, call
`player.setVideoEffects(emptyList())` before preparing. You can then replace
the effects during playback. Each call replaces the entire list, so include
any other effects you want to keep. See [ExoPlayer.setVideoEffects](https://developer.android.com/reference/androidx/media3/exoplayer/ExoPlayer#setVideoEffects(java.util.List)).

## Bitmaps

Pass the same `grayscale` document to this function on a worker thread.
The result contains a new `bitmap` and the graph's `stats`.

```kotlin
import android.graphics.Bitmap
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderImageProcessor
import com.rinwave.media3.usershader.UserShaderImageResult

@UnstableApi
fun processImage(input: Bitmap, shader: ShaderDocument): UserShaderImageResult =
    UserShaderImageProcessor(shader).use { it.process(input) }
```

Processing blocks until GPU readback finishes. Output is opaque sRGB, so
transparent inputs can have dark edges. Keep one processor for several images and
close it after the last: images of the same size then share the compiled graph and,
since 0.4.0, the textures and the read-back buffer. They stay allocated until `close()`.

**0.4.0** · `processAll` is faster for many images. It prepares the next image while the GPU
works on the last one:

```kotlin
UserShaderImageProcessor(shader).use { processor ->
    // `inputs` may decode lazily: at most two results are held at a time.
    processor.processAll(inputs) { result -> save(result.bitmap) }
}
```

Results arrive in order on the calling thread. The first failure ends the batch.

Milliseconds per image on Adreno 730, with 12 images in a row. The gain comes from
less waiting, so it is smaller when the shader itself takes most of the time:

| Shader and input | `process` before 0.4.0 | `process` | `processAll` |
| --- | ---: | ---: | ---: |
| Blur, 1920×1080 | 13.3 | 9.8 | 7.3 |
| Blur, 3840×2160 | 42.6 | 38.9 | 20.9 |
| Anime4K x2 S, 1280×720 | 31.7 | 29.1 | 10.0 |
| Anime4K x2 S, 1920×1080 | 68.5 | 51.0 | 20.8 |
| Anime4K x2 S, 3840×2160 | 160.2 | 126.0 | 88.8 |

The same on Mali-G715, where single runs differed by up to two times. `processAll` was
2.0 to 5.1 times faster than the old `process` in both runs; this is the second one:

| Shader and input | `process` before 0.4.0 | `process` | `processAll` |
| --- | ---: | ---: | ---: |
| Blur, 1920×1080 | 19.6 | 10.8 | 6.6 |
| Blur, 3840×2160 | 90.0 | 58.2 | 34.9 |
| Anime4K x2 S, 1280×720 | 58.6 | 44.6 | 15.7 |
| Anime4K x2 S, 1920×1080 | 88.6 | 46.5 | 25.7 |
| Anime4K x2 S, 3840×2160 | 406.8 | 181.0 | 106.1 |

## Shader chains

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

`withParameters` and `merge` without a list are unreleased. An unknown name or a non-finite value
throws `IllegalArgumentException`. The values stay fixed, so leave out what
[live parameters](#live-parameters-020) should change. Up to 0.4.1, pass
`merge(documents = listOf(…), parameterValues = listOf(…))` with one map per file in the same
order. That form still works and ignores unknown names.

Pass the merged document to either processor. Passes fire in pipeline
hook order, preserving file order within each hook. Inspect `document.params`
for parameter names, defaults, bounds and, for `ENUM`, `optionNames` (unreleased). Recreate the effect or processor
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

## Configuration (unreleased)

`ShaderConfig` holds the settings in one immutable object that you can store and share:

```kotlin
val config = shaderConfig {
    targetSize = Size(2560, 1440)
    scaler = ShaderScaler.Lanczos
    programCache = cache
    maxGraphBytes = 128L * 1024 * 1024
}
val effect = UserShaderGlEffect(document, config)
val processor = UserShaderImageProcessor(document, config)
val lighter = config.buildUpon().apply { scaler = ShaderScaler.Bilinear }.build()
```

- The names are those of the properties on the effect and its `diagnostics`, which the sections below
  describe. Those properties still work and start with the values of the config.
- Changing a property during playback may take effect at once, at the next video size or not at all. To
  change settings reliably, create an effect with another config. Shader values
  have [their own API](#live-parameters-020).
- Images ignore `framePacing`, `outputBufferCount` and `directRenderingEnabled`.
- `AdaptiveShaderEffect(candidates, targetFps = 23.976, config)` rejects a `scaler`, `framePacing` and
  `computePrecision`. Set the precision in each `ShaderCandidate`. Its GPU timing is always on.

## Output scaling (0.4.0)

By default the shaders decide the output size, and hooks from `POSTKERNEL` on run at the size of
the last `MAIN` pass. Set `scaler` to resize the frame to `targetSize` between `PREKERNEL` and
`POSTKERNEL`, as mpv does. Post-scale shaders such as SSimDownscaler and SSimSuperRes need this.

```kotlin
val effect = UserShaderGlEffect(document, targetSize = Size(1920, 1080))
effect.scaler = ShaderScaler.Lanczos
```

| Scaler | Use |
| --- | --- |
| `Bilinear` | The fastest. Soft, and skips pixels below half the size |
| `Bicubic` | Catmull-Rom, sharper, two passes |
| `Lanczos` | Three lobes, the sharpest filter, slight ringing, two passes |
| `Sgsr(sharpness)` | Snapdragon GSR 1 for enlarging SDR up to about 2x. Uses `Bicubic` to shrink |
| `Custom(glsl)` | Your own `vec4 hook()` that reads `MAIN` |

```kotlin
effect.scaler = ShaderScaler.Custom("vec4 hook() { return MAIN_tex(MAIN_pos); }")
```

- The output has exactly the target size, also without shaders. Pass the size of the video on the
  screen, with its aspect ratio, not the size of the whole screen. Otherwise the picture is stretched.
- A frame that already has the target size is not scaled. The scaler takes what an upscaler such as
  Anime4K x2 left to do, in either direction.
- Scaling needs a `targetSize`; without one, setting `scaler` throws. Set it before preparing the
  player or processing the first image.
- Filters work on gamma-encoded values, like mpv with linear and sigmoid scaling turned off.
- If the graph fails, the fallback shows the original frame at its own size.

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

#### Experimental playback controls

Set these independently before creating the GL program. Both default to off.

```kotlin
effect.framePacing = FramePacing.Adaptive(sourceFps = 24.0)
// Alternatively, use FramePacing.Fixed(2) for predictable half cadence.
effect.computePrecision = ComputePrecision.MIXED_STORAGE
```

Use pacing only for playback where dropping frames is acceptable. Supply the
actual source rate and playback speed. Adaptive pacing keeps every frame
without native fence timing. Inspect `diagnostics.frameStride` and
`diagnostics.skippedByPacing` since the last reset. `diagnostics.frameCounts`
has the received, skipped and drawn frames since the last configuration.

`computePrecision` lowers only the convolutions of compute passes such as ArtCNN
and CuNNy. Coordinates, sizes, indices and colour conversions stay `highp`.
`MIXED_STORAGE` keeps feature maps in `mediump` workgroup memory. `MIXED` also
computes the convolutions in `mediump`. On Mali-G715 that halved the time of
ArtCNN with errors up to 3.4 of 255. On Adreno 730 it made CuNNy slower. See the
[measurements](docs/compute-precision.md) and validate each shader and GPU.

[Pacing measurements and limitations](docs/frame-pacing.md). On the 24 fps demo,
adaptive pacing reached about 12 releases/s on both devices. Strides 3
and 4 release every drawn frame too, but look like 8 and 6 fps, so `maxStride` is 2
by default.

A player that keeps playing without a surface, for example in the background,
still runs the shader for every frame and shows none of them. Pause it, or
disable the video track, to save the battery.

#### Experimental output buffering

`effect.outputBufferCount` defaults to 1. Set it to 1, 2 or 3 before
preparing the player. Media3 fixes capacity when it creates the GL program.
Changes apply to the next program, including comparison mode. Each extra
RGBA16F output costs about 28.1 MiB at 2560×1440 or 63.3 MiB at 4K, outside
`maxGraphBytes`. Larger pools can extend output hold times.

Use [matched trials](tools/sustained-playback/README.md#output-buffer-trials)
to adapt the next program to a device and workload. For example, with
ArtCNN on the tested Pixel:

```kotlin
effect.outputBufferCount = AdaptiveBuffering.select(
    releasedFps = mapOf(1 to 5.07, 2 to 5.20, 3 to 4.80),
    targetFps = 24.0,
    outputWidth = 2560,
    outputHeight = 1440,
    maxExtraBytes = 64L * 1024 * 1024,
)
```

The selector picks the smallest affordable pool within 5% of the best
measured rate capped at the target. Supply rates from the same device,
shader, output size and playback speed. It does not run benchmarks or
rebuild an active graph. [Device results](docs/output-buffering.md).

#### Direct output (0.4.0)

The last pass of an SDR video graph writes straight into the Media3 frame when
it can. This saves one full-frame copy and, in most graphs, the memory of the
largest target. In our [1080p to 4K Anime4K comparison](docs/direct-output.md),
both paths sustained 24 fps. Direct output saved 65 MiB of process graphics
memory on Mali-G715 and reduced median GPU time by 11.4% on Adreno 730.

Both paths draw the same picture on both GPUs, within a channel tolerance of
0.002 for the four tested shaders.

The graph still copies its result when any of these is true:

- the last pass is a compute pass, uses `discard` or does not write the shown picture
- the shader leaves a `//!OFFSET` to undo
- the video is HDR, or `withComparison` or `UserShaderImageProcessor` is used

`diagnostics.directRenderingActive` tells which way the current graph runs. Set
`diagnostics.directRenderingEnabled = false` before preparing the player to always
copy, for example to compare both.

#### Faster repeated starts (0.4.0)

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
on Mali-G715. [Measurements](docs/startup.md).

The cache takes up to 16 MiB in the app's code cache folder and drops what was unused
longest. Android empties the folder when the app is updated. A system or driver update
makes the old programs unused. Files that are damaged or that the driver refuses are
compiled again. `clear()` deletes everything. `diagnostics.programCacheHits` and
`programCacheMisses` count the programs of the latest configuration.

#### Automatic shader choice (0.4.0)

`AdaptiveShaderEffect` finds out which shader this GPU can run in time. **List the
candidates from the best picture to the lightest**: the library cannot judge quality and
trusts the order.

```kotlin
val effect = AdaptiveShaderEffect(
    candidates = listOf(
        ShaderCandidate("ArtCNN", artCnn),
        ShaderCandidate("CuNNy", cunny),
        ShaderCandidate("RAVU-Lite", ravuLite),
        ShaderCandidate("Anime4K", anime4k),
    ),
    targetFps = 24, // times the playback speed; fractions such as 23.976 are unreleased
    quality = ShaderQuality.BALANCED,
    maxMemoryMb = 256,
    targetSize = Size(2560, 1440),
)
effect.programCache = programCache // recommended, see above

// Optional, on a worker thread before playback
effect.prepare(context, inputWidth = 1280, inputHeight = 720)

player.setVideoEffects(listOf(effect))
```

It takes the first candidate that builds on this device, stays within the memory limit and needs at
most 40% (`PERFORMANCE`), 60% (`BALANCED`) or 80% (`QUALITY`) of the time between two frames.
If none fits, the original frames are shown. `effect.selection` and the `onSelected`
callback tell the choice and why the other candidates were left out.

From 720p to 1440p, with a short measurement of a cool device:

| Shader | Mali-G715, ms | Adreno 730, ms | Memory, MiB |
| --- | ---: | ---: | ---: |
| ArtCNN C4F16 | 70.5 | 79.9 | 93 |
| CuNNy 2x12 DS | 25.3 | 27.3 | 58 |
| RAVU-Lite r3 | 10.3 | 8.4 | 15 |
| Anime4K Upscale CNN x2 S | 10.1 | 12.7 | 14 |

At 24 fps both devices choose RAVU-Lite with `BALANCED` and CuNNy with `QUALITY`.

- **First start.** Without `prepare`, the first video of each size measures candidates until one fits,
  which delays its first frame. No measurement begins after three seconds. Measuring all four shaders
  above took 3.7 s on Mali and 5.6 s on Adreno, compilation included. Later starts read the
  saved times.
- **Saved results** belong to the GPU, driver and system build, video and target size, shader, parameters,
  precision and `diagnostics` options. An app update removes them, and so does
  `AdaptiveShaderEffect.clearProfiles(context)`. A shader that fails twice, or once resets the GPU,
  is not tried again until then.
- **Video size changes** during playback use saved times. Without one, the graph is planned for the new size:
  a shader without passes there is left out, and the memory is exact. An earlier time is scaled with
  the number of pixels if the same passes run at both sizes. Otherwise the time is unknown.
- **Lasting load.** When the median GPU time stays above the frame time for 10 seconds, or Android
  reports severe heat for 30, a lighter candidate takes over between two frames. If none is left, the original
  frames are shown. Without `prepare`, lighter shaders may have no measured time, and
  the last one in the list is taken. A heavier shader returns only after the player is prepared again, unless you
  turn on [quality recovery](#returning-to-the-heavier-shader).
- **Timing.** Playback keeps GPU timing on, which costs about a millisecond per frame. Devices without
  a [timing method](#gpu-profiling-and-memory-budget-020-fence-timing-since-030) react to heat only.

##### Several precisions of one shader

**Next version.** A candidate may name the [compute precisions](docs/compute-precision.md) that you accept for it, the best
picture first:

```kotlin
ShaderCandidate(
    name = "CuNNy",
    document = cunny,
    allowedPrecisions = listOf(ComputePrecision.HIGH, ComputePrecision.MIXED_STORAGE, ComputePrecision.MIXED),
)
```

Each one is measured and saved separately, and the first that fits runs. The next shader in the list is considered only
when none does, also under lasting load. `selection.computePrecision` tells the choice, and `selection.candidates` has
an entry for each. Precisions that change nothing are left out: RAVU-Lite and fragment shaders such as
Anime4K have no convolutions to lower. More variants take longer to measure, so call `prepare` before the first playback.

Measured by `prepare` from 720p to 1440p, one run on each device:

| Shader | Precision | Mali-G715, ms | Adreno 730, ms |
| --- | --- | ---: | ---: |
| ArtCNN C4F16 | `HIGH` | 71.4 | 80.0 |
| ArtCNN C4F16 | `MIXED_STORAGE` | 61.4 | 81.5 |
| ArtCNN C4F16 | `MIXED` | 34.0 | 71.7 |
| CuNNy 2x12 DS | `HIGH` | 26.3 | 17.7 |
| CuNNy 2x12 DS | `MIXED_STORAGE` | 22.0 | 16.7 |
| CuNNy 2x12 DS | `MIXED` | 11.7 | 27.0 |
| RAVU-Lite r3 | `HIGH` | 7.0 | 7.6 |

At 30 fps with `BALANCED`, Mali runs CuNNy in `MIXED` and Adreno runs it in `HIGH`, where `MIXED` is slower.

##### Returning to the heavier shader

**Next version, experimental.** `effect.qualityRecoveryEnabled = true` undoes a step down when the load is gone. It is off by default,
because the limits below are first guesses and have not been checked on a device that is really hot.

| Condition | What happens |
| --- | --- |
| Overload for 10 seconds, or severe heat for 30 | A lighter shader takes over, as without this option |
| 90 seconds without severe heat, and the median GPU time leaves 35% of the frame time free | The previous shader returns |
| Another overload after a return | The next wait is twice as long: 180, then 360 seconds |
| The third return fails | The lighter shader stays until the player is prepared again |

A pause of more than five seconds starts the wait over. Without a GPU timing method only the heat counts.
`selection.reason` is `RECOVERED` after a return. The heavier shader is built between two frames, which can freeze the picture
for as long as its [start](docs/startup.md) takes, so set `programCache`.

##### What playback adds to a profile

**Next version.** The measurement before the start is short and finds a cool device. While a video plays, the effect also
collects the GPU times of the running shader and adds them up over sessions:

```kotlin
// On a worker thread. Measures nothing.
for (profile in effect.profiles(context, inputWidth = 1280, inputHeight = 720)) {
    Log.i("Shaders", "$profile")
}
```

| Property | Meaning |
| --- | --- |
| `coldGpuTimeNs` | The measurement before the first start |
| `sustainedP50Ns`, `sustainedP95Ns` | Playback after its first 30 seconds, within 2.5%. Newer samples weigh more |
| `measuredFrames` | How many frames these times come from |
| `thermalStatus` | The highest Android thermal status in the latest session, from Android 10 |
| `successfulSessions` | Players released after measuring the shader, without an overload |
| `lastMeasuredMs` | When playback last added something |

**The choice does not use these times yet**, only the cold one. Playback saves them once a minute and when the player is
released, in the code cache of your app. An app update or `clearProfiles` removes them, and nothing is sent anywhere.

One minute of the demo clip from 640x360 to 1280x720, one run on each device, thermal status 0 throughout:

| Shader | GPU | Cold, ms | p50, ms | p95, ms |
| --- | --- | ---: | ---: | ---: |
| CuNNy 2x12 DS | Mali-G715 | 11.4 | 18.8 | 26.4 |
| RAVU-Lite r3 | Mali-G715 | 5.0 | 4.6 | 6.1 |
| CuNNy 2x12 DS | Adreno 730 | 4.5 | 15.5 | 18.8 |
| RAVU-Lite r3 | Adreno 730 | 1.3 | 3.8 | 5.3 |

A longer time in playback does not mean that the shader is too slow. The device was not hot, and all these frames fit the
time between two frames. Most likely the GPU lowers its clock when there is time left, while the measurement keeps it busy.

`withComparison`, frame pacing and `UserShaderImageProcessor` are not supported.

#### Merging passes (0.4.0)

Set `effect.diagnostics.passMergingEnabled = true` before preparing the player to
draw neighbouring fragment passes at once. Passes that share an input write two
textures in one draw. A pass that reads the previous one only at its own pixel
gets the value directly. The library checks the source and leaves passes apart
when it cannot prove that this is safe, when they are too heavy, or when the
driver rejects the result. Compute passes are never merged.

At 1080p, FSRCNNX x2 8-0-4-1 takes 19% less time on Mali-G715 and 28% less on
Adreno 730. Many shaders gain a few percent, some nothing, and building the graph
can take longer. It is off by default because rounding differs slightly on
Adreno. [Measurements](docs/pass-merging.md).

`ShaderGraphRuntimeStats.passes` and `passTimings` list merged passes as one, with
` + ` between their descriptions.

#### Luma packing (0.4.0)

CuNNy and RAVU-Lite compute four luma pixels at once. The library keeps them in the
four channels of one texel instead of four texels, which saves 47 MiB of planned memory
from 1080p to 4K. CuNNy takes 3 to 6% less time, RAVU-Lite r3 38% less on Mali-G715 and
20% less on Adreno 730. The picture stays the same. This happens on its own
when the source proves that it is safe and the graph needs no more memory for it.
`ShaderGraphRuntimeStats.passes` then lists the last pass of the shader at half the
width and height.

Set `effect.diagnostics.lumaPackingEnabled = false` before preparing the player to
turn it off. [Measurements](docs/luma-packing.md).

#### Narrow targets (unreleased)

A fragment pass gets an `R16F` or `RG16F` texture instead of `RGBA16F` when the source
proves that only one or two channels matter, for example for luma and chroma planes. From
1080p to 4K, FSRCNNX x2 8-0-4-1 plans 117 MiB instead of 162. Light shaders take 5 to 25%
less time, heavy ones about the same. The picture stays the same. Results of compute
passes stay `RGBA16F`, because ES 3.1 cannot write narrower half-float images.

Set `effect.diagnostics.narrowTargetsEnabled = false` before preparing the player to
turn it off. [Measurements](docs/narrow-targets.md).

#### What was really optimized (0.4.0)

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

#### Perfetto system tracing

Set `effect.diagnostics.tracingEnabled = true` before preparing the player.
This is off by default and independent of GPU profiling. Shader Lab enables
markers automatically. [Capture a trace](tools/sustained-playback/README.md#perfetto)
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

#### Traffic and frame budget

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

#### Host timing and GPU trend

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

#### Frame pipeline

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
see [sustained playback](tools/sustained-playback/README.md).

#### Time per pass (0.4.0)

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

### Pixel 9 Pro XL benchmark

Measured with 0.2.0 and timer queries, so later versions report higher GPU
times here. Android 17, Mali-G715, debug build. A separable blur samples three texels per
pass, first horizontally and then vertically, followed by presentation.
Each size uses a solid RGBA8 input, 12 warm-up frames and 60 measured frames.
Only the benchmark calls `glFinish()` after each frame. Wall time includes CPU
submission and the wait for GPU completion. These short offscreen measurements
exclude compilation, decoding, display and readback. Real playback for ten
minutes per shader is measured separately in [docs/sustained-playback.md](docs/sustained-playback.md).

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

## Troubleshooting

For imported files, call `UserShaderValidator.check(source, gpu)` before
parsing, or check the merged document before playback. Obtain `gpu` with
`GpuCapabilities.probe()` on a worker thread. A null result leaves device
support unknown. Catch `UserShaderException` when parsing malformed files.

`check` does not compile GLSL. To catch errors that only the GPU driver
reports, call `UserShaderValidator.checkOnDevice(source)` on a worker thread
when the user imports a file. It compiles every pass active between 0.25× and
4× scale and returns the pass name with the driver's message. Large neural
networks can take tens of seconds.

| Symptom | What to check |
| --- | --- |
| `ShaderCheck.Invalid` | Inspect `reason` for malformed directives, missing bindings or hooks that never fire. |
| `ShaderCheck.Unsupported` | The probe found missing GPU features, or `checkOnDevice` got a compiler error; `reason` has the details. Try a fragment-only chain on ES 3.0. |
| `ShaderCheck.Ok` but unchanged output | Validation plans at a nominal size. Check actual `targetSize`, conditional passes and `stats.degradedReason`. |
| Output is a plain copy | A non-null `degradedReason` indicates fallback during graph setup. Inspect `adb logcat -s UserShader` for driver or shader errors. |
| `shader compile failed` although the file works in mpv | It is probably desktop GLSL. Add the [translator](#desktop-glsl-shaders). |
| Upscaling fails on large inputs | Check intermediate sizes as well as the final output against `GL_MAX_TEXTURE_SIZE`. |

### After a GPU reset

A pass that runs for seconds can make the driver reset the GPU. The player
then fails with a `PlaybackException` that has `GpuContextLostException` among
its causes, and `UserShaderImageProcessor` throws it directly. Release that
player or processor, create a new one and choose a lighter shader. Other
effects do not revive the old one.

```kotlin
override fun onPlayerError(error: PlaybackException) {
    val gpuReset = generateSequence<Throwable>(error) { it.cause }
        .any { it is GpuContextLostException }
    if (gpuReset) recreatePlayerWithoutShader()
}
```

`onConfigured` runs on the Media3 GL thread. Keep it short and dispatch UI
updates to the main thread. `stats.passes` lists planned passes and their
dimensions. It does not measure GPU time.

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
video frame. See the [compatibility survey](docs/shader-compatibility.md) for
other variants.

## Known limits

- The runtime uses a fixed color conversion for virtual planes. It does not
  select a transfer function based on Media3's `useHdr` flag. Verify HDR
  output independently before shipping a chain.
- `.cube` files are not read; convert them to a `//!TEXTURE` block.
- Hooks targeting only `RGB`, `XYZ` or `ALPHA` are skipped. Virtual luma and chroma planes are reconstructed from
  Media3's RGB frames, so results can differ from mpv's decoder-plane hooks.
- With Media3 1.11.2 and 1.12.0-rc02, calling `setVideoEffects` in about the
  last half second of a clip can freeze the video. Media3's own effects do the
  same. Seek to the start and wait for a frame before changing the effects
  ([androidx/media#3673](https://github.com/androidx/media/issues/3673)).
- Media3 also stops drawing when the output surface is replaced directly by
  another of the same size. Call `clearVideoSurface()` before setting the new one
  ([androidx/media#3674](https://github.com/androidx/media/issues/3674)).
- Passing the reference tests does not guarantee pixel parity for every
  shader or real-time playback at 4K. Measure your chain on target devices.

## Development and tests

The [device tests](src/androidTest/kotlin/com/rinwave/media3/usershader/)
cover bitmap processing, fallback and EGL state. The [oracle cases](src/androidTest/assets/oracle-cases.txt)
specify which shaders are checked against libplacebo reference images and
which are checked for geometry. To regenerate the references, see
[make-fixtures.sh](tools/shader-oracle/make-fixtures.sh).

Run these commands from the repository root.

```bash
./gradlew testDebugUnitTest lintRelease
./gradlew connectedDebugAndroidTest
```

The second command needs a connected Android device or emulator and covers
the actual GL path. The GPU reset tests are skipped by default because they can
freeze the screen for seconds. To include them, add
`-Pandroid.testInstrumentationRunnerArguments.gpuReset=true`.

<details>
<summary>Maintainers · versioning and publishing</summary>

## Versioning

We follow [Semantic Versioning 2.0.0](https://semver.org/) for the public Kotlin
API and documented shader behavior. The library and Sakuro version independently.
The Maven version is `MAJOR.MINOR.PATCH`. Annotated Git tags add a leading `v`.

| Change | Next version from 0.4.1 |
| --- | --- |
| Compatible fix or internal optimization | 0.4.2 |
| Compatible API addition or deprecation | 0.5.0 |
| Breaking change during initial development | 0.5.0 with migration notes |

Version 1.0.0 marks a stable public API. From then on, breaking changes require
a major increment. Reset lower components to zero when increasing a major or
minor component. Never move a published tag or replace an artifact.

Collect pending changes under `## Unreleased` in [CHANGELOG.md](CHANGELOG.md).
For a release, set the Gradle version, rename that section to the exact version
and run `./gradlew verifyReleaseVersion -PreleaseTag=v0.4.1` with the intended tag.
The Central workflow accepts stable numeric versions only. Verify the tagged
commit and publish the GitHub release after Central accepts the upload.

## Publishing

The [Android library workflow](.github/workflows/android.yml) checks pull requests,
main and version tags. It runs JVM tests and release lint, builds the instrumentation
APK and stages the Maven publication. Run the GL tests on a device before release.

For automated publishing, configure the `maven-central` GitHub environment with
`SIGNING_KEY` (ASCII-armored private key), `SIGNING_PASSWORD`, `CENTRAL_USERNAME`
and `CENTRAL_PASSWORD` (the two fields of a Central Portal user token).
Restrict the environment to trusted release tags. Trigger the workflow manually
on the matching tag, e.g. `gh workflow run android.yml --ref v0.4.1 -f release=true`.
This requests **automatic, permanent publication** after validation.
A successful upload records a deployment ID in the job summary. Check the
Central Portal for the final publication status before retrying.

### Local alternative

Verify the namespace `io.github.lindevhard` in the [Central Portal](https://central.sonatype.com/publishing/namespaces).
Publish the OpenPGP public key to a supported keyserver. Load the ASCII-armored
private key into `SIGNING_KEY` and its passphrase into `SIGNING_PASSWORD` via a
secret manager. Run `./gradlew clean testDebugUnitTest centralBundle`, then upload
`build/central.zip` at https://central.sonatype.com/publishing/deployments and
publish after validation. Never commit credentials.

</details>

## License

Starting with 0.1.2, the original code in this repository is licensed under
the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE) for attribution.

The [0.1.0](https://github.com/LinDevHard/media3-usershader/blob/v0.1.0/LICENSE)
and [0.1.1](https://github.com/LinDevHard/media3-usershader/blob/v0.1.1/LICENSE)
releases remain under GPL v3. [Sakuro](https://github.com/LinDevHard/sakuro)
retains its own license.

Third-party materials retain their respective licenses and notices. See
[licenses](licenses/) and the headers in [test resources](src/test/resources/).
The library AAR excludes the test shaders and reference images.
