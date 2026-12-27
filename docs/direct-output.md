# Direct output on Mali and Adreno

On 26 December 2026 we compared the default direct path with a separate
presentation pass in the 0.4.0 debug build. Both kept up with 24 fps.
Direct output saved graphics memory on the Pixel and reduced GPU time on
the Xiaomi. The pictures first differed on Adreno. Since 27 December, with an
[exact copy](#the-cause-was-the-copy), they agree on both GPUs.

## Playback

ExoPlayer played the same H.264 demo clip at 1920×1080. Anime4K Upscale CNN
x2 S ran five passes and produced 3840×2160 frames. Each device ran each
mode twice, reversing the order for the second pair. The Pixel started
with a copy and the Xiaomi started with direct output. Each run had 10 s
of warm-up and 20 s of measurement.

| Device | Mode | GPU p50 (ms) | GPU p95 (ms) | Process graphics (MiB) | Estimated lost frames |
| --- | --- | ---: | ---: | ---: | ---: |
| Pixel 9 Pro XL · Mali-G715 · Android 17 | Copy | 19.03 | 25.32 | 404 | 0 |
| Pixel 9 Pro XL · Mali-G715 · Android 17 | Direct | 18.88 | 26.50 | 339 | 1 |
| Xiaomi Pad 6 Pro · Adreno 730 · Android 15 | Copy | 24.91 | 27.55 | 234 | 0 |
| Xiaomi Pad 6 Pro · Adreno 730 · Android 15 | Direct | 22.06 | 24.16 | 234 | 0 |

Each GPU column gives the median of eight five-second slice percentiles
from fences. Media3 reported zero dropped frames throughout. The separate
loss estimate compares releases with the expected clip cadence per slice,
so a boundary can affect the count. The runs measure playback at the source
rate. They do not establish peak FPS or [ten-minute stability](sustained-playback.md).

- **Mali** saved 65 MiB in Android's process graphics counter. Median GPU
  time changed by less than 1%, while p95 increased by 4.7%.
- **Adreno** reduced median GPU time by 11.4% and p95 by 12.3%.
  The process graphics counter showed no change.

### Graph storage and traffic

| Quantity for this graph | Copy | Direct |
| --- | ---: | ---: |
| Planned intermediate storage | 94.92 MiB | 31.64 MiB |
| Logical intermediate traffic per frame | 253.13 MiB | 126.56 MiB |
| Logical traffic at 24 fps | 5.93 GiB/s | 2.97 GiB/s |

Omitting the 3840×2160 RGBA16F target saves 63.28 MiB in this plan.
It also removes a full write and read per frame. These estimates exclude
Media3 input and output. Hardware traffic depends on caches and compression.
Other graphs may reuse a target that earlier passes still need.

The copy in these runs still used a filtered read. The runs below use the exact copy.

### Ten minutes on Adreno

The same shader and clip on the Xiaomi on 27 December 2026, ten minutes per mode, direct
output first, while charging:

| Mode | GPU p50 (ms) | GPU p95 (ms) | Shown fps | Unexpected drops | Process graphics (MiB) | Battery (°C) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Direct | 21.73 | 23.92 | 24.0 | 1 | 234 | 37.1 → 37.7 |
| Copy | 25.05 | 27.57 | 24.0 | 1 | 235 | 37.8 → 38.1 |

GPU columns give the median of ten one-minute slices. Direct output took 13% less time
at both percentiles. Neither mode slowed down or gained memory over the ten minutes, and
the thermal status stayed at 0. Each mode ran once. Mali has not been measured this way.

## Image comparison

We read back floating-point RGBA values from both paths. A pixel counts once
if any channel differs by more than 0.002. The inputs were the 161×91
gradient and checkerboard from `DirectOutputTest` and a demo frame at five
seconds scaled to 640×360. The first two shaders double both dimensions.

**Mali-G715** returned identical values for all four shaders on both inputs.
The table shows **Adreno 730** only, with the old filtered copy. Maxima are absolute channel differences.

| Shader | Synthetic pixels over tolerance | Max | Demo pixels over tolerance | Max |
| --- | ---: | ---: | ---: | ---: |
| Anime4K Upscale CNN x2 S | 16 / 58,604 | 0.002441 | 0 / 921,600 | 0.001953 |
| FSRCNNX x2 8-0-4-1 | 0 / 58,604 | 0.001465 | 0 / 921,600 | 0.001953 |
| KrigBilateral | 556 / 14,651 | 0.008789 | 0 / 230,400 | 0.001953 |
| adaptive-sharpen | 659 / 14,651 | 0.006836 | 35 / 230,400 | 0.002930 |

The stock test stopped at Anime4K on Adreno. A separate diagnostic run
continued through all shaders and both inputs, repeating each comparison.
The counts repeated, copy versus copy matched exactly, and alpha stayed
within tolerance. The demo frame and per-shader counts came from that
additional run. The checked-in test covers the synthetic input.

### The cause was the copy

The copy has the size of the frame, but it read the frame with linear
filtering. On Adreno 730 that mixed in a little of the neighbouring pixels.
The copy now fetches exact pixels with `texelFetch`.

With this change `DirectOutputTest` passes on both GPUs: no value of the four
shaders differs by more than 0.002 on the synthetic input. The demo frame was
not compared again. Copied pictures on Adreno also came closer to libplacebo:
the bicubic and Lanczos scalers at 1.5x differ by at most 1 step of 255
instead of 3.

See [run instructions](../tools/sustained-playback/README.md#compare-direct-output)
and the [roadmap](../ROADMAP.md) for follow-up work.
