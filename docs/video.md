# Video

The [quick start](../README.md#video) attaches a shader to a player. This page covers what else
`UserShaderGlEffect` does during playback.

## Changing effects

Call `player.setVideoEffects` on the player's application thread, the first time **before
the first `player.prepare()`**. To start without a shader, call
`player.setVideoEffects(emptyList())` before preparing. You can then replace
the effects during playback. Each call replaces the entire list, so include
any other effects you want to keep. See [ExoPlayer.setVideoEffects](https://developer.android.com/reference/androidx/media3/exoplayer/ExoPlayer#setVideoEffects(java.util.List)).

## Before and after (0.2.0)

Given a `UserShaderGlEffect` named `effect`, set the comparison before preparing the player.

```kotlin
val split = java.util.concurrent.atomic.AtomicInteger(50)
player.setVideoEffects(listOf(effect.withComparison { split.get() / 100f }))
// In a slider callback, change the percentage of the original frame.
split.set(30)
```

The GL thread reads the fraction on each rendered frame without rebuilding
the graph. Zero shows only the processed frame, one shows only the original.
A paused player needs a new frame to display changes.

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

## Direct output (0.4.0)

The last pass of an SDR video graph writes straight into the Media3 frame when
it can. This saves one full-frame copy and, in most graphs, the memory of the
largest target. In our [1080p to 4K Anime4K comparison](direct-output.md),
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

## Frame pacing (experimental)

Set it before creating the GL program. It is off by default.

```kotlin
effect.framePacing = FramePacing.Adaptive(sourceFps = 24.0)
// Alternatively, use FramePacing.Fixed(2) for predictable half cadence.
```

Use it only for playback where dropping frames is acceptable. Supply the
actual source rate and playback speed. Adaptive pacing keeps every frame
without native fence timing. Inspect `diagnostics.frameStride` and
`diagnostics.skippedByPacing` since the last reset. `diagnostics.frameCounts`
has the received, skipped and drawn frames since the last configuration.

[Pacing measurements and limitations](frame-pacing.md). On the 24 fps demo,
adaptive pacing reached about 12 releases/s on both devices. Strides 3
and 4 release every drawn frame too, but look like 8 and 6 fps, so `maxStride` is 2
by default.

A player that keeps playing without a surface, for example in the background,
still runs the shader for every frame and shows none of them. Pause it, or
disable the video track, to save the battery.

## Output buffering (experimental)

`effect.outputBufferCount` defaults to 1. Set it to 1, 2 or 3 before
preparing the player. Media3 fixes capacity when it creates the GL program.
Changes apply to the next program, including comparison mode. Each extra
RGBA16F output costs about 28.1 MiB at 2560×1440 or 63.3 MiB at 4K, outside
`maxGraphBytes`. Larger pools can extend output hold times.

Use [matched trials](../tools/sustained-playback/README.md#output-buffer-trials)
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
rebuild an active graph. [Device results](output-buffering.md).
