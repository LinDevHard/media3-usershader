# Media3 UserShader

[![Android CI](https://github.com/LinDevHard/media3-usershader/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/LinDevHard/media3-usershader/actions/workflows/android.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.lindevhard/media3-usershader)](https://central.sonatype.com/artifact/io.github.lindevhard/media3-usershader)

Run mpv/libplacebo-style `.glsl` and `.hook` shaders on Android. Apply a
multi-pass chain as a single Media3 `GlEffect` in ExoPlayer, or use the same
chain to process a `Bitmap` offscreen. You supply the shader text. The AAR
contains no native libraries or bundled shader packs. An optional
[translator](docs/getting-started.md#desktop-glsl-shaders) with native code runs shaders written in desktop GLSL.

**Requirements** · Android 8.0 (API 26) or newer · OpenGL ES 3.0 with renderable
RGBA16F textures · ES 3.1 for compute, image storage, SSBOs and texture gather.

[Getting started](docs/getting-started.md) · [Video](docs/video.md) · [Images](docs/images.md) · [Shader chains](docs/shader-chains.md) · [Automatic choice](docs/adaptive.md) · [Configuration](docs/configuration.md) · [Performance](docs/performance.md) · [Troubleshooting](docs/troubleshooting.md) · [Architecture](docs/architecture.md) · [API reference](https://lindevhard.github.io/media3-usershader/) · [Changelog](CHANGELOG.md) · [Migration](docs/migration.md) · [Roadmap](ROADMAP.md)

<img src="docs/demo.png" width="280" alt="Shader Lab showing the original sunset on the left and Moonlight on the right">

The picture shows [Shader Lab](docs/getting-started.md#beforeafter-demo), the demo app: the original on the
left, the shader on the right.

## Features

- **mpv shaders as they are**: fragment and compute passes, LUTs, storage buffers, parameters and several
  files in one [chain](docs/shader-chains.md).
- **Video and images** with the same `ShaderDocument`.
- **[Live parameters](docs/shader-chains.md#live-parameters-020)** that change during playback without recompiling.
- **[Automatic choice](docs/adaptive.md)** of the best shader that the device can run in time.
- **[Output scaling](docs/video.md#output-scaling-040)** with bicubic, Lanczos, SGSR or your own filter.
- **[Optimizations](docs/performance.md)** that keep the picture: direct output, luma packing and
  a program cache on disk.
- **A safe fallback**: if a graph cannot be built, the original frames are shown and `degradedReason` tells why.

## Installation

Enable `google()` and `mavenCentral()` in your settings. In the app module:

```kotlin
dependencies {
    implementation("io.github.lindevhard:media3-usershader:0.5.0")
    implementation("androidx.media3:media3-exoplayer:1.11.2") // video only

    // Optional: runs shaders written in desktop GLSL
    implementation("io.github.lindevhard:media3-usershader-translator:0.5.0")

    // Optional: tells the automatic choice about lost frames, speed and frame rate
    implementation("io.github.lindevhard:media3-usershader-exoplayer:0.5.0")
}
```

The library exports `media3-common` and `media3-effect`. Keep Media3 versions aligned throughout
your app. [Getting started](docs/getting-started.md) lists all versions and tells what the
[translator](docs/getting-started.md#desktop-glsl-shaders) costs.

## Video

Try a grayscale pass first. The change is easy to see, and the shader
needs no external textures. The example uses a trusted, inline shader.

```kotlin
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.UserShaderGlEffect

private val grayscale = UserShaderParser.parse(
    """
    //!DESC Grayscale
    //!HOOK MAIN
    //!BIND HOOKED
    vec4 hook() {
        vec4 color = HOOKED_tex(HOOKED_pos);
        float gray = dot(color.rgb, vec3(0.2126, 0.7152, 0.0722));
        return vec4(vec3(gray), color.a);
    }
    """.trimIndent(),
)

@UnstableApi
fun enableGrayscale(player: ExoPlayer) {
    val effect = UserShaderGlEffect(grayscale) { stats ->
        stats.degradedReason?.let { Log.w("UserShader", it) }
    }
    player.setVideoEffects(listOf(effect))
}
```

Call `enableGrayscale(player)` on the player's application thread **before the first
`player.prepare()`**. [Video](docs/video.md) explains how to change effects during playback, compare with the
original and scale the output.

## Images

Pass the same `grayscale` document to this function on a worker thread.

```kotlin
import android.graphics.Bitmap
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderImageProcessor
import com.rinwave.media3.usershader.UserShaderImageResult

@UnstableApi
fun processImage(input: Bitmap, shader: ShaderDocument): UserShaderImageResult =
    UserShaderImageProcessor(shader).use { it.process(input) }
```

The result has a new `bitmap` and the graph's `stats`. [Images](docs/images.md) covers transparency and
faster processing of many images.

## Automatic choice

`AdaptiveShaderEffect` measures which shader this GPU can run in time. List the candidates from the best
picture to the lightest:

```kotlin
val effect = AdaptiveShaderEffect(
    candidates = listOf(
        ShaderCandidate("CuNNy", cunny),
        ShaderCandidate("RAVU-Lite", ravuLite),
        ShaderCandidate("Anime4K", anime4k),
    ),
    targetFps = 24, // times the playback speed
    targetSize = Size(2560, 1440),
)
player.setVideoEffects(listOf(effect))
```

If none fits, the original frames are shown. [Automatic choice](docs/adaptive.md) describes the limits,
the first start, what happens under lasting load and the optional
[feedback from ExoPlayer](docs/adaptive.md#feedback-from-exoplayer).

## Compatibility

In a [survey](docs/shader-compatibility.md) of 467 shader files for mpv, 327 matched libplacebo on Mali-G715
and 330 on Adreno 730, without the translator. See also [supported format](docs/shader-chains.md#supported-shader-format). Shaders in desktop GLSL need the [translator](docs/getting-started.md#desktop-glsl-shaders).

- Upscaling neural networks in real time depends on the GPU. Measure your chain on
  target devices, see [performance](docs/performance.md).
- Virtual luma and chroma planes are reconstructed from RGB frames, so results can differ from mpv.
- Check imported files with `UserShaderValidator` before running them, see
  [troubleshooting](docs/troubleshooting.md).

More in [known limits](docs/troubleshooting.md#known-limits).

## Development

```bash
./gradlew testDebugUnitTest lintRelease
```

[Development](docs/development.md) covers device tests, versioning and publishing, and
[architecture](docs/architecture.md) how the library is built.

## License

Starting with 0.1.2, the original code in this repository is licensed under
the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE) for attribution.

The [0.1.0](https://github.com/LinDevHard/media3-usershader/blob/v0.1.0/LICENSE)
and [0.1.1](https://github.com/LinDevHard/media3-usershader/blob/v0.1.1/LICENSE)
releases remain under GPL v3. [Sakuro](https://github.com/LinDevHard/sakuro)
retains its own license.

Third-party materials retain their respective licenses and notices. See
[licenses](licenses/) and the headers in [test resources](src/test/resources/).
The library AAR excludes the test shaders and reference images.
