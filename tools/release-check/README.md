# Release check

`check.sh` compares the library in this checkout with the latest release on Maven Central, as an app
sees it:

1. **Signatures.** Every public Kotlin and JVM declaration of the release must still exist unchanged.
   New ones are listed. The comparison is written to `build/api/`.
2. **POM and AAR.** `new-client` builds the client against the staged AAR. Its Media3 classes come only
   from the staged POM, so a missing or wrong dependency fails the build.
3. **Old client.** `old-client` builds the same source against the released AAR. `runner` puts it on top
   of the staged AAR, without recompiling it, and runs it on a device.
4. **Translator.** `translator-client` is a minified app that only adds the translator artifact. On a
   device it compiles a desktop GLSL shader, which fails if R8 removed something.

```bash
tools/release-check/check.sh                 # builds everything, as in CI
tools/release-check/check.sh <adb serial>…   # and runs steps 3 and 4
```

`BASELINE=0.1.3` compares with another release. The client in `client/Client.kt` uses the API of 0.2.0.
Do not adapt it to a new release: if it needs a change, so does a real app.

An intended break fails here, and in CI, until the release that contains it is on Maven Central. State it
in the changelog.
