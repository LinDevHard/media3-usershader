# Module Media3 UserShader

Runs mpv/libplacebo-style shaders as a Media3 `GlEffect` or on a `Bitmap`.

Start with [UserShaderParser][com.rinwave.media3.usershader.UserShaderParser]. Pass the
[ShaderDocument][com.rinwave.media3.usershader.ShaderDocument] that it returns to:

- [UserShaderGlEffect][com.rinwave.media3.usershader.UserShaderGlEffect] for video
- [UserShaderImageProcessor][com.rinwave.media3.usershader.UserShaderImageProcessor] for images
- [AdaptiveShaderEffect][com.rinwave.media3.usershader.AdaptiveShaderEffect] to choose the best shader
  that the device can run in time

Guides are in the [repository](https://github.com/LinDevHard/media3-usershader#readme).
