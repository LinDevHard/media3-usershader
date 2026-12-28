# Sustained playback

Ten minutes per case, played by ExoPlayer on the display of a Xiaomi Pad 6 Pro (Adreno 730, Android 15)
on 26 December 2026, with the unreleased 0.4.0 in a debug build. The clip is the demo's drawn animation at
24 frames a second in H.264. Every case ran the expected passes at the expected output size, and the graph was never
rebuilt. Mali has no sustained results yet. The short offscreen measurements are in the
[benchmark](performance.md#pixel-9-pro-xl-benchmark) and cannot be compared with these.

The test has since learned to count frames up to the screen and to tell intentional skips from drops.
These runs used the older counts: `fps` is what is now `releasedFps`, and the GPU times of ArtCNN,
which cannot keep up, come from a sample that repeated some measurements and missed others.

A frame has 41.7 ms at 24 frames a second. `Lost` counts the frames that never reached the display, of about 14,400.
GPU times are p50/p95 of the last minute, from fences, so they include gaps between passes and
grow when the GPU lowers its clock. Memory is the graphics memory of the whole process.

These runs predate direct output. See the [separate short comparison](direct-output.md)
for both GPUs. Its timing windows and aggregation differ from this table.

## One to five passes

| Shader | Input | Output | fps | Lost | GPU, ms | Memory, MiB | Battery, °C |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
| Passthrough | 1280×720 | same | 24.0 | 0 | 2.8 / 3.9 | 88 | 37.1 → 35.7 |
| Passthrough | 1920×1080 | same | 24.0 | 1 | 3.7 / 5.0 | 138 | 39.4 → 39.4 |
| Passthrough | 3840×2160 | same | 24.0 | 0 | 7.8 / 10.2 | 413 | 42.9 → 39.7 |
| Blur | 1280×720 | same | 24.0 | 0 | 3.6 / 4.7 | 88 | 35.8 → 35.0 |
| Blur | 1920×1080 | same | 24.0 | 0 | 5.1 / 7.3 | 138 | 39.6 → 38.3 |
| Blur | 3840×2160 | same | 24.0 | 0 | 10.1 / 15.6 | 413 | 39.7 → 39.7 |
| adaptive-sharpen | 1280×720 | same | 24.0 | 0 | 8.9 / 11.2 | 88 | 40.2 → 36.4 |
| adaptive-sharpen | 1920×1080 | same | 24.0 | 0 | 16.9 / 19.3 | 138 | 38.3 → 37.2 |
| adaptive-sharpen | 3840×2160 | same | 24.0 | 0 | 30.1 / 31.5 | 413 | 36.6 → 39.6 |
| Anime4K Upscale CNN x2 S | 1280×720 | 2560×1440 | 24.0 | 0 | 14.5 / 17.0 | 131 | 39.4 → 39.4 |
| Anime4K Upscale CNN x2 S | 1920×1080 | 3840×2160 | 24.0 | 0 | 24.5 / 27.3 | 235 | 35.5 → 35.8 |
| Anime4K Upscale CNN x2 S | 3840×2160 | 7680×4320 | 22.0 | 1223 | 34.2 / 36.7 | 800 | 40.0 → 44.0 |

Most of these cases ran while charging, which heats the battery. The 8K output loses frames from the first
minute although its GPU time fits. The cause is not known.

## Heavier upscalers

From 1280×720 to 2560×1440, on battery.

| Shader | fps | Lost | GPU, ms | Memory, MiB | Battery, °C |
| --- | ---: | ---: | ---: | ---: | ---: |
| RAVU r3 | 24.0 | 0 | 23.7 / 25.9 | 132 | 36.8 → 36.0 |
| CuNNy 2x12 DS | 24.0 | 0 | 29.1 / 32.0 | 132 | 36.0 → 36.8 |
| FSRCNNX x2 8-0-4-1 | 24.0 | 0 | 33.0 / 36.4 | 132 | 35.8 → 36.0 |
| NNEDI3 nns32 win8x4 | 24.0 | 0 | 40.1 / 41.3 | 132 | 36.5 → 40.8 |
| ArtCNN C4F16 | 5.4 | 11147 | 94.7 / 96.4 | 133 | 41.0 → 40.7 |

- NNEDI3 has no time to spare: a longer clip, a warmer room or 25 frames a second may break it.
- ArtCNN C4F16 took 79 ms for the first minute and a half and 95 ms after that. Media3 shows about half of the frames that this
  GPU time would allow.
- Android's thermal status stayed at 0 in every case, so it does not reveal such a slowdown.
- No case lost frame rate over the ten minutes, and graphics memory did not grow in any.

To repeat the runs, see [tools/sustained-playback](../tools/sustained-playback/README.md).
