# Shader precision checks

`ComputePrecision` lowers the convolutions of compute passes. These tools check the shaders that
the library generates, without a device. Both read a dump with one directory per mode:

```bash
COMPUTE_DUMP_DIR=build/shader-precision ./gradlew :testDebugUnitTest --rerun --tests '*ConvolutionPrecisionTest'
```

`COMPUTE_DUMP_SOURCES=build/shader-survey/corpus` adds the shaders of the [survey](../shader-survey/README.md).

## Coordinates and conditions

```bash
tools/shader-precision/coordinates_test.py
tools/shader-precision/coordinates.py build/shader-precision
```

Needs `glslangValidator` and `spirv-dis`. It follows every texture coordinate, image position, index and
condition backwards through the SPIR-V, and the arguments of functions with a jump such as `step`. It fails if a mode puts `RelaxedPrecision` on that way where `high` does not.
Shaders that glslang rejects in every mode are counted and skipped. CI runs this for the test shaders.
`coordinates_test.py` checks the check itself on small shaders with a threshold.

## Mali Offline Compiler

```bash
MALIOC=/path/to/malioc tools/shader-precision/malioc.py build/shader-precision --json build/malioc.json
```

Prints work registers, the bytes spilled to the stack, the share of 16-bit arithmetic and the cycles per hardware unit for
Mali-G715, or another `--core`. It fails when a mode makes a pass spill more or cost 5 % more than `high`.
`malioc` is part of [Arm Performance Studio](https://developer.arm.com/Tools%20and%20Software/Arm%20Performance%20Studio).

Tested with version 2026.7 on macOS. On an Apple Silicon Mac the disk image needs no installation: copy its folder
`mali_offline_compiler` and keep `license_terms` next to it.

CI runs it when the repository has the variables `MALIOC_ARCHIVE_URL`, a `.tgz` of Arm Performance Studio
for Linux x86-64, and `MALIOC_ARCHIVE_SHA256`. Setting them means accepting [Arm's licence](https://support.arm.com/documentation/109779/latest/)
for CI. Update both together. The compiler is cached, and the report is kept as the artifact `malioc`.

The numbers are estimates of one shader core, and once pointed the wrong way. Decide with [device timings](../../docs/compute-precision.md).
