# Development and tests

The [device tests](../src/androidTest/kotlin/com/rinwave/media3/usershader/)
cover bitmap processing, fallback and EGL state. The [oracle cases](../src/androidTest/assets/oracle-cases.txt)
specify which shaders are checked against libplacebo reference images and
which are checked for geometry. To regenerate the references, see
[make-fixtures.sh](../tools/shader-oracle/make-fixtures.sh).

Run these commands from the repository root.

```bash
./gradlew testDebugUnitTest lintRelease
./gradlew connectedDebugAndroidTest
```

The second command needs a connected Android device or emulator and covers
the actual GL path. The GPU reset tests are skipped by default because they can
freeze the screen for seconds. To include them, add
`-Pandroid.testInstrumentationRunnerArguments.gpuReset=true`.

## Pictures before and after optimizations

`OptimizationPicturesTest` draws every active oracle case with all optimizations off, then with each one on its own,
and then with the defaults, with and without pass merging. The libplacebo references allow up to 24 steps of 255 along
edges, so they can miss a small error that this comparison shows.

| Optimization | Largest difference of a channel |
| --- | --- |
| Target reuse, luma packing, narrow targets | none, bit for bit |
| Pass merging, direct output, smaller workgroups, packed `shared` memory, defaults | 0.002, half a step of 255 |
| `MIXED_STORAGE` and `MIXED` precision | 8 steps of 255 |

The workarounds for Adreno are forced on, so they are tested on any GPU. If an optimization changes no case at all, the run
fails, because it would only compare the graph with itself. On a failure the test saves the picture before, after and
the amplified difference in one PNG, under `build/outputs/connected_android_test_additional_output/`.

```bash
./gradlew :connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.rinwave.media3.usershader.OptimizationPicturesTest
```

It takes about 90 seconds on a Pixel 9 Pro XL, where all 42 cases pass. **It has not run on Adreno yet.** CI has no GPU
and only compiles it, so run it before a release. A new optimization needs a line in the list of variants.

## API reference

```bash
./gradlew :dokkaGenerate
```

[Dokka](https://kotl.in/dokka) writes the reference of the library, the translator and the ExoPlayer feedback to `build/dokka/html`. The
[docs workflow](../.github/workflows/docs.yml) builds it for every pull request and publishes `main` to
[GitHub Pages](https://lindevhard.github.io/media3-usershader/), so the site may describe API that is not released yet.
The first page comes from `src/main/dokka.md`. In public KDoc, link only to public names: a link to a private
parameter leads nowhere.

## Versioning

We follow [Semantic Versioning 2.0.0](https://semver.org/) for the public Kotlin
API and documented shader behavior. The library and Sakuro version independently.
The Maven version is `MAJOR.MINOR.PATCH`. Annotated Git tags add a leading `v`.

| Change | Next version from 0.5.0 |
| --- | --- |
| Compatible fix or internal optimization | 0.5.1 |
| Compatible API addition or deprecation | 0.6.0 |
| New value in a public enum | 0.6.0 with migration notes |
| Breaking change during initial development | 0.6.0 with migration notes |

Version 1.0.0 marks a stable public API. From then on, breaking changes require
a major increment. Reset lower components to zero when increasing a major or
minor component. Never move a published tag or replace an artifact.

Public enums may grow in a minor version, because the binary signatures stay the same. It still breaks a `when` without
`else`, so the KDoc of each public enum says it, and the [migration guide](migration.md) names each new value.
The [release check](../tools/release-check/README.md) refuses a new value that is not there or comes in a patch version. It
compares the signatures of all published artifacts and also compiles the source of two old clients, one of them written for 0.4.1, against the new version.

Collect pending changes under `## Unreleased` in [CHANGELOG.md](../CHANGELOG.md).
For a release, set the Gradle version, update it in [README.md](../README.md), [getting-started.md](getting-started.md)
and on this page, rename that section to the exact version
and run `./gradlew verifyReleaseVersion -PreleaseTag=v0.5.0` with the intended tag.
The Central workflow accepts stable numeric versions only. Verify the tagged
commit and publish the GitHub release after Central accepts the upload.

## Publishing

The [Android library workflow](../.github/workflows/android.yml) checks pull requests,
main and version tags. It runs JVM tests and release lint, builds the instrumentation
APK and stages the Maven publication. Run the GL tests on a device before release.

For automated publishing, configure the `maven-central` GitHub environment with
`SIGNING_KEY` (ASCII-armored private key), `SIGNING_PASSWORD`, `CENTRAL_USERNAME`
and `CENTRAL_PASSWORD` (the two fields of a Central Portal user token).
Restrict the environment to trusted release tags. Trigger the workflow manually
on the matching tag, e.g. `gh workflow run android.yml --ref v0.5.0 -f release=true`.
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
