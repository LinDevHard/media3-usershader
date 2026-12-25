# Release check

`check.sh` compares the library in this checkout with the latest release on Maven Central, as an app
sees it:

1. **Signatures.** Every public Kotlin and JVM declaration of the release must still exist unchanged.
   New ones are listed. The comparison is written to `build/api/`.
2. **POM and AAR.** `new-client` builds the client against the staged AAR. Its Media3 classes come only
   from the staged POM, so a missing or wrong dependency fails the build.
3. **Old client.** `old-client` builds the same source against the released AAR. `runner` puts it on top
   of the staged AAR, without recompiling it, and runs it on a device.

```bash
tools/release-check/check.sh                 # steps 1 and 2, as in CI
tools/release-check/check.sh <adb serial>…   # and step 3
```

`BASELINE=0.1.3` compares with another release. The client in `client/Client.kt` uses the API of 0.2.0.
Do not adapt it to a new release: if it needs a change, so does a real app.

An intended break fails here, and in CI, until the release that contains it is on Maven Central. State it
in the changelog.
