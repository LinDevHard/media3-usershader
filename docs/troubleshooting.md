# Troubleshooting

For imported files, call `UserShaderValidator.check(source, gpu)` before
parsing, or check the merged document before playback. Obtain `gpu` with
`GpuCapabilities.probe()` on a worker thread. A null result leaves device
support unknown. Catch `UserShaderException` when parsing malformed files.

`check` does not compile GLSL. To catch errors that only the GPU driver
reports, call `UserShaderValidator.checkOnDevice(source)` on a worker thread
when the user imports a file. It compiles every pass active between 0.25× and
4× scale and returns the pass name with the driver's message. Large neural
networks can take tens of seconds.

| Symptom | What to check |
| --- | --- |
| `ShaderCheck.Invalid` | Inspect `reason` for malformed directives, missing bindings or hooks that never fire. |
| `ShaderCheck.Unsupported` | The probe found missing GPU features, or `checkOnDevice` got a compiler error; `reason` has the details. Try a fragment-only chain on ES 3.0. |
| `ShaderCheck.Ok` but unchanged output | Validation plans at a nominal size. Check actual `targetSize`, conditional passes and `stats.degradedReason`. |
| Output is a plain copy | A non-null `degradedReason` indicates fallback during graph setup. Inspect `adb logcat -s UserShader` for driver or shader errors. |
| `shader compile failed` although the file works in mpv | It is probably desktop GLSL. Add the [translator](getting-started.md#desktop-glsl-shaders). |
| Upscaling fails on large inputs | Check intermediate sizes as well as the final output against `GL_MAX_TEXTURE_SIZE`. |

## After a GPU reset

A pass that runs for seconds can make the driver reset the GPU. The player
then fails with a `PlaybackException` that has `GpuContextLostException` among
its causes, and `UserShaderImageProcessor` throws it directly. Release that
player or processor, create a new one and choose a lighter shader. Other
effects do not revive the old one.

```kotlin
override fun onPlayerError(error: PlaybackException) {
    val gpuReset = generateSequence<Throwable>(error) { it.cause }
        .any { it is GpuContextLostException }
    if (gpuReset) recreatePlayerWithoutShader()
}
```

`onConfigured` runs on the Media3 GL thread. Keep it short and dispatch UI
updates to the main thread. `stats.passes` lists planned passes and their
dimensions. It does not measure GPU time.

## Known limits

- The runtime uses a fixed color conversion for virtual planes. It does not
  select a transfer function based on Media3's `useHdr` flag. Verify HDR
  output independently before shipping a chain.
- `.cube` files are not read; convert them to a `//!TEXTURE` block.
- Hooks targeting only `RGB`, `XYZ` or `ALPHA` are skipped. Virtual luma and chroma planes are reconstructed from
  Media3's RGB frames, so results can differ from mpv's decoder-plane hooks.
- With Media3 1.11.2 and 1.12.0-rc02, calling `setVideoEffects` in about the
  last half second of a clip can freeze the video. Media3's own effects do the
  same. Seek to the start and wait for a frame before changing the effects
  ([androidx/media#3673](https://github.com/androidx/media/issues/3673)).
- Media3 also stops drawing when the output surface is replaced directly by
  another of the same size. Call `clearVideoSurface()` before setting the new one
  ([androidx/media#3674](https://github.com/androidx/media/issues/3674)).
- Passing the reference tests does not guarantee pixel parity for every
  shader or real-time playback at 4K. Measure your chain on target devices.
