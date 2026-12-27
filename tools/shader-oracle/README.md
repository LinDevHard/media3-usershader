# libplacebo references

`make-fixtures.sh` renders the references for `UserShaderOracleTest`. Cases, inputs and tolerances
are in [oracle-cases.txt](../../src/androidTest/assets/oracle-cases.txt).

The committed references were rendered on 25 December 2026 with libplacebo 7.360.1 on
MoltenVK 1.4.2 and ffmpeg 9.0.2 (macOS). A rerun reproduced the ten earlier files byte for byte.

- **Colour:** full-range BT.709 planes for `yuv` and `yuv420`, one sRGB plane for `rgb`. No dithering,
  linear light or colour mapping. Scaling between `PREKERNEL` and `POSTKERNEL` is bilinear, unless a case names another
  `scaler`: `bicubic` (Catmull-Rom) or `lanczos`.
- **Crop:** none in libplacebo. The odd inputs are the test pattern without its last row and column.
- **Video frame:** the first frame of `demo/src/main/res/raw/dusk.mp4`, cropped to 960x540 from row 150
  and scaled to 192x108. The clip is drawn by `tools/sample.py`, so it is free to redistribute. It is
  an illustration.
- **Live-action frame:** `live.png`, from frame 6600 of *Tears of Steel*,
  (CC) Blender Foundation | [mango.blender.org](https://mango.blender.org), under
  [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/). Changes: cropped to 960x540 at 940,130 and
  scaled to 192x108. The crop shows a street without the actor. `input-colour-live.png`,
  `input-grey-live.png` and every `*-live.png` reference are made from it and carry the same licence.
  Source: [graded_edit_final_06600.png](https://media.xiph.org/tearsofsteel/tearsofsteel-1080-png/graded_edit_final_06600.png)

## Added shader revisions

| Shader | Revision | License |
| --- | --- | --- |
| `ArtCNN_C4F16.glsl` | [`0837e53`](https://github.com/Artoriuz/ArtCNN/blob/0837e5326e710f49e2ab0a8d995da0708047442e/GLSL/ArtCNN_C4F16.glsl) | MIT, in the file |
| `CuNNy-2x12-DS.glsl` | [`906031b`](https://github.com/funnyplanter/CuNNy/blob/906031bb00c15dd6a6bbbaa21c0eb0b724ca8437/mpv/ds/CuNNy-2x12-DS.glsl) | LGPL-3.0-or-later, in the file |
| `SSimDownscaler.glsl` | [`e969b6a`](https://gist.githubusercontent.com/igv/36508af3ffc84410fe39761d6969be10/raw/e969b6a19cc9e4a92494421a7c29821607b9f91f/SSimDownscaler.glsl) | LGPL-3.0-or-later, in the file |

They are test resources and are not part of the published library.
