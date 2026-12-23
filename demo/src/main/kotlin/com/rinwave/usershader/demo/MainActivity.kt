package com.rinwave.usershader.demo

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.UserShaderGlEffect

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
    private lateinit var effect: UserShaderGlEffect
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
                    }, 1)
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
        body.put(label("Shader", 19), top = 14)
        body.put(group().apply {
            for (item in Look.entries) {
                val card = group(true).apply {
                    setPadding(dp(7), dp(7), dp(7), dp(4))
                    put(Landscape(context, item), h = 64)
                    put(label(item.label, 14).apply { gravity = Gravity.CENTER }, h = 36)
                    setOnClickListener {
                        look = item
                        select()
                        refreshPaused()
                    }
                }
                cards.add(card)
                put(card, 0, left = if (item.ordinal == 0) 0 else 10)
            }
        }, top = 12)
        strength = state?.getInt("strength", 1000) ?: 1000
        val amount = label("${strength / 10}%", 16, mint)
        body.put(group().apply {
            put(label("Intensity", 19), 0)
            put(amount, -2)
        }, top = 20)
        body.put(slider("Intensity") { value ->
            strength = value
            amount.text = "${value / 10}%"
            effect.parameters["strength"] = value / 1000f
            refreshPaused()
        }.apply { progress = strength }, h = 48)
        val percent = label("", 16, mint)
        val split = slider("Split position") { preview.onDrag(it / 1000f) }
        preview.onDrag = {
            preview.fraction = it
            split.progress = (it * 1000).toInt()
            percent.text = "${(it * 100 + .5f).toInt()}%"
            refreshPaused()
        }
        preview.onDrag(state?.getFloat("split") ?: .5f)
        body.put(group().apply {
            put(label("Split position", 19), 0)
            put(percent, -2)
        }, top = 8)
        body.put(split, h = 48)
        body.put(label("Drag the divider to compare. Tap here to center.", 14, muted).apply {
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
            card.isSelected = index == look.ordinal
            card.background = box(panel, 16, if (card.isSelected) mint else Color.TRANSPARENT)
        }
        effect = UserShaderGlEffect(UserShaderParser.parse(look.source)) { stats ->
            stats.degradedReason?.let { runOnUiThread { status.text = it } }
        }
        effect.parameters["strength"] = strength / 1000f
        player?.setVideoEffects(listOf(effect.withComparison { preview.fraction }))
    }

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
        if (requestCode == 1 && resultCode == RESULT_OK) data?.data?.let { load(it) }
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
        out.putFloat("split", preview.fraction)
        out.putInt("look", look.ordinal)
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
}
