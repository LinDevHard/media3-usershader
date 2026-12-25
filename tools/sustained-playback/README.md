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
| `artcnn` | ArtCNN C4F16, too slow for real time; use it to see what dropped frames look like |

The height after the dash is the size of the clip. `cnn-2160`, which draws 8K, and `artcnn` are not in
the default list. The clip is 24 frames a second, H.264, scaled from the demo's 960x720 source.

The test fails if playback stops, the graph falls back to passthrough, is rebuilt, or has the wrong
number of passes or output size. Speed never fails it. Each case prints ten slices, after ten seconds
of warm-up:

- `fps` counts frames that Media3 released for display. Judge speed by it. `dropped` is Media3's own
  count of late frames and misses some: at 2.4 frames a second it reported 24 of about 108 lost.
- `frameMs` is p50/p95 of the time between released frames, 41.7 at 24 frames a second.
- `gpuMs` is p50/p95 of `ShaderDiagnostics.gpuTimeNs`. Fences give elapsed time, so it grows when the
  GPU lowers its clock because it has time to spare.
- `thermal` is Android's thermal status, 0 for none. `batteryC` is the battery temperature.
- `graphicsMiB` is the process's GPU memory, `graphMiB` the part planned for the shader graph.

Start with a cool device and more than half a charge. Note whether it was charging, since that heats it.
The results are also written to `build/sustained-playback/`.
