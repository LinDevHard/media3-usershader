# Narrow targets on Mali and Adreno

On 28 December 2026 we compared narrow and wide intermediate textures on a Pixel 9 Pro XL
(Mali-G715) and a Xiaomi Pad 6 Pro (Adreno 730). `diagnostics.narrowTargetsEnabled`
controls them and is **on by default**, because the picture does not change.

## What gets narrow

| Format | Bytes per pixel | One 4K texture |
| --- | ---: | ---: |
| RGBA16F | 8 | 63.3 MiB |
| RG16F | 4 | 31.6 MiB |
| R16F | 2 | 15.8 MiB |

The target of a fragment pass gets `R16F` or `RG16F` if one of these is certain from the source:

- Every pass that reads it uses only the first one or two channels, as in `LUMA_tex(p).x`,
  `float(LUMA_texOff(0))`, `A_tex(p).xy` or `A_gather(p, 0)`. Reads inside macros count too.
- The pass returns `vec4(x, 0.0, 0.0, 1.0)` or `vec4(x, y, 0.0, 1.0)`. OpenGL ES gives the
  same constants for channels that a texture does not have. Every `hook()` in the source counts, whichever
  preprocessor branch it is in.

Everything unclear keeps four channels: a sampler passed to a function, a macro that could
replace a swizzle, pasted names, or a preprocessor directive in the middle of a read. The same goes for a
`hook()` that a macro declares, such as `COLOR hook()`, and for branches that do not close the brackets they
open. These stay wide too:

- results of compute passes, because ES 3.1 has no `r16f` or `rg16f` images;
- the frame that is shown;
- everything, if the GPU cannot render to these formats. The library tries it at every configuration,
  and `optimizationRefusals` then says so.

`//!COMPONENTS` is not used as a proof, because a shader may declare fewer channels than it reads.

A narrow texture cannot be reused for a wide result. Where that would make the graph larger, single
targets go back to `RGBA16F`, so the plan never needs more memory than before.

## Memory and time

From 1080p to 4K with direct output. Time is measured offscreen, 20 pairs of eight frames with the order
alternating, and the percentages are medians of paired ratios:

| Shader | Memory, MiB | Mali-G715, ms | Adreno 730, ms |
| --- | ---: | ---: | ---: |
| Anime4K Clamp Highlights | 31.6 → 7.9 | 1.52 → 1.21, −20.6 % | 0.93 → 0.81, −12.7 % |
| CAS | 35.6 → 9.9 | 1.76 → 1.45, −18.0 % | 2.54 → 2.23, −12.8 % |
| ravu-lite-r4 | 98.9 → 37.6 | 9.00 → 6.79, −24.7 % | 9.66 → 8.65, −10.2 % |
| ravu-r3 | 130.5 → 69.2 | 13.06 → 9.75, −25.4 % | 11.61 → 9.61, −17.0 % |
| KrigBilateral | 47.5 → 19.8 | 6.95 → 6.64, −4.6 % | 6.53 → 5.94, −8.9 % |
| FSRCNNX x2 8-0-4-1 | 162.2 → 116.7 | 31.57 → 29.06, −8.0 % | 22.51 → 22.07, −1.9 % |
| nnedi3-nns32-win8x4 | 162.2 → 100.9 | 133.05 → 132.46, −0.4 % | 30.98 → 29.95, −3.2 % |
| CuNNy 2x12 DS | 130.5 → 116.7 | 49.54 → 48.94, −1.0 % | 33.70 → 33.73, +0.1 % |

With `passMergingEnabled`, the last target of FSRCNNX is gone already. Narrow targets then save only
2 MiB there and no time.

Of the 454 surveyed files that can be planned, 194 need less memory and none needs more. ArtCNN C4F16 saves
only 2 of 210 MiB, because nearly all of its passes are compute. These are estimates of the plan. We
did not measure the memory of the process, long playback or power use.

## Picture

All 467 surveyed files return the same floating-point values with narrow and wide targets, on both devices.
About 150 of them have a narrow target, about 100 do not run on these devices, and 2 are rejected before that. The 106 files that
`passMergingEnabled` changes also match with it. The input was a 320x180 gradient with hard edges.

Two files add random grain and differ between any two runs. With a fixed `random` they match too.

## Repeat

```bash
./gradlew :assembleDebugAndroidTest
adb push <folder with shaders> /data/local/tmp/narrow
adb shell am instrument -w -r -e class com.rinwave.media3.usershader.NarrowTargetsDeviceTest#corpus \
  -e corpus /data/local/tmp/narrow com.rinwave.media3.usershader.test/androidx.test.runner.AndroidJUnitRunner
```

`#time` with `-e time <file on the device,…>` measures the time. `-e merging true` turns merging on.
