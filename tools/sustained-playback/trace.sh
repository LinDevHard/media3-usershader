#!/usr/bin/env bash
# Run while the demo or sustained playback test is playing.
set -euo pipefail
serial="${1:?Usage: trace.sh SERIAL [seconds] [package]}"
duration="${2:-15}"
package="${3:-com.rinwave.usershader.demo}"
[[ "$duration" =~ ^[1-9][0-9]*$ && "$package" =~ ^[A-Za-z0-9_.]+$ ]] || exit 2
root="$(cd "$(dirname "$0")/../.." && pwd)"
dir="$root/build/sustained-playback"
mkdir -p "$dir"
name="usershader-$(date +%Y%m%d-%H%M%S)-$$.perfetto-trace"
remote="/data/misc/perfetto-traces/$name"
adb -s "$serial" shell perfetto -o "$remote" -t "${duration}s" -b 32mb -a "$package" sched freq gfx view video
adb -s "$serial" pull "$remote" "$dir/$name"
test -s "$dir/$name"
adb -s "$serial" shell rm -f "$remote"
echo "$dir/$name"
