#!/usr/bin/env python3
"""Compares the static cost of each precision on a Mali GPU with Arm's Mali Offline Compiler.

Prints work registers, stack spilling, the share of 16-bit arithmetic and the cycles of the longest
path for every pass, and writes all of it as JSON. Fails when a lower precision makes a pass spill
more or raises its cost by more than --tolerance percent.
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path


def measure(malioc, core, file):
    run = subprocess.run([malioc, "--compute", "-c", core, "--format", "json", str(file)], capture_output=True, text=True)
    # 1 is a shader that does not compile, with a JSON report. Anything else is a broken setup.
    if run.returncode == 1:
        return {"error": run.stdout.strip()}
    if run.returncode:
        sys.exit(f"{malioc} failed for {file}:\n{run.stdout}{run.stderr}")
    shader = json.loads(run.stdout)["shaders"][0]
    variant = shader["variants"][0]
    properties = {p["name"]: p["value"] for p in variant["properties"]}
    performance = variant["performance"]
    cycles = performance["longest_path_cycles"]["cycle_count"]
    # A loop without a known bound has no longest path. All instructions together still compare.
    path = "longest"
    if any(c is None for c in cycles):
        path, cycles = "total", performance["total_cycles"]["cycle_count"]
    return {
        "properties": properties,
        "path": path,
        "cycles": dict(zip(performance["pipelines"], cycles)),
    }


def spilled(result):
    """Bytes per thread that did not fit into the registers. Older GPUs report only whether there are any."""
    properties = result["properties"]
    return properties.get("stack_spill_bytes", int(bool(properties.get("has_stack_spilling"))))


def problems(before, after, tolerance):
    if "error" in after:
        return [] if "error" in before else ["does not compile"]
    if "error" in before:
        return []
    found = []
    if spilled(after) > spilled(before):
        found.append(f"spills {spilled(after)} bytes of registers instead of {spilled(before)}")
    old, new = max(before["cycles"].values()), max(after["cycles"].values())
    if before["path"] == after["path"] and new > old * (1 + tolerance / 100):
        found.append(f"costs {new:.2f} cycles instead of {old:.2f}")
    return found


def row(result):
    if "error" in result:
        return "does not compile"
    p, cycles = result["properties"], result["cycles"]
    fp16 = p.get("fp16_arithmetic")
    return "{:>4} {:>6} {:>6} {:>9.2f}  {}".format(
        p.get("work_registers_used", "?"), spilled(result),
        "?" if fp16 is None else f"{fp16:.0f}%", max(cycles.values()),
        " ".join(f"{name}={value:.2f}" for name, value in cycles.items()))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("dump", type=Path, help="directory with high/ and other modes, see README.md")
    parser.add_argument("--core", default="Mali-G715")
    parser.add_argument("--malioc", default=os.environ.get("MALIOC", "malioc"))
    parser.add_argument("--json", type=Path, help="write every measurement here")
    parser.add_argument("--tolerance", type=float, default=5)
    options = parser.parse_args()
    if not shutil.which(options.malioc):
        sys.exit("malioc not found. It is part of Arm Performance Studio. Set MALIOC or --malioc.")
    modes = ["high", *sorted(d.name for d in options.dump.iterdir() if d.is_dir() and d.name != "high")]
    files = sorted(f.name for f in (options.dump / "high").glob("*.comp"))
    if not files or len(modes) < 2:
        sys.exit(f"{options.dump} has nothing to compare")

    jobs = [(f, m) for f in files for m in modes]
    with ThreadPoolExecutor() as pool:
        measured = pool.map(lambda job: measure(options.malioc, options.core, options.dump / job[1] / job[0]), jobs)
    results = {f: {} for f in files}
    for (file, mode), result in zip(jobs, measured):
        results[file][mode] = result

    failed = 0
    print(f"{options.core}\n{'':14} regs  spill  fp16    cycles  by unit")
    for file, by_mode in results.items():
        print(file)
        for mode in modes:
            print(f"  {mode:13}{row(by_mode[mode])}")
            for problem in problems(by_mode["high"], by_mode[mode], options.tolerance) if mode != "high" else []:
                failed += 1
                print(f"  FAIL {mode}: {problem}")
    if options.json:
        options.json.write_text(json.dumps({"core": options.core, "passes": results}, indent=2) + "\n")
    if all("error" in r["high"] for r in results.values()):
        sys.exit("no shader compiled")
    print(f"{failed} problems")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
