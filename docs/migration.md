# Migration

What an app may have to change when it moves to a new version. Every release is listed in the
[changelog](../CHANGELOG.md).

## Enums may grow

A minor version may add values to any public enum of the library, such as `SelectionReason`, `CandidateStatus` or
`ShaderOptimization`. Give every `when` over them an `else`, also where the compiler does not ask for one:

```kotlin
fun describe(reason: SelectionReason): String = when (reason) {
    SelectionReason.START -> "Start"
    SelectionReason.SUSTAINED_LOAD -> "Overload"
    else -> reason.name
}
```

Without `else`, the source no longer compiles against the new version. Code that is already compiled, for example in another
library, throws `NoWhenBranchMatchedException` when it gets a new value. Do not store or compare `ordinal`: new values may
come between old ones. Names stay.

Patch versions add no values, and this page names each new one. A new subtype of a sealed type, such as `ShaderScaler`,
counts as a breaking change.

## From 0.4.1 to 0.5.0

### New enum values

| Value | Meaning | What to do |
| --- | --- | --- |
| `SelectionReason.RECOVERED` | A heavier shader returned after an overload. Only with `qualityRecoveryEnabled`, which is off by default | Treat it as a normal change of the shader |
| `SelectionReason.FRAMES_DROPPED` | A lighter shader took over because the player kept losing frames. Only after `reportDroppedFrames`, which `ExoPlayerFeedback` calls | Treat it like `SUSTAINED_LOAD` |
| `SelectionReason.RATE_CHANGED` | The shader was chosen again because `targetFps` changed. Only if your app or `ExoPlayerFeedback` changes it | Treat it like `SIZE_CHANGED` |
| `ShaderOptimization.NARROW_TARGETS` | An entry of `optimizationRefusals` is about [narrow targets](performance.md#narrow-targets-050). They are **on by default** | Log it like the others |

An app that turns on none of the new options never gets the three new reasons. It can get `NARROW_TARGETS`.
An exhaustive `when` needs an `else` in every case, or it does not compile.

### Several entries for one candidate

`ShaderSelection.candidates` had one entry per candidate. Now a `ShaderCandidate` with several `allowedPrecisions` can have
one for each precision. **Do not match the entries by index** with the list that you passed to `AdaptiveShaderEffect`:

```kotlin
// Before
val report = selection.candidates[candidates.indexOf(candidate)]

// Now
val reports = selection.candidates.filter { it.candidate === candidate }
val running = selection.candidates.find { it.status == CandidateStatus.SELECTED }
```

`CandidateReport.computePrecision` tells the entries apart. The order is still that of your list. A precision that would run the
same programs as an earlier one has no entry, so the number of entries is not the number of allowed precisions either.

### Another shader may be chosen

`AdaptiveShaderEffect` now measures each shader on [four pictures](adaptive.md#why-one-colour-is-not-enough) and takes the
slowest, so a shader that skips flat areas may no longer fit. Times saved by 0.4.1 are measured again: call `prepare` before
the first playback, or that start takes longer.
