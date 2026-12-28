"""Rebuild the pinned ArtCNN C4F16 luma network. No shader parser or runtime dependency."""
import hashlib
from pathlib import Path
import re

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
SHADER = ROOT / "src/test/resources/usershader/ArtCNN_C4F16.glsl"
ORACLE = ROOT / "src/androidTest/assets/oracle"
CASES = ("", "-odd", "-checker", "-frame", "-live")


def layers():
    expected = "03d0b3d31cb82c898a94a46663021a3e8f02c5a21d69c5cfdf0208de4bfd453e"
    if hashlib.sha256(SHADER.read_text().encode()).hexdigest() != expected:
        raise ValueError("Review the pinned ArtCNN graph before changing the shader")
    passes = SHADER.read_text().split("//!DESC ")[1:]
    assert len(passes) == 8 and "Depth-To-Space" in passes[-1]
    for i, source in enumerate(passes[:-1]):
        # OHWI. Each GLSL matrix column multiplies one input component.
        inputs, outputs = (1 if i == 0 else 16), (4 if i == 6 else 16)
        kernel = np.full((outputs, 3, 3, inputs), np.nan, dtype=np.float32)
        bias = np.full(outputs, np.nan, dtype=np.float32)
        for group, values in re.findall(r"V4 result(\d) = V4\(([^)]+)\);", source):
            start = 4 * int(group)
            bias[start:start+4] = np.fromstring(values, sep=",")
        for group, values, block, x, y in re.findall(
                r"result(\d) \+= [MV]4\(([^)]+)\) \* inp_(\d)_(\d)_(\d);", source):
            start, channel = 4 * int(group), 4 * int(block)
            kernel[start:start+4, int(y), int(x), channel:channel+4] = (
                np.fromstring(values, sep=",").reshape(-1, 4).T)
        assert np.isfinite(kernel).all() and np.isfinite(bias).all()
        assert ("max(result0" in source) == (1 <= i <= 4)
        assert ("+ conv2d_mul" in source) == (i == 6)
        yield kernel, bias


def read(case):
    def pixels(name):
        with Image.open(ORACLE / f"{name}{case}.png") as image:
            return np.array(image, dtype=np.float32)[:, :, 0]
    return pixels("input-grey")[:, :, None] / 255, pixels("artcnn-c4f16")


def conv(x, kernel, bias):
    h, w, _ = x.shape
    padded = np.pad(x, ((1, 1), (1, 1), (0, 0)))
    result = np.broadcast_to(bias, (h, w, len(bias))).copy()
    for y in range(3):
        for col in range(3):
            result += padded[y:y+h, col:col+w] @ kernel[:, y, col, :].T.copy()
    return result


def unpack(x):
    h, w, _ = x.shape
    return x.reshape(h, w, 2, 2).transpose(0, 2, 1, 3).reshape(h*2, w*2).clip(0, 1) * 255


def infer(x, network, cast=lambda i, value: value, branch=None):
    for i, (kernel, bias) in enumerate(network):
        if i == 6:
            x = cast("add", x + skip)
        x = conv(x, kernel, bias)
        if 1 <= i <= 4:
            x = np.maximum(x, 0)
        x = cast(i, x)
        if i == 0:
            skip = x
            if branch is not None:
                x = branch(0, x)
    return x


def fp16(value):
    return value.astype(np.float16).astype(np.float32)


def weight8(kernel):
    scale = np.max(np.abs(kernel), axis=(1, 2, 3), keepdims=True) / 127
    return (kernel / scale).round() * scale


def calibrate(network, inputs=None, bits=8, margin=1.0):
    # Default calibration holds out both the illustration and live-action frames.
    ranges = {}

    def record(key, x):
        lo, hi = ranges.get(key, (0, 0))
        ranges[key] = min(lo, x.min()), max(hi, x.max())
        return x

    if inputs is None:
        inputs = (read(case)[0] for case in ("", "-checker"))
    for x in inputs:
        infer(x, network, record)

    levels = 2**bits - 1

    def quantize(key, x):
        lo, hi = ranges[key]
        scale = (hi - lo) * margin / levels
        zero = np.round(-lo * margin / scale)
        return (((x / scale).round() + zero).clip(0, levels) - zero) * scale

    return quantize


def variants(network):
    half = [(fp16(k), fp16(b)) for k, b in network]
    int8 = [(weight8(k), b) for k, b in network]
    quantize = calibrate(network)
    wide = calibrate(network, bits=16)
    narrow = calibrate(network, [read("-frame")[0]])
    padded = calibrate(network, bits=16, margin=1.05)
    mixed = half[:1] + int8[1:5] + half[5:]

    def middle(i, a):
        return quantize(i, a) if i in (1, 2, 3, 4) else fp16(a)

    return {
        "middle-8": lambda x: infer(fp16(x), mixed, middle, branch=quantize),
        "W8A16+5%": lambda x: infer(x, int8, padded),
        "FP16": lambda x: infer(fp16(x), half, lambda _, a: fp16(a)),
        "W8": lambda x: infer(x, int8),
        "A8": lambda x: infer(x, network, quantize),
        "W8A16": lambda x: infer(x, int8, wide),
        "W8A8-illustration": lambda x: infer(x, int8, narrow),
        "W8A8": lambda x: infer(x, int8, quantize),
    }


def stats(error):
    return f"{error.mean():.3f}/{np.percentile(error, 99):.3f}/{error.max():.3f}"


if __name__ == "__main__":
    network = list(layers())
    modes = variants(network)
    print(sum(w.size for w, _ in network), "MACs/input pixel")
    for case, tolerance in zip(CASES, (0.15, 0.15, 0.4, 0.2, 0.25)):
        x, oracle = read(case)
        y = unpack(infer(x, network))
        diff = np.abs(y.round() - oracle)
        print(case or "pattern", "oracle", stats(diff))
        assert diff.mean() < tolerance and diff.max() <= 2
        for name, run in modes.items():
            print(name, stats(np.abs(unpack(run(x)) - y)))
