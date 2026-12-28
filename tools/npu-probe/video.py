"""Sample eight 720p inputs and check precision and tile seams on the demo clip."""
import subprocess

import numpy as np

from artcnn import ROOT, infer, layers, stats, unpack, variants


def tiled(x, network, halo):
    # Only the interior sides take context. At the frame boundary every
    # convolution uses SAME padding, including layers with a nonzero bias.
    result = np.empty((*x.shape[:2], 4), dtype=np.float32)
    for y in range(0, x.shape[0], 180):
        for col in range(0, x.shape[1], 320):
            top, left = max(0, y - halo), max(0, col - halo)
            patch = x[top:y+180+halo, left:col+320+halo]
            out = infer(patch, network)
            result[y:y+180, col:col+320] = out[y-top:y-top+180, col-left:col-left+320]
    return result


def main():
    network = list(layers())
    modes = variants(network)
    clip = ROOT / "demo/src/main/res/raw/dusk.mp4"
    raw = subprocess.check_output([
        "ffmpeg", "-loglevel", "error", "-i", str(clip), "-vf",
        "select=not(mod(n\\,24)),crop=960:540:0:150,scale=1280:720:out_range=full",
        "-fps_mode", "passthrough", "-pix_fmt", "gray", "-f", "rawvideo", "-",
    ])
    frames = np.frombuffer(raw, np.uint8).reshape(8, 720, 1280, 1)
    for i, frame in enumerate(frames):
        x = frame.astype(np.float32) / 255
        reference = unpack(infer(x, network))
        print("frame", 24 * i, flush=True)
        for name, run in modes.items():
            error = np.abs(unpack(run(x)) - reference)
            print(name, stats(error), f">2: {100 * (error > 2).mean():.3f}%", flush=True)
        if i == 0:
            for halo in (0, 7):
                diff = np.abs(unpack(tiled(x, network, halo)) - reference)
                print("halo", halo, stats(diff), flush=True)
                if halo == 7:
                    assert diff.max() < 0.001


if __name__ == "__main__":
    main()
