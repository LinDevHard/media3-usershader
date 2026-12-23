# Changelog

## 0.1.2

- License the original Media3 UserShader code under Apache-2.0. Include the license and attribution in the distribution and update Maven metadata.
- Versions 0.1.0 and 0.1.1 retain their original GPL v3 terms. No runtime or public API changes.

## 0.1.1

- Reject malformed RPN, non-finite arithmetic and out-of-range dimensions through the shader validation API.
- Check output, intermediate, LUT and storage image dimensions against the GPU limit before allocating graph textures. Prevent overflow when validating LUT byte counts.
- Reuse same-size RGBA16F targets after their last read. Compute passes and fragment passes containing `discard` retain dedicated targets.
- Restore the caller's EGL display, context and read/draw surfaces after GPU probes, image processing and close.
- Add CI checks and manual, tag-gated Maven Central publishing.

No public API changes. Android API 26 and Media3 1.11.1 remain the baseline.

## 0.1.0

Initial standalone release of the Media3 shader runtime and bitmap processor.
