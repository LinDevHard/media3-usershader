# Packing luma on Mali and Adreno

On 27 December 2026 we compared packed and separate luma on a Pixel 9 Pro XL
(Mali-G715) and a Xiaomi Pad 6 Pro (Adreno 730). `diagnostics.lumaPackingEnabled`
controls it and is **on by default**, because the picture does not change.

## What gets packed

The last pass of CuNNy, and the only one of RAVU-Lite, computes a 2x2 block of luma per invocation and stores it as four
RGBA16F texels with one useful channel each. The library stores the four values in one
texel, and `<merge-planes>` picks the channel by the position of the pixel.

The pass stays as it is unless its source proves that every invocation writes exactly
its own block, that nothing depends on the size of the target, and that only
`<merge-planes>` reads the result. The position of the stores must keep its first value:
a macro, brackets or an `inout` argument that might change it rule packing out.
If the driver rejects the packed pass, the original one runs.

A graph can also have a free texture of the full size that the last pass would reuse.
Packing then costs memory, so the library plans both graphs and packs only if the total
does not grow. CuNNy 4x16 DS and SOFT stay separate for this reason: at 720p they would
need 72 MiB instead of 65.

## Memory and time

Planned intermediate textures and logical traffic from 720p to 1440p with direct output:

| Shader | Memory, MiB | Traffic per frame, MiB |
| --- | ---: | ---: |
| CuNNy fast DS | 93.2 → 72.1 | 207.4 → 165.2 |
| CuNNy 2x12 DS | 79.1 → 58.0 | 221.5 → 179.3 |
| RAVU-Lite r3 | 36.9 → 15.8 | 73.8 → 31.6 |

From 1080p to 4K all three save 47.5 MiB. These are estimates of the plan. We did not
measure the memory of the process or the traffic of the hardware.

Offscreen time from 1080p to 4K, 20 pairs of eight frames with the order alternating:

| Shader | Mali-G715, ms | Adreno 730, ms |
| --- | ---: | ---: |
| CuNNy fast DS | 44.1 → 41.4, −5.7 % | 30.0 → 28.9, −3.5 % |
| CuNNy 2x12 DS | 55.5 → 53.5, −3.5 % | 38.9 → 37.4, −4.0 % |
| RAVU-Lite r3 | 16.9 → 10.4, −38 % | 9.2 → 7.5, −20 % |

The percentages are medians of paired ratios. RAVU-Lite gains the most because it is a
single light pass, so storing the result is a large part of its work. We have not
compared long playback or power use.

## Picture

All 18 CuNNy variants without `-Q` return the same floating-point values with and without
packing, on both devices, with and without `passMergingEnabled`. The input was 161x91
noise. The `-Q` variants do not compile on either device. A device test compares both
modes of the two bundled variants and RAVU-Lite r3 on a gradient, also without a
difference.

This needed a change to `<merge-planes>`. It read luma with a filter at the centre of the
texel, and Adreno misses the centre a little. On a checkerboard of single pixels the
filter alone changed channels by up to 0.007. The pass now reads the texel directly. On
Adreno all eleven active libplacebo cases of CuNNy and ArtCNN got closer to the
reference, for example 0.205 → 0.199 mean steps for CuNNy 2x12 DS on the checkerboard.
Mali returned the same values either way for these shaders.
