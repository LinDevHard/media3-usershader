# Starting a shader on Mali and Adreno

On 27 December 2026 we measured how long a graph takes to build on a Pixel 9 Pro XL
(Mali-G715) and a Xiaomi Pad 6 Pro (Adreno 730), and what `ShaderProgramCache` saves.

## Where the time goes

1. The library parses the file, plans the graph and adapts the GLSL.
2. The driver compiles and links every pass.

Android caches the second part for every app. It cannot cache the first, and on Adreno
it often missed after a restart: compiling FSRCNNX again took 124 ms, loading the same
programs from memory 3.

## Restarting the app

Every shader ran in one process, and again in a new one. "Without" still has Android's
own cache. The numbers are milliseconds until the graph is ready, 720p to 1440p, with
pass merging on, in a release build, from two rounds:

| Shader | Mali, without | Mali, with | Adreno, without | Adreno, with |
| --- | ---: | ---: | ---: | ---: |
| FSRCNNX x2 8-0-4-1 | 130 to 141 | 64 to 77 | 156 to 161 | 20 |
| Anime4K x2 S | 53 to 61 | 29 to 31 | 54 to 71 | 8 |
| RAVU r3 | 65 to 82 | 24 to 36 | 60 to 75 | 7 to 8 |
| NNEDI3 nns32 | 149 to 150 | 83 to 113 | 321 to 462 | 20 to 22 |
| ArtCNN C4F16 | 451 to 563 | 130 to 132 | 761 to 2199 | 51 to 68 |
| CuNNy 2x12 DS | 108 to 116 | 74 to 85 | 66 to 76 | 17 to 18 |

The first frame takes another 10 to 520 ms with or without the cache. Later frames take
the same time either way. The six shaders need 34 files with 514 KiB on Mali and 409 KiB
on Adreno.

## The very first start

The cache cannot help here. Building took 0.07 to 1.7 s on Mali and 0.07 to 2.8 s on
Adreno, most for ArtCNN C4F16. Storing the programs cost at most a few milliseconds on
most shaders. Single runs differed by up to 20 % on Mali, in both directions.

## Preparation

Preparing the GLSL also got faster, for everyone. Single runs on Adreno 730 in a release
build, FSRCNNX and ArtCNN with merging:

| Shader | Before, ms | After, ms |
| --- | ---: | ---: |
| FSRCNNX x2 8-0-4-1 | 175 | 65 |
| ArtCNN C4F16 | 221 | 172 |
| RAVU r3 | 64 | 41 |
| NNEDI3 nns32 | 74 | 59 |

The generated GLSL is identical for all 468 surveyed files, for both GPUs. A debuggable
app runs this code several times slower, so measure release builds.

## Repeat it

Run `ProgramCacheDeviceTest#startup` twice with the same new number, `-e startup 12345`.
The second run is the restarted app.
