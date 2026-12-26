#!/usr/bin/env bash
# Plays real clips with real shaders on a device's display. README.md explains.
#   ./run.sh <adb serial> [seconds per case, default 600] [case ...]
# A case is shader-height, such as cnn-1080. Without cases, all of them run.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$here/../.."
serial="$1"
seconds="${2:-600}"
buffers="${BUFFERS:-1}"
[[ "$buffers" =~ ^[123]$ ]] || { echo "BUFFERS must be 1, 2 or 3" >&2; exit 2; }
stride="${STRIDE:-1}"
[[ "$stride" =~ ^[123]$ ]] || { echo "STRIDE must be 1, 2 or 3" >&2; exit 2; }
adaptive=false
precision="${PRECISION:-high}"
[[ "$precision" =~ ^(high|mixed|mixed_storage)$ ]] || { echo "PRECISION must be high, mixed_storage or mixed" >&2; exit 2; }
max_stride="${MAX_STRIDE:-2}"
fixed="${FIXED:-1}"
for value in "$max_stride" "$fixed"; do
  [[ "$value" =~ ^[1-9]$ ]] || { echo "MAX_STRIDE and FIXED must be 1 to 9" >&2; exit 2; }
done
[[ "$fixed" == 1 || ( "$stride" == 1 && ${ADAPTIVE:-0} != 1 ) ]] || { echo "FIXED excludes STRIDE and ADAPTIVE" >&2; exit 2; }
if [[ ${ADAPTIVE:-0} == 1 ]]; then
  [[ "$stride" == 1 ]] || { echo "ADAPTIVE requires STRIDE=1" >&2; exit 2; }
  adaptive=true
fi
timeline=false
if [[ ${TIMELINE:-0} == 1 ]]; then
  timeline=true
  [[ "$seconds" =~ ^[1-9][0-9]*$ && "$seconds" -le 45 ]] || { echo "Use 1–45 seconds for a single timeline" >&2; exit 2; }
fi
direct=true
if [[ ${DIRECT:-1} == 0 ]]; then direct=false; fi
merging=false
if [[ ${MERGING:-0} == 1 ]]; then merging=true; fi
host=false
if [[ ${HOST_TIMING:-0} == 1 ]]; then host=true; fi
trace=false
if [[ ${TRACE:-0} == 1 ]]; then trace=true; fi
pipeline=false
if [[ ${PIPELINE:-0} == 1 ]]; then pipeline=true; fi
shift; [ $# -eq 0 ] || shift
[ $# -gt 0 ] || set -- passthrough-720 blur-720 sharpen-720 cnn-720 \
  passthrough-1080 blur-1080 sharpen-1080 cnn-1080 passthrough-2160 blur-2160 sharpen-2160
app=com.rinwave.media3.usershader
remote=/data/local/tmp/sustained
clips="$root/build/sustained-playback"
mkdir -p "$clips"

"$root/gradlew" -q -p "$root" :assembleDebugAndroidTest
adb -s "$serial" install -r -t "$root/build/outputs/apk/androidTest/debug/media3-usershader-debug-androidTest.apk" > /dev/null
adb -s "$serial" shell mkdir -p "$remote"

for height in $(printf '%s\n' "$@" | sed 's/.*-//' | sort -nu); do
  clip="$clips/${height}p.mp4"
  # The demo's own clip, cropped to 16:9 and looped to a minute.
  [ -f "$clip" ] || ffmpeg -v error -y -stream_loop 7 -i "$root/demo/src/main/res/raw/dusk.mp4" -an \
    -vf "crop=iw:iw*9/16,scale=$((height * 16 / 9)):$height:flags=lanczos" \
    -c:v libx264 -preset fast -crf 18 -pix_fmt yuv420p -g 48 "$clip"
  adb -s "$serial" push "$clip" "$remote/" > /dev/null 2>&1
done
adb -s "$serial" shell chmod -R a+rX "$remote"

# The test runs detached, so a lost Wi-Fi connection does not end it.
for case in "$@"; do
  shader="${case%-*}"
  height="${case##*-}"
  log="$remote/$case.log"
  adb -s "$serial" shell "rm -f $log; nohup sh -c 'am instrument -w -r -e sustained $seconds -e shader $shader \
    -e adaptive $adaptive -e maxStride $max_stride -e fixed $fixed -e precision $precision -e timeline $timeline -e stride $stride -e buffers $buffers -e direct $direct -e merging $merging -e host $host -e trace $trace -e pipeline $pipeline -e clip $remote/${height}p.mp4 -e class $app.SustainedPlayback \
    $app.test/androidx.test.runner.AndroidJUnitRunner > $log.part 2>&1; \
    mv $log.part $log' > /dev/null 2>&1 &"
  deadline=$((SECONDS + seconds + 900))
  until adb -s "$serial" shell "[ -f $log ]" 2> /dev/null; do
    [ $SECONDS -lt $deadline ] || { echo "$case: no result"; exit 1; }
    sleep 5
  done
  out="$clips/$(tr -c 'A-Za-z0-9\n' _ <<< "$serial")-$case-b$buffers.txt"
  if [[ "$adaptive" == true || "$precision" != high ]]; then out="${out%.txt}-a$adaptive-$precision.txt"; fi
  if [[ "$stride" != 1 || "$timeline" == true ]]; then out="${out%.txt}-s$stride-t$timeline.txt"; fi
  if [[ "$fixed" != 1 || "$max_stride" != 2 ]]; then out="${out%.txt}-f$fixed-x$max_stride.txt"; fi
  adb -s "$serial" shell cat "$log" | tr -d '\r' > "$out"
  echo "== $case"
  sed -n '/sustained=events=/d; s/^INSTRUMENTATION_STATUS: sustained=//p' "$out"
  if ! grep -q '^OK (1 test)' "$out"; then
    grep -E '^(java|kotlin|org)|crash|^OK' "$out" || cat "$out"
    exit 1
  fi
  if [[ "$timeline" == true ]]; then python3 "$here/timeline.py" "$out"; fi
done
adb -s "$serial" shell rm -r "$remote"
