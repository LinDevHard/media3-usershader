# Media3 user shaders

`media3-usershader` runs mpv/libplacebo-style user shaders in an Android
Media3 video pipeline. It parses `.glsl`/`.hook` source into a render graph and
exposes the whole graph as one `GlEffect`. It can also process a `Bitmap` in an
offscreen GL context. Requires Android API 26 or later.

## Add to an Android module

Use `google()` and `mavenCentral()` in your dependency repositories.
The published 0.1.1 example below uses GPL v3. For the Apache-2.0
build (0.1.2), run `./gradlew publishToMavenLocal` and use version `0.1.2`
with a module-scoped Maven Local repository.

```kotlin
dependencies {
    implementation("io.github.lindevhard:media3-usershader:0.1.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2") // if the consumer creates an ExoPlayer
}
```

The library exports `media3-common` and `media3-effect`. Use the same Media3
version throughout the application. The API package is
`com.rinwave.media3.usershader`.

## Minimal video example

Given an existing `ExoPlayer` and shader text loaded by the application:

```kotlin
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.rinwave.media3.usershader.MpvUserShaderParser
import com.rinwave.media3.usershader.ShaderCheck
import com.rinwave.media3.usershader.UserShaderGlEffect
import com.rinwave.media3.usershader.UserShaderValidator

@UnstableApi
fun applyUserShader(player: ExoPlayer, source: String) {
    val document = MpvUserShaderParser.parse(source)
    when (val check = UserShaderValidator.check(document)) {
        ShaderCheck.Ok -> player.setVideoEffects(listOf(UserShaderGlEffect(document)))
        is ShaderCheck.Invalid -> error(check.reason)
        is ShaderCheck.Unsupported -> error(check.reason)
    }
}
```

For example, `source` can be read from an asset containing this copy pass:

```glsl
//!DESC copy
//!HOOK MAIN
//!BIND HOOKED
vec4 hook() { return HOOKED_tex(HOOKED_pos); }
```

`check(document)` validates the shader against the runtime's full ES 3.1
capability set; it does **not** verify the current device. To check a device,
call `GpuCapabilities.probe()` off the main thread and pass the result to
`check(document, gpu)`. A null probe result means an ES 3 context could not be
created. Inspect `ShaderCheck.Invalid` and `ShaderCheck.Unsupported` separately:
the former is a malformed or unplannable graph, while the latter needs GPU
features this device lacks.

## Public API

| API | Purpose |
| --- | --- |
| `MpvUserShaderParser.parse(source)` | Parse one shader file into a `ShaderDocument`; throws `UserShaderException` for malformed input. |
| `ShaderDocument.merge(documents, parameterValues)` | Concatenate files in order; optional per-file parameter overrides are index-aligned. `EMPTY`, `params`, `passCount` and `isEmpty` are also public. |
| `UserShaderValidator.validate(source)` | Return an error string for an invalid graph, or `null`; does not check device support. |
| `UserShaderValidator.check(source/document, gpu)` | Return `ShaderCheck.Ok`, `Invalid(reason)` or `Unsupported(reason)`. |
| `GpuCapabilities.probe()` | Inspect ES version and FP16 framebuffer support in an offscreen context; may return `null`. |
| `UserShaderGlEffect(document, paramValues, targetSize, onConfigured)` | Supply one Media3 `GlEffect` for a complete chain. `onConfigured` receives `ShaderGraphRuntimeStats` on the Media3 GL thread. |
| `UserShaderImageProcessor(document, paramValues, targetSize)` | Process a `Bitmap` without a player; `process(input)` returns a `UserShaderImageResult` with the output bitmap and graph stats. Close the processor after use. |

`ShaderDocument` is created through parsing or merging, not through its
constructor. `ShaderParam` exposes parameter metadata and `effective(override)`.
`ShaderGraphRuntimeStats` reports output size, executed passes and an optional
`degradedReason`; a non-null reason means the graph fell back to a plain copy.

Parameter overrides (`Map<String, Float>`) and `targetSize` are fixed for an
effect's lifetime. Build a new effect to change them. `targetSize` is Media3's
display size for `OUTPUT` and `target_size` expressions, **not** a final resize
operation. When omitted, `OUTPUT` is assumed to be 4× the input so upscale
conditions remain open. Pass a positive `Size` when the display size is known.

## Supported shader format

The parser accepts mpv user-shader blocks with contiguous `//!` directives
followed by GLSL. The runtime supports:

- Pass directives `//!DESC`, `//!HOOK` (including several hooks per pass),
  `//!BIND`, `//!SAVE`, `//!WIDTH`, `//!HEIGHT`, `//!WHEN`, `//!COMPONENTS` and
  `//!OFFSET` (coordinates or `ALIGN`). Size and condition expressions use
  the supported RPN operators `+ - * / % > < >= <= = !`.
- Frame hooks and virtual `LUMA`, `CHROMA` and `CHROMA_SCALED` planes.
  Per-bind texture helpers and the common frame, size and colour conversion
  globals are available. Texture gather needs ES 3.1.
- `//!TEXTURE` blocks with `//!SIZE`, `//!FORMAT`, `//!FILTER`, `//!BORDER` and
  hex texel data for 1D/2D textures; `//!STORAGE` images need ES 3.1.
- `//!PARAM` blocks with `//!TYPE` (`ENUM`, `DYNAMIC`, `CONSTANT`, `DEFINE`),
  `//!MINIMUM`, `//!MAXIMUM` and a default value.
- `//!COMPUTE` passes and `//!BUFFER` blocks with `//!VAR` and optional
  `//!STORAGE` on ES 3.1. Use two positive block dimensions, optionally
  followed by two positive local workgroup dimensions. The runtime checks
  hardware limits when configuring the graph on the active GL context.
  Use unique texture and buffer names across all merged files.

See the [runtime plan](https://github.com/LinDevHard/sakuro/blob/b0a3b08f33e1f2d25f22cebba3c9197796310e27/docs/plans/user-shader-runtime-plan.md)
for the full feature matrix and implementation details.

## Known limits

- Android OpenGL ES 3.0 with renderable FP16 targets is the minimum. Compute,
  storage images, SSBOs and texture gather require ES 3.1. A chain that cannot
  run on the current GPU falls back to a plain copy; inspect
  `ShaderGraphRuntimeStats.degradedReason` and device logs.
- 3D `//!TEXTURE` data is unsupported. Hooks targeting only `RGB`, `XYZ` or
  `ALPHA` are skipped. Virtual luma/chroma planes are reconstructed from Media3's RGB frames, so chroma
  processing can differ from mpv's decoder-plane hooks.
- The image processor treats input as sRGB and returns opaque output: alpha is
  lost. Run its blocking `process()` off the main thread, keep input/output
  within `GL_MAX_TEXTURE_SIZE`, and close it when finished.
- Broad physical-device performance and mpv image-parity validation remain
  open. See [remaining work](https://github.com/LinDevHard/sakuro/blob/b0a3b08f33e1f2d25f22cebba3c9197796310e27/docs/plans/user-shader-runtime-plan.md).

## Checks

From the repository root:

```bash
./gradlew testDebugUnitTest
./gradlew connectedDebugAndroidTest
```

The second command needs a connected Android device or emulator and covers
the actual GL path.

## Versioning

We follow [Semantic Versioning 2.0.0](https://semver.org/) for the public Kotlin
API and documented shader behavior. The library and Sakuro version independently.
The Maven version is `MAJOR.MINOR.PATCH`. Annotated Git tags add a leading `v`.

| Change | Next version from 0.1.2 |
| --- | --- |
| Compatible fix or internal optimization | 0.1.3 |
| Compatible API addition or deprecation | 0.2.0 |
| Breaking change during initial development | 0.2.0 with migration notes |

Version 1.0.0 marks a stable public API. From then on, breaking changes require
a major increment. Reset lower components to zero when increasing a major or
minor component. Never move a published tag or replace an artifact.

Collect pending changes under `## Unreleased` in [CHANGELOG.md](CHANGELOG.md).
For a release, set the Gradle version, rename that section to the exact version
and run `./gradlew verifyReleaseVersion -PreleaseTag=v0.1.2` with the intended tag.
The Central workflow accepts stable numeric versions only. Verify the tagged
commit and publish the GitHub release after Central accepts the upload.

## Publishing

The [Android library workflow](.github/workflows/android.yml) checks pull requests,
main and version tags. It runs JVM tests and release lint, builds the instrumentation
APK and stages the Maven publication. Run the GL tests on a device before release.

For automated publishing, configure the `maven-central` GitHub environment with
`SIGNING_KEY` (ASCII-armored private key), `SIGNING_PASSWORD`, `CENTRAL_USERNAME`
and `CENTRAL_PASSWORD` (the two fields of a Central Portal user token).
Restrict the environment to trusted release tags. Trigger the workflow manually
on the matching tag, e.g. `gh workflow run android.yml --ref v0.1.2 -f release=true`.
This requests **automatic, permanent publication** after validation.
A successful upload records a deployment ID in the job summary. Check the
Central Portal for the final publication status before retrying.

### Local alternative

Verify the namespace `io.github.lindevhard` in the [Central Portal](https://central.sonatype.com/publishing/namespaces).
Publish the OpenPGP public key to a supported keyserver. Load the ASCII-armored
private key into `SIGNING_KEY` and its passphrase into `SIGNING_PASSWORD` via a
secret manager. Run `./gradlew clean testDebugUnitTest centralBundle`, then upload
`build/central.zip` at https://central.sonatype.com/publishing/deployments and
publish after validation. Never commit credentials.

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
