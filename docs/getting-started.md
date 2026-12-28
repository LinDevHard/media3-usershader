# Getting started

Requirements, installation and the optional translator. The [README](../README.md) has a first shader for
video and for images.

## Installation

Apache-2.0 applies from 0.1.2 onward. If Central is still syncing, build
the matching tag locally with `git checkout v0.5.0` and `./gradlew publishToMavenLocal`.

| Version | Source | License | Media3 baseline |
| --- | --- | --- | --- |
| [0.5.0](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.5.0) | Maven Central | [Apache-2.0](../LICENSE) | 1.11.2 |
| [0.4.1](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.4.1) | Maven Central | [Apache-2.0](../LICENSE) | 1.11.2 |
| [0.4.0](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.4.0) | Maven Central | [Apache-2.0](../LICENSE) | 1.11.2 |
| [0.3.0](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.3.0) | Maven Central | [Apache-2.0](../LICENSE) | 1.11.2 |
| [0.2.0](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.2.0) | Maven Central | [Apache-2.0](../LICENSE) | 1.11.2 |
| [0.1.3](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.1.3) | Maven Central | [Apache-2.0](../LICENSE) | 1.11.2 |
| [0.1.2](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.1.2) | Maven Central | [Apache-2.0](../LICENSE) | 1.11.2 |
| [0.1.1](https://github.com/LinDevHard/media3-usershader/releases/tag/v0.1.1) | Maven Central | [GPL v3](https://github.com/LinDevHard/media3-usershader/blob/v0.1.1/LICENSE) | 1.11.1 |

The [migration guide](migration.md) tells what an app may have to change for a new version.

### Maven Central

Enable `google()` and `mavenCentral()` in your settings. In the app module:

```kotlin
dependencies {
    implementation("io.github.lindevhard:media3-usershader:0.5.0")
    implementation("androidx.media3:media3-exoplayer:1.11.2") // video only
}
```

The library exports `media3-common` and `media3-effect`. Keep Media3 versions
aligned throughout your app. Bitmap processing does not require ExoPlayer.

### Local Maven build

Run `./gradlew :publishToMavenLocal` from the desired checkout. The translator is
`:translator:publishToMavenLocal`, and the ExoPlayer feedback `:exoplayer:publishToMavenLocal`; Gradle then also needs NDK 28.2.13676358 and CMake 3.22.1. Use the version
in its `build.gradle.kts` and add this to the consuming project's
`dependencyResolutionManagement.repositories` block in `settings.gradle.kts`.

```kotlin
mavenLocal {
    content {
        includeModule("io.github.lindevhard", "media3-usershader")
        includeModule("io.github.lindevhard", "media3-usershader-translator")
        includeModule("io.github.lindevhard", "media3-usershader-exoplayer")
    }
}
```

## Desktop GLSL shaders

Many mpv shaders use desktop GLSL that Android drivers reject, such as
SGSR, NVScaler, nlmeans, CfL Prediction and crt-royale. The optional
translator, available since 0.4.0, converts them to GLSL ES with glslang and
SPIRV-Cross. Use the same version as the library:

```kotlin
implementation("io.github.lindevhard:media3-usershader-translator:0.5.0")
```

No code is needed. The library finds the translator itself and uses it only
for passes that the driver rejected, in video, bitmaps and `checkOnDevice`.
In the shader survey on Mali-G715 and Adreno 730, 70 of the 72 files rejected for
desktop GLSL or `float16_t` ran with it
([details](shader-compatibility.md#translating-desktop-glsl)).

- It adds about 0.9 MB of compressed native code per ABI. Ship an app bundle,
  so each device downloads one.
- Translation usually takes a few milliseconds per file, but up to 1.7 s for the
  largest neural networks, each time the graph is configured. It runs on the GL thread.
- It parses the shader with native code inside your process. Consider that
  before you let users open shaders from unknown sources.

## Before/After demo

<img src="demo.png" width="280" alt="Shader Lab showing the original sunset on the left and Moonlight on the right">

**0.5.0** · Build [Shader Lab](../demo) from `v0.5.0` with JDK 21,
Android SDK 37 and a connected device or emulator.

```bash
git clone --branch v0.5.0 https://github.com/LinDevHard/media3-usershader.git
cd media3-usershader
./gradlew :demo:installDebug
adb shell am start -n com.rinwave.usershader.demo/.MainActivity
```

Drag the divider across the looping sample or choose **Open video** to try
a local file. Switch between Moonlight, Mono and Amber and adjust **Intensity** during playback. Both halves use the
same decoded frame. The [sample generator](../tools/sample.py), clip and presets
stay outside the published AAR.

A panel under the presets shows the active passes, output size, estimated memory,
GPU time, samples and the slowest passes, or the reason why the shader does not run.
**Open shader** loads your own `.glsl` file and asks for your consent before running it. The switch next to
it turns the shader off. After a restart the app returns to a preset, so a broken shader does not
run again by itself.

## Migrating to 0.2.0

The examples in this documentation use `UserShaderParser` from 0.2.0.
**On 0.1.x**, use `MpvUserShaderParser` in both imports and calls.
When upgrading, rename the import and replace `MpvUserShaderParser.parse(source)`
with `UserShaderParser.parse(source)`. The deprecated entry point remains
available for existing binaries. Shader files and parsing behavior are unchanged.
