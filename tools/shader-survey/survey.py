#!/usr/bin/env python3
"""Runs the mpv shader corpus through libplacebo and a device, and compares the pictures.

    ./survey.py fetch                      download the pinned corpus
    ./survey.py references                 render libplacebo's pictures
    ./survey.py run <serial> <run>         run the corpus on a device
    ./survey.py report <run> [<earlier>]   print the table, or what changed since <earlier>

`-k <regex>` limits any command to matching shaders, `--translator` runs with the translator
artifact. See README.md.
"""
import argparse
import collections
import concurrent.futures as futures
import hashlib
import json
import re
import shutil
import subprocess
import sys
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WORK = ROOT / "build/shader-survey"
INPUTS = ROOT / "src/androidTest/assets/oracle"
APKS = {
    False: ("com.rinwave.media3.usershader.test", ROOT / "build/outputs/apk/androidTest/debug/media3-usershader-debug-androidTest.apk"),
    True: ("com.rinwave.media3.usershader.translator.test", ROOT / "translator/build/outputs/apk/androidTest/debug/translator-debug-androidTest.apk"),
}
PACKAGE = "com.rinwave.media3.usershader"
REMOTE = "/data/local/tmp/usershader-survey"
WIDTH, HEIGHT = 192, 108
OFFSET = re.compile(rb"(?m)^\s*//!OFFSET\b.*\n?")

Case = collections.namedtuple("Case", "name input scale planes sha256 url")


def load(pattern):
    lines = (HERE / "corpus.tsv").read_text().splitlines()
    cases = [Case(*line.split("\t")) for line in lines if line and not line.startswith("#")]
    return [case for case in cases if re.search(pattern, case.name)]


def size(case):
    return int(WIDTH * float(case.scale)), int(HEIGHT * float(case.scale))


def fetch(cases):
    folder = WORK / "corpus"
    folder.mkdir(parents=True, exist_ok=True)

    def get(case):
        path = folder / case.name
        if path.exists() and hashlib.sha256(path.read_bytes()).hexdigest() == case.sha256:
            return None
        try:
            with urllib.request.urlopen(case.url, timeout=45) as response:
                data = response.read()
        except OSError as error:
            return f"{case.name}: {error}"
        if hashlib.sha256(data).hexdigest() != case.sha256:
            return f"{case.name}: the file changed, {case.url}"
        path.write_bytes(data)
        return None

    with futures.ThreadPoolExecutor(16) as pool:
        problems = [p for p in pool.map(get, cases) if p]
    print(f"{len(cases) - len(problems)} of {len(cases)} files ready in {folder}")
    sys.exit("\n".join(problems) if problems else 0)


def shaders(cases):
    """Files as both sides get them: without //!OFFSET, which libplacebo leaves half a pixel off."""
    folder = WORK / "shaders"
    folder.mkdir(parents=True, exist_ok=True)
    for case in cases:
        (folder / case.name).write_bytes(OFFSET.sub(b"", (WORK / "corpus" / case.name).read_bytes()))
    return folder


def references(cases):
    folder, out = shaders(cases), WORK / "references"
    out.mkdir(exist_ok=True)
    flags = subprocess.run(["pkg-config", "--cflags", "--libs", "libplacebo"], capture_output=True, text=True, check=True)
    oracle = WORK / "placebo_oracle"
    source = ROOT / "tools/shader-oracle/placebo_oracle.c"
    subprocess.run(["cc", "-O2", "-Wall", "-o", oracle, source, *flags.stdout.split()], check=True)
    for name in {case.input for case in cases}:
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", INPUTS / f"input-{name}.png", "-pix_fmt", "rgb24", WORK / f"{name}.ppm"], check=True)

    def render(case):
        path = out / f"{case.name}.ppm"
        path.unlink(missing_ok=True)
        planes = [] if case.planes == "rgb" else [case.planes]
        command = [oracle, WORK / f"{case.input}.ppm", folder / case.name, path, *map(str, size(case)), *planes]
        try:
            log = subprocess.run(command, capture_output=True, text=True, errors="replace", timeout=60)
        except subprocess.TimeoutExpired:
            return case.name, "timed out"
        text = log.stdout + log.stderr
        bad = log.returncode != 0 or re.search(r"error:|failed", text, re.I)
        if bad:
            path.unlink(missing_ok=True)
        return case.name, text.strip()[-300:] if bad else None

    with futures.ThreadPoolExecutor(8) as pool:
        problems = [(n, p) for n, p in pool.map(render, cases) if p]
    print(f"{len(cases) - len(problems)} references in {out}")
    for name, problem in problems:
        print(f"no reference: {name}: {problem.splitlines()[0] if problem else ''}")


def run(cases, serial, name, translator, merging):
    package, apk = APKS[translator]
    results = f"/sdcard/Android/data/{package}/files/survey"
    folder = shaders(cases)
    push = WORK / f"push-{name}"
    shutil.rmtree(push, ignore_errors=True)
    push.mkdir()
    for case in cases:
        shutil.copy(folder / case.name, push / case.name)
    (push / "cases.tsv").write_text("".join(f"{c.name}\t{c.input}\t{c.scale}\n" for c in cases))

    def adb(*arguments, check=True):
        return subprocess.run(["adb", "-s", serial, *map(str, arguments)], capture_output=True, text=True, check=check)

    adb("shell", "rm", "-rf", REMOTE)
    adb("push", push, REMOTE)
    adb("shell", "chmod", "-R", "a+rX", REMOTE)
    adb("install", "-r", "-t", apk)
    adb("shell", "rm", "-rf", results, check=False)
    # A driver crash ends the process. The test then records that shader and goes on.
    for _ in range(50):
        log = adb(
            "shell", "am", "instrument", "-w", "-e", "class", f"{PACKAGE}.ShaderSurvey", "-e", "survey", REMOTE,
            "-e", "merging", "true" if merging else "false",
            f"{package}/androidx.test.runner.AndroidJUnitRunner", check=False,
        ).stdout
        if "OK (1 test)" in log:
            break
        print("restarted:", " ".join(log.split())[-160:], flush=True)
    out = WORK / "runs" / name
    shutil.rmtree(out, ignore_errors=True)
    out.parent.mkdir(exist_ok=True)
    adb("pull", results, out)
    adb("shell", "rm", "-rf", REMOTE)
    shutil.rmtree(push)
    print(f"{len((out / 'results.tsv').read_text().splitlines())} of {len(cases)} results in {out}")


def verdicts(cases, name):
    import numpy as np
    from PIL import Image

    def picture(path, target=None):
        image = Image.open(path).convert("RGB")
        if target:
            image = image.resize(target, Image.BILINEAR)
        return np.asarray(image).astype(int)

    out = WORK / "runs" / name
    rows = dict(line.split("\t", 1) for line in (out / "results.tsv").read_text().splitlines())
    result = {}
    for case in cases:
        if case.name not in rows:
            continue
        status, passes, _, _, message = rows[case.name].split("\t", 4)
        verdict, detail = status.lower(), message
        if status == "OK" and passes == "0":
            verdict, detail = "inactive", ""
        elif status == "OK":
            reference = WORK / "references" / f"{case.name}.ppm"
            ours = picture(out / f"{case.name}.png")
            verdict, detail = "no reference", ""
            if reference.exists():
                theirs = picture(reference)
                plain = picture(INPUTS / f"input-{case.input}.png", size(case))
                verdict, detail = "other size", f"{ours.shape[1]}x{ours.shape[0]}"
                if ours.shape == theirs.shape == plain.shape:
                    difference = abs(ours - theirs)
                    outliers = (difference.max(2) > 8).mean() * 100
                    effect = max(abs(ours - plain).mean(), abs(theirs - plain).mean())
                    close = difference.mean() <= 1 and outliers <= 2
                    verdict = "differs" if not close else "match" if effect > 0.05 else "no effect"
                    detail = f"max {difference.max()}, mean {difference.mean():.2f}, {outliers:.1f}% over 8"
        result[case.name] = (verdict, detail)
    return result


def report(cases, name, earlier):
    now = verdicts(cases, name)
    print(dict(collections.Counter(verdict for verdict, _ in now.values())))
    before = verdicts(cases, earlier) if earlier else {}
    for shader, (verdict, detail) in now.items():
        if not earlier:
            print(f"{shader}\t{verdict}\t{detail[-200:]}")
        elif before.get(shader, ("missing", ""))[0] != verdict:
            print(f"{shader}\t{before.get(shader, ('missing', ''))[0]} -> {verdict}\t{detail[-200:]}")
    (WORK / "runs" / name / "verdicts.json").write_text(json.dumps(now, indent=1))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["fetch", "references", "run", "report"])
    parser.add_argument("arguments", nargs="*")
    parser.add_argument("-k", default="", metavar="REGEX")
    parser.add_argument("--translator", action="store_true")
    parser.add_argument("--merging", action="store_true", help="run with diagnostics.passMergingEnabled")
    options = parser.parse_intermixed_args()
    cases = load(options.k)
    arguments = options.arguments
    if options.command == "fetch" and not arguments:
        fetch(cases)
    elif options.command == "references" and not arguments:
        references(cases)
    elif options.command == "run" and len(arguments) == 2:
        run(cases, *arguments, options.translator, options.merging)
    elif options.command == "report" and len(arguments) in (1, 2):
        report(cases, arguments[0], arguments[1] if len(arguments) == 2 else None)
    else:
        parser.error("wrong arguments for this command")


if __name__ == "__main__":
    main()
