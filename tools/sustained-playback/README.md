# Sustained playback

`run.sh` plays the demo clip on a device's display for ten minutes per case and reports speed, drops,
heat and memory. It needs `ffmpeg` and a device whose screen is unlocked.

```bash
tools/sustained-playback/run.sh <adb serial>                    # all 11 cases, about two hours
tools/sustained-playback/run.sh <adb serial> 60 cnn-720 blur-1080
```

| Shader | Graph |
| --- | --- |
| `passthrough` | one pass that copies the frame, the baseline |
| `blur` | separable blur, two passes |
| `sharpen` | adaptive-sharpen, one pass |
| `cnn` | Anime4K Upscale CNN x2 S, five passes, output twice the input |
| `ravu`, `cunny`, `fsrcnnx`, `nnedi3` | RAVU r3, CuNNy 2x12 DS, FSRCNNX x2 8-0-4-1, NNEDI3 nns32, output twice the input |
| `artcnn` | ArtCNN C4F16, too slow for real time; use it to see what dropped frames look like |

The height after the dash is the size of the clip. `cnn-2160`, which draws 8K, and the heavier
upscalers from `ravu` on are not in the default list. Results are in
[docs/sustained-playback.md](../../docs/sustained-playback.md). The clip is 24 frames a second, H.264, scaled from the demo's 960x720 source.

The test fails if playback stops, the video loses its surface, the graph falls back to passthrough, is rebuilt, or has the wrong
number of passes or output size. Speed never fails it. Each case prints ten slices, after ten seconds
of warm-up:

- The frame rates follow a frame from the clip to the screen. Judge speed by `presentedFps`.

  | Field | Counts |
  | --- | --- |
  | `sourceFps` | frames that the clip has |
  | `submittedFps` | frames that reached the shader |
  | `processedFps` | frames that the shader drew |
  | `releasedFps` | frames that Media3 released for display |
  | `presentedFps` | frames that SurfaceFlinger showed |

- `intentionalSkips` counts frames left out by `ADAPTIVE` or `STRIDE`. `unexpectedDrops` counts the
  others that were not shown. `beforeShader`, `afterShader` and `afterRelease` tell where they went.
  Frames under way at either end of a slice shift these by one or two, also below zero.
- `total` has the same counts for the whole measured time.
- `presentMs` is p50/p95 of the time between shown frames, 41.7 at 24 frames a second. `frameMs` is the same
  for the times that Media3 asked for.
- `surfaceValid`, `focused` and `displayState` are checked twice a second and give the worst state in the
  slice. Ignore a slice without `true`, `true` and `ON`: something covered the video.
- `gpuMHz` is the lowest, median and highest GPU clock of the same checks. Adreno 730 with
  Android 15 does not let `adb` read it, so it prints a dash.
- `dropped` is Media3's own count of late frames and misses some.
- `gpuMs` is p50/p95 of all whole-graph GPU times completed in the slice, each counted once, and `gpuSamples`
  their number. Fences give elapsed time, so it grows when the GPU lowers its clock because it has time to spare.
- `samples` counts the timing samples: completed/delayed/dropped/disjoint, as in `ShaderDiagnostics.timingSamples`.
  Compare `dropped` here with the drawn frames to see how many have no GPU time.
- `thermal` is Android's thermal status, 0 for none. `batteryC` is the battery temperature.
- `graphicsMiB` is the process's GPU memory, `graphMiB` the part planned for the shader graph.

The shown frames come from `dumpsys SurfaceFlinger --latency`, which has the time of every frame. We
do not use `--timestats`: with ArtCNN on Adreno 730 it had 1.5 frames a second while that list had
all 5.3, and on a Pixel its table was full and left out the video.

Start with a cool device and more than half a charge. Note whether it was charging, since that heats it.
The results are also written to `build/sustained-playback/`.

### Frame pipeline

```bash
PIPELINE=1 tools/sustained-playback/run.sh <adb-serial> 60 artcnn-720 cnn-2160
```

Each slice adds a `pipelineMs` line with rolling p50/p95 pairs for the latest
120 observations per metric. Use `graphGpu` for this mode because the regular
`gpuMs` field may repeat the last graph value on presentation sampling turns.
Compare `hold` (draw end to output release) and `gap` (release to next input)
with the frame interval and the baseline. Either can include playback pacing.
With native fences, `gpuQueue` estimates start-fence latency and `gpuIdleEst`
reports gaps before the next graph submission on adjacent measured frames.
A dash means no valid observations. Other GPU work may fill these gaps.

### Perfetto

Start a sustained run with Android trace markers enabled. In another terminal,
start the capture once playback has warmed up. Substitute your device serial.

```bash
TRACE=1 PIPELINE=1 tools/sustained-playback/run.sh SERIAL 60 artcnn-720
# Second terminal
tools/sustained-playback/trace.sh SERIAL 15 com.rinwave.media3.usershader.test
```

For Shader Lab, play a shader and run `tools/sustained-playback/trace.sh SERIAL`.
The script uses the device's perfetto command and saves the trace under
`build/sustained-playback/`. Open it in [Perfetto](https://ui.perfetto.dev/)
and search for `UserShader.`. Compare runs with tracing off to check overhead.

### Host timing and budget checks

```bash
HOST_TIMING=1 PIPELINE=1 tools/sustained-playback/run.sh SERIAL 120 artcnn-720
```

`hostUs` reports p50/p95 microseconds for each pass. `gpuChangePct` tracks
the change in median GPU duration after warm-up. `p95Alerts` lists stages
over budget among those with enough samples. `targetGiBps` models intermediate
texture traffic at the source frame rate, excluding external input and output.

### Compare direct output

Run each mode twice in reverse order for the second pair. Preserve each
result because the runner reuses the same filename for a device and case.

```bash
serial=SERIAL
for run in 1-copy 2-direct 3-direct 4-copy; do
  direct=1
  case "$run" in *-copy) direct=0 ;; esac
  DIRECT=$direct tools/sustained-playback/run.sh "$serial" 20 cnn-1080 > "$serial-$run.txt" || break
done
```

Check `direct=true` or `direct=false` in each case header. The script runs
the playback test only. To compare pixels on the synthetic input, run
the following after the test APK has been installed.

```bash
adb -s "$serial" shell am instrument -w -r \
  -e class com.rinwave.media3.usershader.DirectOutputTest \
  com.rinwave.media3.usershader.test/androidx.test.runner.AndroidJUnitRunner
```

See the [device results and known Adreno failure](../../docs/direct-output.md).

### Output buffer trials

```bash
for n in 1 2 3; do
  BUFFERS=$n PIPELINE=1 tools/sustained-playback/run.sh SERIAL 60 artcnn-720 cnn-720
done
```

The runner stores separate files ending in `-b1.txt`, `-b2.txt` or `-b3.txt`.
Check `buffers` in the header and `peak` in the pipeline snapshots. Compare
released FPS, output hold time, estimated GPU queue latency and graphics
memory. Reverse the order on repeat runs to check for temperature drift.

### Match shader outputs to Media3 release callbacks

Run a single 24 fps demo clip without looping. Requires Python 3.9+.

```bash
for stride in 1 2 3; do
  TIMELINE=1 STRIDE=$stride PIPELINE=1 tools/sustained-playback/run.sh SERIAL 10 artcnn-720
done
```

`STRIDE=1` keeps all frames. Values 2 and 3 put Media3's simple frame drop
effect before the shader, keeping one of every two or three input frames.
The original clip still runs at normal speed. `intentionalSkips` counts the
frames left out this way.

`TIMELINE=1` records up to 12,000 events including warm-up and limits runs
to 45 seconds. Each record contains stage, presentation timestamp in µs,
elapsed monotonic time in µs and framebuffer ID. The test dumps events only
after measurement. Run `python3 tools/sustained-playback/timeline.py LOG`
to reanalyze the saved instrumentation output. The analyzer matches texture
returns by framebuffer and metadata callbacks by unique PTS. It excludes
unreturned outputs at the window boundary from the unmatched count.
Media3 calls back just before it renders a frame, so this is a release decision,
not confirmation of panel scanout.

Use `ADAPTIVE=1` with the 24 fps demo to test the internal frame pacer.
Keep `STRIDE=1` to avoid a second drop stage. Add `PRECISION=mixed_storage`
or `PRECISION=mixed` to lower the [convolutions](../shader-precision/README.md). With internal pacing, timeline inputs include intentional
skips. Compare submitted, returned and matched counts separately.

```sh
ADAPTIVE=1 PIPELINE=1 TIMELINE=1 ./run.sh SERIAL 10 artcnn-720
ADAPTIVE=1 PRECISION=mixed PIPELINE=1 TIMELINE=1 ./run.sh SERIAL 10 artcnn-720
```

`MAX_STRIDE=4` lets the adaptive pacer go beyond 2. `FIXED=3` uses the internal
pacer with a constant stride instead.
