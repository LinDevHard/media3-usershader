# Merging fragment passes on Mali and Adreno

On 27 December 2026 we compared merged and separate passes on a Pixel 9 Pro XL
(Mali-G715) and a Xiaomi Pad 6 Pro (Adreno 730). `diagnostics.passMergingEnabled`
turns merging on. **It stays off by default** because ten surveyed shaders exceed our
0.002 channel tolerance on Adreno.

## What gets merged

- Passes in a row that share an input write two targets in one draw.
- A pass that reads an earlier one only at its own pixel gets the value directly.

One draw covers up to four passes and two targets. Passes stay separate unless the
source proves that this is safe. Two limits keep heavy shaders apart, because a
shader that runs out of registers loses more than merging saves:

- 50 texture reads in one draw, or 72 on Adreno. Without a limit, Anime4K x2 UL took
  3.8 times as long on Adreno. With 72 on Mali, Anime4K Restore L got 9 % slower.
- 16 texels kept in variables. RAVU keeps 32 to 128 and took up to three times as long
  on Mali.

If the driver rejects a merged pass, the original ones run instead.

## Time

Offscreen at 1080p in, 4K out where the shader doubles the size. The median of 30
pairs of frames, with the order alternating:

| Shader | Draws, Mali | Mali-G715, ms | Draws, Adreno | Adreno 730, ms |
| --- | ---: | ---: | ---: | ---: |
| FSRCNNX x2 8-0-4-1 | 17 → 9 | 33.8 → 27.2, −19 % | 17 → 9 | 36.8 → 27.0, −28 % |
| FSRCNNX x2 16-0-4-1 | 29 → 24 | 163.4 → 157.3, −3 % | 29 → 16 | 140.6 → 99.1, −29 % |
| Anime4K x2 VL | 18 → 17 | 87.5 → 85.4, −2 % | 18 → 10 | 72.1 → 62.0, −14 % |
| Anime4K GAN x2 M | 23 → 16 | 117.0 → 106.1, −9 % | 23 → 12 | 90.4 → 69.8, −22 % |
| Guided filter | 31 → 27 | 7.9 → 6.8, −8 % | 31 → 27 | 21.8 → 18.6, −14 % |

The percentages are medians of paired ratios. FSRCNNX x2 8-0-4-1 also plans 98 MiB
instead of 162. ACNet F8B4 is the exception we know of: 3 to 5 % slower on Mali and
12 to 14 % faster on Adreno.

Building the graph took up to twice as long on Mali and up to 1.8 times on Adreno, for
example 290 → 590 ms for Anime4K x2 VL. The driver may cache programs, so treat these
single measurements as a rough guide.

## Playback

FSRCNNX x2 8-0-4-1 from 720p to 1440p for 15 s at 24 fps, without dropped frames in
either mode:

| | Mali, separate | Mali, merged | Adreno, separate | Adreno, merged |
| --- | ---: | ---: | ---: | ---: |
| Median GPU time, ms | 19.5 to 20.0 | 19.6 to 21.4 | 29.1 to 30.8 | 24.4 to 27.1 |
| Graphics memory, MiB | 236 | 204 | 132 | 131 |

Mali shows no gain in time here. It met 24 fps in both modes, so a lower GPU clock
probably used up the saving; we did not record clocks.

## Picture

We ran the 97 surveyed shaders that merging can apply to on a synthetic picture, both
ways through the copy path.

- **Mali:** two exceed 0.002: Anime4K DTD x2 by up to 0.004, and kGrainFactory, whose
  grain differs between any two runs.
- **Adreno:** eleven exceed it. Besides kGrainFactory these are Anime4K DTD x2, GAN x2 S
  and M, four guided filters, two Fast Guided filters (up to 0.017) and hdr-toys bt2446c.
  We have not found the cause. It looks like rounding: the same source, compiled together.

All 70 libplacebo reference tests pass on both GPUs with merging on and off. A survey of
467 shaders against libplacebo, made before the limits when more passes were merged,
gave every shader the same verdict in both modes.

## Repeat it

```bash
tools/shader-survey/survey.py run SERIAL merged --merging
MERGING=1 tools/sustained-playback/run.sh SERIAL 15 fsrcnnx-720
```

`PassMergingDeviceTest` compares pictures with `-e corpus FOLDER` and times shaders with
`-e time FILE,FILE -e height 1080`.
