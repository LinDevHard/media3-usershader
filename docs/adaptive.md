# Automatic shader choice (0.4.0)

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
effect.programCache = programCache // recommended, see "Faster repeated starts"

// Optional, on a worker thread before playback
effect.prepare(context, inputWidth = 1280, inputHeight = 720)

player.setVideoEffects(listOf(effect))
```

The disk cache is described in [faster repeated starts](performance.md#faster-repeated-starts-040).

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
  a [timing method](performance.md#gpu-profiling-and-memory-budget-020-fence-timing-since-030) react to heat only.

## Several precisions of one shader

**Next version.** A candidate may name the [compute precisions](compute-precision.md) that you accept for it, the best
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

## Returning to the heavier shader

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
for as long as its [start](startup.md) takes, so set `programCache`.

## What playback adds to a profile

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
