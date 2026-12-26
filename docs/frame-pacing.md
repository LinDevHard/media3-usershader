# Frame pacing before ArtCNN

The [buffer trials](output-buffering.md) showed that ArtCNN submitted more
frames than Media3 released. On 27 December 2026 we matched presentation
timestamps at shader input, output and ExoPlayer's video metadata callback.
We also tracked texture returns by framebuffer. The Android test used the
24 fps 720p demo, ArtCNN C4F16, direct 1440p output, one output texture
and pipeline profiling. No production playback policy changed.

## Ten-second trials after ten seconds of warm-up

| GPU | Input policy | Releases/s | Matched / returned | GPU queue p50 (ms) |
| --- | --- | ---: | ---: | ---: |
| Mali-G715 | All frames | 4.73 | 47 / 145 | 137.07 |
| Mali-G715 | Every second frame | 11.95 | 120 / 120 | 1.58 |
| Mali-G715 | Every third frame | 7.99 | 80 / 80 | 1.64 |
| Adreno 730 | All frames | 5.34 | 53 / 128 | 152.49 |
| Adreno 730 | Every second frame | 12.01 | 121 / 121 | 0.97 |
| Adreno 730 | Every third frame | 8.01 | 80 / 80 | 0.89 |

Releases/s counts metadata callbacks during the timed window. The matched
fraction uses inputs submitted during that window whose outputs had already
been returned by its end. These cohorts can differ by a frame. Queue time
is the final rolling fence estimate. No measurement confirms panel scanout.

At full cadence, outputs without a matching callback were held for a median
1.85 ms on Pixel 9 Pro XL and 2.44 ms on Xiaomi Pad 6 Pro. Matched outputs
were held for 69.13 and 75.46 ms respectively. The missing callbacks follow
shader submission. The test cannot identify which internal Media3 decision
caused each omission.

[Reproduce the trials](../tools/sustained-playback/README.md#match-shader-outputs-to-media3-release-callbacks).

## Forty-second repeat at half cadence

Pixel released 12.02 fps (486/486 returned outputs matched), Xiaomi 12.01 fps
(485/485). Final rolling graph p50/p95 was 71.58/78.87 ms and 79.97/81.63 ms,
respectively. At 12 fps the budget is 83.33 ms. Xiaomi has little headroom
if the GPU slows down. A longer thermal run is still needed.

For this clip the test places `FrameDropEffect.createSimpleFrameDropEffect(24f, 12f)`
before the shader. It deliberately sacrifices half the source frames. It does
not speed up the shader itself. Prefer a lighter shader when full cadence matters.

## Adaptive pacing and mixed precision

The internal pacer starts at full cadence. Each window of 20 valid graph
fence samples uses the second slowest sample (p95) to choose a stride,
capped at 2 by default. Recovery needs three windows with 10% spare time
at the next faster cadence. Selection uses input PTS so a gap can satisfy
the interval. Flush and stream end discard the window and skip count.

The `mediump` rows below used `mixedPrecisionCompute`, which lowered the whole
shader. [`computePrecision`](compute-precision.md) has replaced it.

Same clip and pipeline, ten measured seconds after warm-up. GPU values
are the last reported rolling percentiles. Releases use metadata callbacks.

| GPU | Compute default | Releases/s | Matched / returned | GPU p50 / p95 ms |
| --- | --- | ---: | ---: | ---: |
| Mali-G715 | highp | 12.03 | 121 / 121 | 71.73 / 80.79 |
| Mali-G715 | mediump | 11.94 | 120 / 120 | 43.37 / 45.61 |
| Adreno 730 | highp | 12.07 | 121 / 121 | 79.44 / 81.49 |
| Adreno 730 | mediump | 11.94 | 120 / 120 | 72.28 / 73.57 |

Earlier 20-second trials allowing strides up to 4 lost their callbacks. That
was [not caused by the stride](#lost-callbacks-were-a-lost-surface).

A test since replaced by ComputePrecisionTest compared ArtCNN on a 161×91
gradient. Mean / maximum absolute RGB errors in 255-scale units were 0.203 / 1.494 on Mali and 0.179 / 1.868 on Adreno.
This small synthetic check cannot establish quality at video resolutions.
Both options remain disabled by default.

## From the clip to the screen

Fifteen seconds of the same ArtCNN clip on 27 December 2026, counted up to SurfaceFlinger. Frames per second:

| GPU | Pacing | Source | Shader input | Drawn | Released | Shown | Skipped on purpose | Dropped |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Mali-G715 | Original | 24.0 | 14.5 | 14.5 | 6.1 | 6.1 | 0 | 283 |
| Mali-G715 | Adaptive | 24.0 | 24.0 | 12.0 | 12.0 | 12.0 | 190 | 0 |
| Adreno 730 | Original | 24.0 | 12.4 | 12.4 | 5.4 | 5.2 | 0 | 297 |
| Adreno 730 | Adaptive | 24.0 | 24.1 | 12.0 | 12.0 | 12.0 | 186 | 0 |

Without pacing, more than half of the dropped frames never reach the shader. The GPU draws the others
for nothing, because Media3 does not release them in time. The screen loses almost no released frame.
[What the counts mean](../tools/sustained-playback/README.md).

## Lost callbacks were a lost surface

Four of the 16 timeline logs stop reporting releases while the shader goes on: strides 3 and 4 on
Adreno, 3 and 2 on Mali. In all four the device's usage log shows that the test's activity left the
screen for the launcher and a game, at the second of the last callback.

Without an output surface Media3 skips every frame when it is due. It calls
`VideoFrameMetadataListener` just before it renders a frame, so skipped frames give no callback.
The shader still draws all of them.

We checked both halves on 27 December 2026, 20 seconds each, 25 at 1080p:

| Case | GPU | Drawn/s | Released/s | Shown/s |
| --- | --- | ---: | ---: | ---: |
| ArtCNN 720p, stride 3 | Mali-G715 | 8.0 | 8.0 | 8.0 |
| ArtCNN 720p, stride 3 | Adreno 730 | 8.0 | 8.0 | 8.0 |
| ArtCNN 720p, stride 4 | Mali-G715 | 6.0 | 6.0 | 6.0 |
| ArtCNN 720p, stride 4 | Adreno 730 | 6.0 | 6.0 | 6.0 |
| ArtCNN 1080p, adaptive up to 4 | Adreno 730 | 5.7 | 5.2 | 5.1 |
| ArtCNN 1080p, adaptive up to 4 | Mali-G715 | 6.0 | 6.0 | 6.0 |
| Anime4K 720p, every frame, after pressing Home | Mali-G715 | 24.0 | 0 | 0 |
| Anime4K 720p, every frame, after pressing Home | Adreno 730 | 23.9 | 0 | 0 |

Pressing Home also freed the surface's buffers, as in the old logs: graphics memory fell from 160 to
80 MiB on Mali and from 130 to 30 MiB on Adreno. At 1080p ArtCNN
is too slow for stride 4 on Adreno, so some frames are still dropped there.

The playback test now fails when the video loses its surface.
