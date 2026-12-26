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

The test fails if playback stops, the graph falls back to passthrough, is rebuilt, or has the wrong
number of passes or output size. Speed never fails it. Each case prints ten slices, after ten seconds
of warm-up:

- `fps` counts frames that Media3 released for display. Judge speed by it. `dropped` is Media3's own
  count of late frames and misses some: at 2.4 frames a second it reported 24 of about 108 lost.
- `lost` is the number of frames that the clip has and Media3 did not release. It also counts frames
  lost because the app left the screen, so keep the test in front.
- `frameMs` is p50/p95 of the time between released frames, 41.7 at 24 frames a second.
- `gpuMs` is p50/p95 of `ShaderDiagnostics.gpuTimeNs`. Fences give elapsed time, so it grows when the
  GPU lowers its clock because it has time to spare.
- `samples` counts the timing samples: completed/delayed/dropped/disjoint, as in `ShaderDiagnostics.timingSamples`.
- `thermal` is Android's thermal status, 0 for none. `batteryC` is the battery temperature.
- `graphicsMiB` is the process's GPU memory, `graphMiB` the part planned for the shader graph.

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
