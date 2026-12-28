# Architecture

For people who change the library. Everything under `internal/` can change in any release.

```mermaid
flowchart TD
    text["Shader text"] --> parser["UserShaderParser"] --> document["ShaderDocument"]
    document --> planner["ShaderGraphPlanner"] --> plan["GraphPlan"]
    plan --> prepare["prepareGraph"] --> prepared["PreparedGraph"]
    prepared --> compiler["GraphCompiler"] --> compiled["CompiledGraph"]
    compiled --> storage["GraphStorage"] --> executor["GraphExecutor"]
    executor --> presenter["FramePresenter"] --> output["Media3 output texture"]
    executor -. "direct output" .-> output
```

## Entry points

`UserShaderGlEffect` gives Media3 a `UserShaderProgram`. `UserShaderImageProcessor` runs the same program in
an offscreen EGL context of its own. `AdaptiveShaderEffect` measures its candidates and puts a
`SwitchingShaderProgram` in front of the chosen one, so that another shader can take over between two frames.

## From text to frames

1. **Parse.** `UserShaderParser` turns the `//!` directives into passes, textures, buffers and parameters.
   GLSL bodies stay text.
2. **Plan.** `ShaderGraphPlanner` decides for one video size which passes run, in which order and at
   which size. `FrameStages` follows the frame between them and inserts the `SyntheticPasses` that split it into
   planes, change the colour state or scale it.
3. **Prepare.** `prepareGraph` merges passes and packs luma where the source proves that this is safe.
   `TargetAllocation` lets passes share textures, and `TargetChannels` finds those that need fewer channels.
4. **Compile.** `ShaderPreamble` writes the GLSL ES around each body. `GraphCompiler` links the programs, or
   takes them from `ShaderProgramCache`. When the driver rejects an optimized pass, it goes back to the plain
   one. A rejected desktop GLSL shader goes through the optional translator.
5. **Allocate.** `GraphStorage` creates the textures, framebuffers, LUTs, images and buffers.
6. **Draw.** `GraphExecutor` resolves all bindings once. After that a frame only repeats the GL calls.
7. **Present.** `FramePresenter` copies the result to the texture of Media3, undoes `//!OFFSET` and draws the
   comparison. A graph with direct output does not need it.

A new video size starts over from step 2. If the graph cannot be built, `UserShaderProgram` releases it and shows
the original frames, with the cause in `degradedReason`. An error while drawing goes to the player instead.

## Packages

| Package | Content |
| --- | --- |
| root | The public API. `explicitApi()` is on |
| `internal/parser` | Parsed blocks and size expressions |
| `internal/graph` | Planning, texture sharing, memory and traffic estimates |
| `internal/optimization` | Rewrites of passes, each with the proof that it is safe |
| `internal/glsl` | Tokenizer, preamble and adaptations to GLSL ES |
| `internal/gl` | Compilation, EGL and ownership of GL objects |
| `internal/runtime` | The Media3 program and the parts that it consists of |
| `internal/adaptive` | Measuring, saving and choosing shaders |
| `internal/profiling` | GPU timers, frame pipeline and traces |

Planning and the rewrites of passes run without GL, so unit tests cover them. The optional translator is a separate module, found through `ServiceLoader`. Another one, `exoplayer`,
passes events of the player to `AdaptiveShaderEffect` and keeps the library free of a dependency on ExoPlayer.

## Rules to keep

- GL objects belong to a `ResourceScope` from the moment they exist, also when a later step fails.
- Whatever can be resolved before the first frame is. The draw path of `GraphExecutor` creates no objects per pass.
- An optimization that cannot be proven safe is left out, and the reason goes to `optimizationRefusals`.
- GL calls run on the thread that holds the context: the GL thread of Media3, or the caller of the image processor.

The measurements behind the optimizations: [direct output](direct-output.md), [pass merging](pass-merging.md),
[luma packing](luma-packing.md), [narrow targets](narrow-targets.md), [compute precision](compute-precision.md),
[startup](startup.md).
