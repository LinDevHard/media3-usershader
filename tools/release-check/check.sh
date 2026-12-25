#!/usr/bin/env bash
# Checks the library as a client sees it, against the release on Maven Central. README.md explains.
#   ./check.sh [adb serial ...]
# BASELINE=0.1.3 compares with another release.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$here/../.."
metadata=https://repo1.maven.org/maven2/io/github/lindevhard/media3-usershader/maven-metadata.xml
baseline="${BASELINE:-$(curl -fsS "$metadata" | sed -n 's:.*<release>\(.*\)</release>.*:\1:p')}"
candidate="$(sed -n 's/^version = "\(.*\)"/\1/p' "$root/build.gradle.kts")"
if [ -z "${ANDROID_HOME:-}" ] && [ -f "$root/local.properties" ]; then
  ANDROID_HOME="$(sed -n 's/^sdk\.dir=//p' "$root/local.properties")"
  export ANDROID_HOME
fi

echo "Candidate $candidate against release $baseline"
"$root/gradlew" -q -p "$root" publishReleasePublicationToStagingRepository
"$root/gradlew" -q -p "$here" "-Pbaseline=$baseline" "-Pcandidate=$candidate" releaseCheck
echo "Signatures, POM and AAR, and a new build of the client: OK"

[ $# -gt 0 ] || echo "SKIPPED: no device given, the old client was built but not run"
status=0
for serial in "$@"; do
  adb -s "$serial" install -r -t "$here/runner/build/outputs/apk/debug/runner-debug.apk" > /dev/null
  adb -s "$serial" install -r -t "$here/runner/build/outputs/apk/androidTest/debug/runner-debug-androidTest.apk" > /dev/null
  log="$(adb -s "$serial" shell am instrument -w com.rinwave.releasecheck.test/androidx.test.runner.AndroidJUnitRunner)"
  adb -s "$serial" uninstall com.rinwave.releasecheck.test > /dev/null
  adb -s "$serial" uninstall com.rinwave.releasecheck > /dev/null
  if grep -q '^OK (' <<< "$log"; then
    echo "The client built with $baseline runs unchanged on $serial: OK"
  else
    echo "$log"
    status=1
  fi
done
exit $status
