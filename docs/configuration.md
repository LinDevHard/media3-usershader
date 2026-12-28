# Configuration

## ShaderConfig (unreleased)

`ShaderConfig` holds the settings in one immutable object that you can store and share:

```kotlin
val config = shaderConfig {
    targetSize = Size(2560, 1440)
    scaler = ShaderScaler.Lanczos
    programCache = cache
    maxGraphBytes = 128L * 1024 * 1024
}
val effect = UserShaderGlEffect(document, config)
val processor = UserShaderImageProcessor(document, config)
val lighter = config.buildUpon().apply { scaler = ShaderScaler.Bilinear }.build()
```

- The names are those of the properties on the effect and its `diagnostics`, which
  [video](video.md), [images](images.md) and [performance](performance.md) describe. Those properties still work and start with the values of the config.
- Changing a property during playback may take effect at once, at the next video size or not at all. To
  change settings reliably, create an effect with another config. Shader values
  have [their own API](shader-chains.md#live-parameters-020).
- Images ignore `framePacing`, `outputBufferCount` and `directRenderingEnabled`.
- `AdaptiveShaderEffect(candidates, targetFps = 23.976, config)` rejects a `scaler`, `framePacing` and
  `computePrecision`. Set the precision in each `ShaderCandidate`. Its GPU timing is always on.

## Where each setting is described

| Setting | Page |
| --- | --- |
| `targetSize`, `scaler` | [Output scaling](video.md#output-scaling-040) |
| `directRenderingEnabled` | [Direct output](video.md#direct-output-040) |
| `framePacing` | [Frame pacing](video.md#frame-pacing-experimental) |
| `outputBufferCount` | [Output buffering](video.md#output-buffering-experimental) |
| `computePrecision` | [Compute precision](performance.md#compute-precision-experimental) |
| `programCache` | [Faster repeated starts](performance.md#faster-repeated-starts-040) |
| `maxGraphBytes`, `profilingEnabled` | [GPU profiling and memory budget](performance.md#gpu-profiling-and-memory-budget-020-fence-timing-since-030) |
| `passMergingEnabled` | [Merging passes](performance.md#merging-passes-040) |
| `lumaPackingEnabled` | [Luma packing](performance.md#luma-packing-040) |
| `narrowTargetsEnabled` | [Narrow targets](performance.md#narrow-targets-unreleased) |
| `passProfilingEnabled` | [Time per pass](performance.md#time-per-pass-040) |
| `pipelineProfilingEnabled` | [Frame pipeline](performance.md#frame-pipeline) |
| `hostProfilingEnabled` | [Host timing](performance.md#host-timing-and-gpu-trend) |
| `tracingEnabled` | [Perfetto](performance.md#perfetto-system-tracing) |
