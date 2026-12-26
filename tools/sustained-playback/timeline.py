"""Summarize a short, non-looping SustainedPlayback run with timeline=true."""
import re
import sys
from pathlib import Path
from statistics import median


def summarize(text):
    events = [row.split(",") for chunk in re.findall(r"sustained=events=([^\r\n]+)", text)
              for row in chunk.split(";")]
    if not events or events[-1][0] != "stop":
        raise ValueError("Missing or truncated timeline. Use a shorter run with TIMELINE=1.")
    stamps = {}
    held = {}
    for stage, pts, time, fbo in events:
        pts, time = int(pts), int(time)
        if stage == "flush":
            if "start" in stamps:
                raise ValueError("Flush during measurement")
            held.clear()
            continue
        if stage == "out":
            held[fbo] = pts
        if stage == "return":
            pts = held.pop(fbo)
        stage_times = stamps.setdefault(stage, {})
        if pts in stage_times:
            raise ValueError("Repeated PTS. Use a clip longer than the run.")
        stage_times[pts] = time
    start, stop = stamps["start"][-1], stamps["stop"][-1]
    display = stamps.get("display", {})
    entered = {p for p, t in stamps["in"].items() if start <= t < stop}
    submitted = entered.intersection(stamps["out"])
    returned = submitted.intersection(stamps["return"])
    shown = returned.intersection(display)
    rates = sum(start <= t < stop for t in display.values()) * 1e6 / (stop - start)
    print(f"releasedFPS={rates:.2f} inputs={len(entered)} submitted={len(submitted)} "
          f"returned={len(returned)} matched={len(shown)} unmatched={len(returned - shown)}")
    for name, group in [("matched", shown), ("unmatched", returned - shown)]:
        if group:
            holds = [(stamps["return"][p] - stamps["out"][p]) / 1000 for p in group]
            print(f"  {name} medianHoldMs={median(holds):.2f}")


if __name__ == "__main__":
    for path in sys.argv[1:]:
        print(path)
        summarize(Path(path).read_text())
