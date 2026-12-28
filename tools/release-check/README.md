# Release check

`check.sh` compares the library in this checkout with the latest release on Maven Central, as an app
sees it:

1. **Signatures.** Every public Kotlin and JVM declaration of the release must still exist unchanged, in the library,
   the translator and the ExoPlayer artifact. New ones are listed. The comparison is written to `build/api/`.
   - A new value of an existing enum is allowed only in a new minor version and when the
     [migration guide](../../docs/migration.md) names it.
   - A new abstract member of a type that apps may implement fails, and so does a new subtype of a sealed type.
   - An artifact that the release did not have yet is skipped with a message. `artifacts` in `build.gradle.kts` lists
     them all with their first version, and a staged artifact that is missing there fails the check.
2. **POM and AAR.** `new-client` builds the sources of both clients against the staged AAR, so a break that
   only the compiler sees fails here, such as a renamed parameter or a new subtype of a sealed type. Its Media3
   classes come only from the staged POM, so a missing or wrong dependency fails the build.
3. **Old clients.** `old-client` builds `client/` against the released AAR, and `old-client-0.4.1` builds
   `client-0.4.1/` always against 0.4.1. `runner` puts them on top of the staged AAR, without recompiling them,
   and runs them on a device.
4. **Translator.** `translator-client` is a minified app that only adds the translator artifact. On a
   device it compiles a desktop GLSL shader, which fails if R8 removed something.

```bash
tools/release-check/check.sh                 # builds everything, as in CI
tools/release-check/check.sh <adb serial>…   # and runs steps 3 and 4
```

`BASELINE=0.1.3` compares with another release. The client in `client/Client.kt` uses the API of 0.2.0,
and `client-0.4.1/Client041.kt` what came until 0.4.1. Do not adapt them to a new release: if one needs a change,
so does a real app. They have an `else` in each `when` over an enum, as the migration guide asks for.

An intended break fails here, and in CI, until the release that contains it is on Maven Central. State it
in the changelog.
