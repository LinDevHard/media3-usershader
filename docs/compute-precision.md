# Precision of compute passes

`UserShaderGlEffect.computePrecision` replaces the earlier `mixedPrecisionCompute`, which changed the
default precision of the whole shader. In SPIR-V that put `RelaxedPrecision` on the way to a coordinate or
an index in 268 of the 380 surveyed compute shaders that glslang compiles. The new modes do so in none.

| Data | `HIGH` | `MIXED_STORAGE` | `MIXED` |
| --- | --- | --- | --- |
| Coordinates, texture sizes, uniforms, colour conversions | highp | highp | highp |
| Indices | integer | integer | integer |
| Feature maps in workgroup memory | highp | mediump | mediump |
| Feature maps in variables, products with the weights | highp | highp | mediump |
| Sums of a convolution | highp | highp | mediump |

A convolution is a variable that sums at least four products of a literal kernel and a variable. A variable
stays `highp` if it can reach a coordinate, an index, a comparison, `step`, `sign` or an unknown function, if
it leaves its function, or if it comes from a position. Near a threshold even a small rounding error would turn
white into black. So the modes change ArtCNN and CuNNy (except its `-Q` files) and leave RAVU, NNEDI3, FSR and the
HDR tone mappers in the survey exactly as they were.

## Device results

Measured on 27 December 2026. Sum of all passes from 720p to 1440p, average of two runs in opposite order:

| GPU | Shader | `HIGH` | `MIXED_STORAGE` | `MIXED` |
| --- | --- | ---: | ---: | ---: |
| Mali-G715 | ArtCNN C4F16 | 71.3 ms | 60.9 ms | 34.0 ms |
| Mali-G715 | CuNNy 2x12 DS | 26.1 ms | 19.4 ms | 12.3 ms |
| Adreno 730 | ArtCNN C4F16 | 81.4 ms | 84.7 ms | 75.9 ms |
| Adreno 730 | CuNNy 2x12 DS | 20.7 and 29.4 ms | 21.4 ms | 33.0 ms |

Difference to `HIGH` in steps of 255, mean / maximum, for a 640x360 video frame and a picture of one-pixel
lines and gradients:

| GPU | Shader | Storage, video | Storage, lines | `MIXED`, video | `MIXED`, lines |
| --- | --- | ---: | ---: | ---: | ---: |
| Mali-G715 | ArtCNN C4F16 | 0.005 / 0.25 | 0.014 / 0.25 | 0.157 / 1.62 | 0.240 / 3.42 |
| Mali-G715 | CuNNy fast DS | 0 / 0 | 0 / 0 | 0.009 / 0.62 | 0.064 / 1.56 |
| Mali-G715 | CuNNy 2x12 DS | 0 / 0 | 0 / 0 | 0.008 / 0.50 | 0.072 / 1.06 |
| Adreno 730 | ArtCNN C4F16 | 0 / 0 | 0 / 0 | 0.110 / 1.00 | 0.159 / 1.94 |
| Adreno 730 | CuNNy fast DS | 0 / 0 | 0 / 0 | 0.014 / 0.75 | 0.062 / 1.12 |
| Adreno 730 | CuNNy 2x12 DS | 0 / 0 | 0 / 0 | 0.012 / 0.50 | 0.070 / 1.18 |

On Mali, `MIXED_STORAGE` is a gain at almost no cost and `MIXED` halves the time. On Adreno 730 neither is
worth it for CuNNy, and ArtCNN gains about 7 % with `MIXED`. The default stays `HIGH`.

## Why sums are not `highp` on their own

`mediump` features with `highp` sums looked like the careful choice, with a maximum error of 0.8. On Mali-G715
it took 202 ms for ArtCNN, almost three times as long as `highp`. The cause is unknown: Arm's compiler
predicts the opposite, see below. CuNNy still gained, 20.4 instead of 27.4 ms. On Adreno 730 one CuNNy 2x12 comparison was broken
in that variant (error 259). We did not find out whether the variant or a one-off driver fault caused it. Seven
runs of the final modes were clean. A convolution is therefore lowered as a whole or not at all.

## Static cost on Mali-G715

From [malioc.py](../tools/shader-precision/README.md) with Mali Offline Compiler 2026.7, driver r56p1. Cycles are
those of the busiest unit on the longest path, load/store in every row. Spill is bytes of registers per thread.

| Pass | Mode | Spill | 16-bit arithmetic | Arithmetic cycles | Cycles |
| --- | --- | ---: | ---: | ---: | ---: |
| ArtCNN C4F16, Conv2D-1 to 5 | `HIGH` | 576 | 0 % | 37.1 | 430 |
| | `MIXED_STORAGE` | 216 | 0 % | 36.0 | 191 |
| | `MIXED` | 176 | 100 % | 18.2 | 136 |
| | `highp` sums (rejected) | 364 | 66 % | 22.7 | 271 |
| CuNNy 2x12 DS, conv1 | `HIGH` | 456 | 0 % | 19.8 | 268 |
| | `MIXED_STORAGE` | 4 | 0 % | 19.7 | 38 |
| | `MIXED` | 0 | 100 % | 9.9 | 36 |

The order of the three modes matches the phone. The size does not: `HIGH` to `MIXED` is 3.2 times in cycles and
about 2.4 times on the device for these ArtCNN passes. For the rejected variant even the direction is wrong. Use the report to find
spilling and regressions, and a device to decide.

ArtCNN still spills in every mode. The next section shows an attempt to reduce that.

## Splitting ArtCNN by result (rejected)

An invocation of Conv2D-1 to 5 computes four results at once from features in `shared` memory. The experiment
gave each result to its own invocation: a workgroup of 16x8 with one `switch` branch per result, which reads
its 36 inputs from the texture and uses no `shared` memory. In `MIXED`, the compiler reported 32 bytes of spill
instead of 176 and predicted a speedup of up to 3.4 times. Both GPUs became slower.

Sum of all passes from 720p to 1440p in `MIXED`, average of two short runs in opposite order:

| GPU | Original | Split | Change |
| --- | ---: | ---: | ---: |
| Mali-G715 | 37.21 ms | 47.75 ms | +28.3 % |
| Adreno 730 | 74.38 ms | 124.80 ms | +67.8 % |

The picture was the same: a maximum RGB difference of 0 in `HIGH` and `MIXED` on both GPUs, for two synthetic
images of 161x91 and 640x360. Likely causes are the additional texture reads, the branch and the loss of
features shared between invocations. We did not measure them separately. ArtCNN therefore stays as it is, and
less spilling alone is no reason to expect a faster pass.

## Repeat

```bash
./gradlew :assembleDebugAndroidTest
adb -s SERIAL install -r -t build/outputs/apk/androidTest/debug/media3-usershader-debug-androidTest.apk
adb -s SERIAL shell am instrument -w -r -e class com.rinwave.media3.usershader.ComputePrecisionTest \
  com.rinwave.media3.usershader.test/androidx.test.runner.AndroidJUnitRunner
adb -s SERIAL shell am instrument -w -r -e class com.rinwave.media3.usershader.ShaderBenchmark#passes \
  -e shader /data/local/tmp/ArtCNN_C4F16.glsl -e height 720 -e precision mixed \
  com.rinwave.media3.usershader.test/androidx.test.runner.AndroidJUnitRunner
```

[Checks without a device](../tools/shader-precision/README.md) cover coordinates, conditions and, with Arm's compiler, registers and cycles.
