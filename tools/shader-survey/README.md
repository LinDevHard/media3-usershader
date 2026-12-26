# Shader survey

`survey.py` produces the data behind [shader-compatibility.md](../../docs/shader-compatibility.md): it
runs the same shaders through libplacebo and through this library on a device, then compares the pictures.

It needs Python 3 with NumPy and Pillow, plus what [the references](../shader-oracle/README.md) need
(a C compiler, ffmpeg, libplacebo) and `adb`. Everything it writes goes to `build/shader-survey/`.

```bash
./gradlew :assembleDebugAndroidTest
tools/shader-survey/survey.py fetch
tools/shader-survey/survey.py references
tools/shader-survey/survey.py run <adb serial> mali
tools/shader-survey/survey.py report mali
```

`report mali earlier-run` prints only the shaders whose result changed. `-k <regex>` limits any command
to matching names, such as `-k 'KrigBilateral|ravu'`. Runs on different devices can go in parallel.

To survey with the [translator](../../translator), build `:translator:assembleDebugAndroidTest` and add
`--translator` to `run`.

Keep the screen on: a phone that dozes runs the survey many times slower. A full run takes several minutes, mostly in the driver's compiler. If a shader ends the process, it is
recorded as `CRASH` and the run goes on.

## How shaders are compared

[corpus.tsv](corpus.tsv) lists each file with its pinned URL and hash, input picture, output scale and
planes. `fetch` stops if a file no longer matches its hash. The shaders have their own licenses and are not
stored here.

- Shaders with `CHROMA` hooks are compared on 4:2:0 planes.
- `//!OFFSET` is removed on both sides, because libplacebo leaves such output half a pixel off.
  Position is checked for a few of them by `UserShaderOracleTest`.

| Result | Meaning |
| --- | --- |
| `match` | Mean difference at most 1 step of 255, at most 2 % of pixels over 8 steps |
| `no effect` | Matches, but neither side changed the picture |
| `differs` | Runs, with a larger difference. Random grain always lands here |
| `other size`, `no reference` | Runs, but there is nothing to compare with |
| `inactive` | No pass ran at this scale |
| `fail`, `throw`, `crash` | Did not run |
