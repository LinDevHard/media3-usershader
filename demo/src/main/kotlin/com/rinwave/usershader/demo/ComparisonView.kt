package com.rinwave.usershader.demo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import kotlin.math.min
import kotlin.math.roundToInt

internal val mint = Color.rgb(149, 245, 209)
internal val muted = Color.rgb(165, 174, 184)
internal val panel = Color.rgb(29, 33, 41)
internal fun Context.dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
internal fun Context.box(fill: Int, radius: Int, stroke: Int = Color.TRANSPARENT) =
    GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

/** Keep the split fraction relative to the video, even for letterboxed portrait files. */
internal class ComparisonView(context: Context) : FrameLayout(context) {
    val video = TextureView(context)
    var aspect = 4f / 3
        set(value) { field = value; requestLayout() }
    var comparing = true
        set(value) { field = value; invalidate() }
    var onDrag: (Float) -> Unit = {}
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    @Volatile var fraction = .5f
        set(value) { field = value; invalidate() }

    init {
        background = context.box(Color.BLACK, 20)
        clipToOutline = true
        addView(video)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = min(w * 3 / 4, context.dp(430))
        setMeasuredDimension(w, h)
        video.measure(
            MeasureSpec.makeMeasureSpec(min(w, (h * aspect).roundToInt()), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(min(h, (w / aspect).roundToInt()), MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = (width - video.measuredWidth) / 2
        val y = (height - video.measuredHeight) / 2
        video.layout(x, y, x + video.measuredWidth, y + video.measuredHeight)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!comparing || video.width == 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
        }
        onDrag(((event.x - video.left) / video.width).coerceIn(0f, 1f))
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!comparing) return
        val x = video.left + video.width * fraction
        val y = height * .5f
        val d = density
        paint.color = Color.WHITE
        paint.strokeWidth = 2 * d
        canvas.drawLine(x, video.top.toFloat(), x, video.bottom.toFloat(), paint)
        val handle = x.coerceIn(18*d, width-18*d)
        canvas.drawCircle(handle, y, 17*d, paint)
        paint.color = Color.rgb(18, 23, 29)
        paint.strokeCap = Paint.Cap.ROUND
        for (side in listOf(-1, 1)) {
            val tip = handle + side * 8 * d
            canvas.drawLine(tip, y, handle+side*4*d, y-4*d, paint)
            canvas.drawLine(tip, y, handle+side*4*d, y+4*d, paint)
        }
        paint.textSize = 11 * d
        paint.isFakeBoldText = true
        paint.textAlign = Paint.Align.CENTER
        fun badge(text: String, center: Float) {
            val half = paint.measureText(text)/2 + 10*d
            paint.color = 0x99090C12.toInt()
            canvas.drawRoundRect(center-half, 13*d, center+half, 38*d, 13*d, 13*d, paint)
            paint.color = Color.WHITE
            canvas.drawText(text, center, 29*d, paint)
        }
        if (x > 88*d) badge("BEFORE", 48*d)
        if (width-x > 88*d) badge("AFTER", width-46*d)
    }
}

internal enum class Look(val label: String, val code: String, val sky: Int, val water: Int) {
    MOON("Moonlight", "mix(vec3(0.015,0.035,0.14), vec3(0.44,1.0,0.91), luma)", 0xff4de7d0.toInt(), 0xff102754.toInt()),
    MONO("Mono", "vec3(luma)", 0xffeeeeee.toInt(), 0xff35383e.toInt()),
    FILM("Amber", "mix(vec3(0.20,0.035,0.04), vec3(1.0,0.84,0.44), luma)", 0xffffb451.toInt(), 0xff812e28.toInt());

    val source get() = """
        //!PARAM strength
        //!TYPE DYNAMIC float
        //!MINIMUM 0
        //!MAXIMUM 1
        1.0
        //!DESC $label
        //!HOOK MAIN
        //!BIND HOOKED
        vec4 hook() {
            vec4 c = HOOKED_tex(HOOKED_pos);
            float luma = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722));
            return vec4(mix(c.rgb, $code, strength), c.a);
        }
    """.trimIndent()
}

internal class Landscape(context: Context, private val look: Look) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    init {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(look.water, look.sky)).apply {
            cornerRadius = context.dp(9).toFloat()
        }
        clipToOutline = true
    }
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.color = Color.WHITE
        canvas.drawCircle(w*.65f, h*.46f, h*.17f, paint)
        paint.color = look.water
        canvas.drawPath(Path().apply {
            moveTo(0f, h*.7f); lineTo(w*.27f, h*.35f); lineTo(w*.62f,h*.78f)
            lineTo(w*.9f, h*.50f); lineTo(w,h*.63f); lineTo(w,h); lineTo(0f,h); close()
        }, paint)
    }
}
