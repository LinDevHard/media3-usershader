package com.rinwave.usershader.demo

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderGraphRuntimeStats
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.ShaderProgramCache
import com.rinwave.media3.usershader.UserShaderGlEffect
import kotlin.concurrent.thread

@UnstableApi
class MainActivity : Activity(), Player.Listener {
    private val sample by lazy { Uri.parse("android.resource://$packageName/${R.raw.dusk}") }
    private lateinit var uri: Uri
    private lateinit var preview: ComparisonView
    private lateinit var play: ImageButton
    private lateinit var timeline: SeekBar
    private lateinit var clock: TextView
    private lateinit var status: TextView
    private lateinit var restore: TextView
    private val cards = mutableListOf<View>()
    @Volatile private lateinit var effect: UserShaderGlEffect
    private lateinit var toggle: Switch
    private lateinit var report: TextView
    private lateinit var localName: TextView
    private lateinit var intensity: View
    @Volatile private var graph: ShaderGraphRuntimeStats? = null
    private val programCache by lazy { ShaderProgramCache(this) }
    /** Kept over rotation, but not over a restart: a shader that broke the app must not run again by itself. */
    private var local: LocalShader? = null
    private var enabled = true
    private var strength = 1000
    private var look = Look.entries.first()
    private var player: ExoPlayer? = null
    private var position = 0L
    private var autoplay = true

    private fun label(value: String, size: Int, color: Int = Color.WHITE) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (size >= 17) paint.isFakeBoldText = true
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun group(vertical: Boolean = false) = LinearLayout(this).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun LinearLayout.put(child: View, w: Int = -1, h: Int = -2, top: Int = 0, left: Int = 0) {
        addView(child, LinearLayout.LayoutParams(if (w > 0) dp(w) else w, if (h > 0) dp(h) else h,
            if (w == 0) 1f else 0f).apply { topMargin = dp(top); leftMargin = dp(left) })
    }

    private fun slider(name: String, change: (Int) -> Unit) = SeekBar(this).apply {
        contentDescription = name
        max = 1000
        thumbTintList = ColorStateList.valueOf(mint)
        progressTintList = thumbTintList
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                if (user) change(value)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        uri = state?.getString("uri")?.let(Uri::parse) ?: sample
        position = state?.getLong("position") ?: 0L
        autoplay = state?.getBoolean("play") ?: true
        look = Look.entries[state?.getInt("look") ?: 0]
        enabled = state?.getBoolean("enabled", true) ?: true
        local = lastNonConfigurationInstance as? LocalShader
        preview = ComparisonView(this)
        val body = group(true)
        body.setPadding(dp(20), dp(18), dp(20), dp(32))
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.rgb(16, 19, 25))
            addView(body)
        })
        body.put(group().apply {
            put(ImageView(context).apply { setImageResource(R.drawable.icon) }, 32, 32)
            put(label("Shader Lab", 24), 0, left = 10)
            put(label("Open video", 14, mint).apply {
                gravity = Gravity.CENTER
                background = box(panel, 24)
                setOnClickListener {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        type = "video/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }, OPEN_VIDEO)
                }
            }, 108, 48)
        })
        body.put(preview, top = 20)
        play = ImageButton(this).apply {
            background = box(mint, 24)
            setColorFilter(Color.BLACK)
            setOnClickListener { player?.run { playWhenReady = !playWhenReady } }
        }
        timeline = slider("Playback position") { value ->
            player?.run { if (duration > 0) seekTo(duration * value / 1000) }
        }
        clock = label("", 13)
        body.put(group().apply {
            put(play, 48, 48)
            put(timeline, 0, 48)
            put(clock, -2)
        }, top = 16)
        status = label("", 14, muted)
        restore = label("Use sample", 14, mint).apply { setOnClickListener { load(sample) } }
        body.put(group().apply {
            put(status, 0)
            put(restore, -2, 48)
        }, h = 48)
        toggle = Switch(this).apply {
            contentDescription = "Shader on"
            isChecked = enabled
            thumbTintList = ColorStateList.valueOf(mint)
            setOnCheckedChangeListener { _, on ->
                enabled = on
                select()
                refreshPaused()
            }
        }
        body.put(group().apply {
            put(label("Shader", 19), 0)
            put(label("Open shader", 14, mint).apply {
                gravity = Gravity.CENTER
                background = box(panel, 24)
                setOnClickListener {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        // Shader files have no registered type.
                        type = "*/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }, OPEN_SHADER)
                }
            }, 116, 48)
            put(toggle, -2, 48, left = 10)
        }, top = 14)
        body.put(group().apply {
            for (item in Look.entries) {
                val card = group(true).apply {
                    setPadding(dp(7), dp(7), dp(7), dp(4))
                    put(Landscape(context, item), h = 64)
                    put(label(item.label, 14).apply { gravity = Gravity.CENTER }, h = 36)
                    setOnClickListener {
                        look = item
                        local = null
                        select()
                        refreshPaused()
                    }
                }
                cards.add(card)
                put(card, 0, left = if (item.ordinal == 0) 0 else 10)
            }
        }, top = 12)
        localName = label("", 14, mint)
        body.put(localName, top = 10)
        report = label("", 13, muted).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = box(panel, 16)
            setTextIsSelectable(true)
        }
        body.put(report, top = 12)
        val controls = group(true)
        intensity = controls
        strength = state?.getInt("strength", 1000) ?: 1000
        val amount = label("${strength / 10}%", 16, mint)
        controls.put(group().apply {
            put(label("Intensity", 19), 0)
            put(amount, -2)
        }, top = 20)
        controls.put(slider("Intensity") { value ->
            strength = value
            amount.text = "${value / 10}%"
            if (local == null && enabled) effect.parameters["strength"] = value / 1000f
            refreshPaused()
        }.apply { progress = strength }, h = 48)
        body.put(controls)
        val percent = label("", 16, mint)
        val split = slider("Split position") { preview.onDrag(it / 1000f) }
        preview.onDrag = {
            preview.fraction = it
            split.progress = (it * 1000).toInt()
            percent.text = "${(it * 100 + .5f).toInt()}%"
            refreshPaused()
        }
        preview.onDrag(state?.getFloat("split") ?: .5f)
        preview.comparing = state?.getBoolean("comparing", true) ?: true
        val comparisonControls = group(true)
        comparisonControls.visibility = if (preview.comparing) View.VISIBLE else View.GONE
        body.put(Switch(this).apply {
            text = "Compare with original"
            setTextColor(mint)
            isChecked = preview.comparing
            setOnCheckedChangeListener { _, on ->
                preview.comparing = on
                comparisonControls.visibility = if (on) View.VISIBLE else View.GONE
                select()
                refreshPaused()
            }
        }, h = 48)
        body.put(comparisonControls)
        comparisonControls.put(group().apply {
            put(label("Split position", 19), 0)
            put(percent, -2)
        }, top = 8)
        comparisonControls.put(split, h = 48)
        comparisonControls.put(label("Drag the divider to compare. Tap here to center.", 14, muted).apply {
            setOnClickListener { preview.onDrag(.5f) }
        }, h = 48)
    }

    private fun refreshPaused() {
        player?.run { if (!playWhenReady && duration > 1) {
                // Media3 can skip seeks within the current millisecond.
                val target = currentPosition xor 1L
                seekTo(if (target < duration) target else duration - 2)
            } }
    }

    private fun select() {
        cards.forEachIndexed { index, card ->
            card.isSelected = local == null && index == look.ordinal
            card.background = box(panel, 16, if (card.isSelected) mint else Color.TRANSPARENT)
        }
        val shader = local
        localName.text = shader?.let { "From file: ${it.name}" }
        localName.visibility = if (shader == null) View.GONE else View.VISIBLE
        intensity.visibility = if (shader == null) View.VISIBLE else View.GONE
        graph = null
        val document = when {
            // An empty document is a no-op: Media3 leaves the effect out.
            !enabled -> ShaderDocument.EMPTY
            shader != null -> shader.document
            else -> UserShaderParser.parse(look.source)
        }
        lateinit var created: UserShaderGlEffect
        created = UserShaderGlEffect(document) { stats ->
            // The previous effect may still report while it is being replaced.
            if (created === effect) graph = stats
        }
        effect = created
        effect.programCache = programCache
        effect.diagnostics.passProfilingEnabled = true
        effect.diagnostics.pipelineProfilingEnabled = true
        effect.diagnostics.tracingEnabled = true
        effect.diagnostics.hostProfilingEnabled = true
        effect.diagnostics.maxGraphBytes = MAX_GRAPH_BYTES
        if (enabled && shader == null) effect.parameters["strength"] = strength / 1000f
        showReport()
        val videoEffect = if (preview.comparing) effect.withComparison { preview.fraction } else effect
        player?.setVideoEffects(listOf(videoEffect))
    }

    private fun showReport() {
        val text = if (!enabled) "Shader off" else effect.diagnostics.run {
            val targetFps = player?.let { p ->
                p.videoFormat?.frameRate?.toDouble()?.times(p.playbackParameters.speed)
            }?.takeIf { it.isFinite() && it > 0 }
            graphReport(
                graph, plannedMemory, gpuTimingMethod, gpuTimeNs, timingSamples,
                passTimings, framePipeline, hostTimings, traffic, targetFps, directRenderingActive,
            )
        }
        // Setting the same text would drop the user's selection.
        if (report.text.toString() != text) report.text = text
    }

    private fun openShader(source: Uri) {
        thread {
            val result = runCatching { LocalShader.read(contentResolver, source) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess(::askForTrust).onFailure {
                    AlertDialog.Builder(this).setTitle("Cannot open this shader")
                        .setMessage(it.message ?: it.javaClass.simpleName)
                        .setPositiveButton("Close", null).show()
                }
            }
        }
    }

    private fun askForTrust(shader: LocalShader) {
        val size = Formatter.formatShortFileSize(this, shader.bytes.toLong())
        AlertDialog.Builder(this).setTitle("Run this shader?")
            .setMessage(
                "${shader.name}\n$size\n\n" +
                    "A shader is a program for your GPU. A faulty or malicious one can freeze the screen " +
                    "or restart the device. Run it only if you trust where it came from.\n\n" +
                    "The switch next to “Open shader” turns it off.",
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Run shader") { _, _ ->
                local = shader
                if (enabled) select() else toggle.isChecked = true
                refreshPaused()
            }.show()
    }

    override fun onRetainNonConfigurationInstance(): Any? = local

    private fun load(source: Uri, start: Long = 0) {
        uri = source
        position = start
        restore.visibility = if (uri == sample) View.GONE else View.VISIBLE
        status.text = if (uri == sample) "Dusk on the lake" else "Local video"
        player?.run {
            setMediaItem(MediaItem.fromUri(uri), start)
            prepare()
        }
    }

    @Deprecated("Platform document picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val picked = data?.data?.takeIf { resultCode == RESULT_OK } ?: return
        if (requestCode == OPEN_VIDEO) load(picked)
        if (requestCode == OPEN_SHADER) openShader(picked)
    }

    override fun onStart() {
        super.onStart()
        // The emulator goldfish decoder can fail after successful initialization.
        val renderers = DefaultRenderersFactory(this).setMediaCodecSelector { mime, secure, tunnel ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunnel)
                .sortedBy { it.name.startsWith("c2.goldfish.") }
        }
        player = ExoPlayer.Builder(this, renderers).build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
            setVideoTextureView(preview.video)
            addListener(this@MainActivity)
            playWhenReady = autoplay
        }
        select()
        load(uri, position)
        tick.run()
    }

    private fun time(ms: Long) = "${ms / 60000}:${(ms / 1000 % 60).toString().padStart(2, '0')}"

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val length = p.duration.coerceAtLeast(0)
            if (!timeline.isPressed && length > 0) timeline.progress = (p.currentPosition * 1000 / length).toInt()
            clock.text = "${time(p.currentPosition)} / ${time(length)}"
            showReport()
            preview.postDelayed(this, 200)
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        preview.keepScreenOn = player.isPlaying
        play.contentDescription = if (player.playWhenReady) "Pause" else "Play"
        play.setImageResource(if (player.playWhenReady) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
    }

    override fun onVideoSizeChanged(size: VideoSize) {
        if (size.width > 0 && size.height > 0) preview.aspect = size.width * size.pixelWidthHeightRatio / size.height
    }

    override fun onPlayerError(error: PlaybackException) {
        status.text = error.errorCodeName
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("uri", uri.toString())
        out.putLong("position", player?.currentPosition ?: position)
        out.putBoolean("play", player?.playWhenReady ?: autoplay)
        out.putInt("strength", strength)
        out.putBoolean("comparing", preview.comparing)
        out.putFloat("split", preview.fraction)
        out.putInt("look", look.ordinal)
        out.putBoolean("enabled", enabled)
    }

    override fun onStop() {
        preview.removeCallbacks(tick)
        player?.run {
            position = currentPosition
            autoplay = playWhenReady
            removeListener(this@MainActivity)
            release()
        }
        player = null
        super.onStop()
    }

    private companion object {
        const val OPEN_VIDEO = 1
        const val OPEN_SHADER = 2
        const val MAX_GRAPH_BYTES = 512L * 1024 * 1024
    }
}
