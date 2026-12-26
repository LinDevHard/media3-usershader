# Media3 output buffer trials

**Keep one output by default.** In these short trials, a larger pool did
not restore ArtCNN playback. Anime4K already met the source cadence and
held output textures longer with each extra buffer.

On 27 December 2026 we played a 24 fps H.264 demo clip at 1280×720 with
2560×1440 direct output. The Pixel 9 Pro XL (Mali-G715, Android 17) ran
capacities 1, 2, 3 on battery. The Xiaomi Pad 6 Pro (Adreno 730, Android 15)
ran 3, 2, 1 while charging. Each case warmed up for 10 seconds and ran
once per capacity with pipeline profiling enabled. Every run reached its
configured peak number of outstanding outputs.

| Shader | GPU | Released fps, 1 / 2 / 3 | Output hold p50 in ms, 1 / 2 / 3 | Graphics MiB, 1 / 2 / 3 |
| --- | --- | --- | --- | --- |
| ArtCNN C4F16 | Mali | 5.07 / 5.20 / 4.80 | 2.73 / 4.17 / 4.39 | 357 / 394 / 415 |
| ArtCNN C4F16 | Adreno | 5.40 / 4.93 / 5.07 | 5.32 / 31.94 / 30.18 | 132 / 132 / 132 |
| Anime4K Upscale CNN x2 S | Mali | 24.20 / 24.20 / 24.19 | 37.70 / 78.60 / 120.56 | 169 / 199 / 229 |
| Anime4K Upscale CNN x2 S | Adreno | 24.09 / 24.19 / 24.19 | 37.19 / 76.56 / 120.21 | 130 / 130 / 130 |

FPS averages the five-second release rates over 15 s for ArtCNN and
10 s for Anime4K. Short windows can count extra releases near boundaries.
Hold time is the last rolling median from shader submission to texture
return. It excludes display scanout. Memory is the median process graphics
counter. Each additional 1440p RGBA16F target costs 28.125 MiB before
driver overhead, even when Android reports unchanged graphics memory.

## Where to look next

With one buffer, ArtCNN submitted about 14.8 graphs/s on Mali and 12.9 on
Adreno over the final ten seconds, well above the rate released for display.
The last rolling GPU medians were 70.48 and 78.53 ms, both beyond the
41.67 ms frame budget. Median estimated queue latency was 136.10 and
150.82 ms respectively. Some fence samples were skipped under load.
These measurements do not identify the exact drop point. Correlate input
timestamps with Media3 release events before tuning the pool further.

See [trial commands](../tools/sustained-playback/README.md#output-buffer-trials).
The default selector's 5% margin favors one buffer for all four cases.

[Follow-up trials](frame-pacing.md) matched individual presentation timestamps
and compared full cadence with sampling frames before ArtCNN.
