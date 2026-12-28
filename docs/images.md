# Images

Pass the `grayscale` document from the [quick start](../README.md#video) to this function on a worker thread.
The result contains a new `bitmap` and the graph's `stats`.

```kotlin
import android.graphics.Bitmap
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderImageProcessor
import com.rinwave.media3.usershader.UserShaderImageResult

@UnstableApi
fun processImage(input: Bitmap, shader: ShaderDocument): UserShaderImageResult =
    UserShaderImageProcessor(shader).use { it.process(input) }
```

Processing blocks until GPU readback finishes. Output is opaque sRGB, so
transparent inputs can have dark edges. Keep one processor for several images and
close it after the last: images of the same size then share the compiled graph and,
since 0.4.0, the textures and the read-back buffer. They stay allocated until `close()`.

**0.4.0** · `processAll` is faster for many images. It prepares the next image while the GPU
works on the last one:

```kotlin
UserShaderImageProcessor(shader).use { processor ->
    // `inputs` may decode lazily: at most two results are held at a time.
    processor.processAll(inputs) { result -> save(result.bitmap) }
}
```

Results arrive in order on the calling thread. The first failure ends the batch.

Milliseconds per image on Adreno 730, with 12 images in a row. The gain comes from
less waiting, so it is smaller when the shader itself takes most of the time:

| Shader and input | `process` before 0.4.0 | `process` | `processAll` |
| --- | ---: | ---: | ---: |
| Blur, 1920×1080 | 13.3 | 9.8 | 7.3 |
| Blur, 3840×2160 | 42.6 | 38.9 | 20.9 |
| Anime4K x2 S, 1280×720 | 31.7 | 29.1 | 10.0 |
| Anime4K x2 S, 1920×1080 | 68.5 | 51.0 | 20.8 |
| Anime4K x2 S, 3840×2160 | 160.2 | 126.0 | 88.8 |

The same on Mali-G715, where single runs differed by up to two times. `processAll` was
2.0 to 5.1 times faster than the old `process` in both runs; this is the second one:

| Shader and input | `process` before 0.4.0 | `process` | `processAll` |
| --- | ---: | ---: | ---: |
| Blur, 1920×1080 | 19.6 | 10.8 | 6.6 |
| Blur, 3840×2160 | 90.0 | 58.2 | 34.9 |
| Anime4K x2 S, 1280×720 | 58.6 | 44.6 | 15.7 |
| Anime4K x2 S, 1920×1080 | 88.6 | 46.5 | 25.7 |
| Anime4K x2 S, 3840×2160 | 406.8 | 181.0 | 106.1 |
