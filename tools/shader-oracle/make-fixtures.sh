#!/usr/bin/env bash
# Renders the libplacebo references UserShaderOracleTest holds the Media3
# runtime to, for every "pixels" case in oracle-cases.txt, into
# src/androidTest/assets/oracle/:
#   input-*.png — the pictures the cases start from;
#   <case>.png  — libplacebo's output for that case.
#
# To add a shader: one line in oracle-cases.txt (its header documents the
# format), then run this. Needs a C compiler, ffmpeg and libplacebo with Vulkan
# (macOS: brew install ffmpeg libplacebo molten-vk vulkan-loader). README.md records
# the versions and revisions behind the committed files.
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
module="$root"
shaders="$module/src/test/resources/usershader"
cases="$module/src/androidTest/assets/oracle-cases.txt"
out="$module/src/androidTest/assets/oracle"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

cc -O2 -Wall -o "$work/placebo_oracle" "$root/tools/shader-oracle/placebo_oracle.c" \
  $(pkg-config --cflags --libs libplacebo)

# A deterministic picture with hard edges, gradients, text and noise.
width=192
height=108
ffmpeg -v error -y -f lavfi -i "testsrc2=size=${width}x${height}:rate=1" -frames:v 1 \
  -pix_fmt rgb24 "$work/colour.ppm"
# The same picture in grey (R = G = B): handed to libplacebo as YCbCr it has
# exact Y and neutral chroma, so the LUMA cases compare the luma path alone.
ffmpeg -v error -y -i "$work/colour.ppm" -vf "format=gray,format=rgb24" "$work/grey.ppm"

# Odd sizes show rounding errors in pass and workgroup counts.
for name in colour grey; do
  ffmpeg -v error -y -i "$work/$name.ppm" -vf "crop=$((width - 1)):$((height - 1)):0:0:exact=1" "$work/$name-odd.ppm"
done
# Checkerboards with 1, 2, 3 and 8 px cells, side by side.
awk -v w=$width -v h=$height 'BEGIN {
  print "P3"; print w, h; print 255; split("1 2 3 8", cell, " ")
  for (y = 0; y < h; y++) for (x = 0; x < w; x++) {
    c = cell[int(x * 4 / w) + 1]; v = (int(x / c) + int(y / c)) % 2 ? 235 : 16; print v, v, v
  }
}' > "$work/checker.txt"
ffmpeg -v error -y -f image2pipe -c:v ppm -i "$work/checker.txt" -pix_fmt rgb24 "$work/grey-checker.ppm"
# A compressed video frame of the demo clip, which this project drew itself.
ffmpeg -v error -y -i "$module/demo/src/main/res/raw/dusk.mp4" \
  -vf "crop=960:540:0:150,scale=${width}:${height}:flags=lanczos+accurate_rnd,format=rgb24" -frames:v 1 "$work/colour-frame.ppm"
# Live-action footage. README.md records its source, licence and crop.
ffmpeg -v error -y -i "$root/tools/shader-oracle/live.png" -pix_fmt rgb24 "$work/colour-live.ppm"
for name in frame live; do
  ffmpeg -v error -y -i "$work/colour-$name.ppm" -vf "format=gray,format=rgb24" "$work/grey-$name.ppm"
done

rm -rf "$out"
mkdir -p "$out"

# Same fields as OracleCase.parse; the test itself validates the rest.
while read -r name shader input scale planes checks options; do
  case "$checks" in
    pixels | idle | pixels+geometry | raw | raw+geometry) ;;
    *) echo "$name: $checks only, no reference"; continue ;;
  esac
  [ -f "$shaders/$shader" ] || { echo "$name: no shader $shaders/$shader" >&2; exit 1; }
  source="$shaders/$shader"
  [ -f "$out/input-$input.png" ] || ffmpeg -v error -y -i "$work/$input.ppm" "$out/input-$input.png"
  read -r w h < <(sed -n 2p "$work/$input.ppm")
  case "$checks" in
    # Same edit as OracleCase.withoutOffsets.
    raw*) source="$work/$name.hook"; sed '/^[[:space:]]*\/\/!OFFSET/d' "$shaders/$shader" > "$source" ;;
  esac
  scaler=bilinear
  for option in $options; do
    case "$option" in scaler=*) scaler="${option#scaler=}" ;; esac
  done
  # Rounded down.
  read -r tw th < <(awk -v w="$w" -v h="$h" -v s="$scale" 'BEGIN { print int(w * s), int(h * s) }')
  "$work/placebo_oracle" "$work/$input.ppm" "$source" "$work/$name.ppm" \
    "$tw" "$th" "$planes" "$scaler"
  ffmpeg -v error -y -i "$work/$name.ppm" "$out/$name.png"
  echo "$name: ${w}x${h} -> ${tw}x$th ($planes, $scaler)"
done < <(sed -e 's/#.*//' -e '/^[[:space:]]*$/d' "$cases")
