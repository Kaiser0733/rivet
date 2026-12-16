package com.kaiser.rivet.browser.companion

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.ImageButton
import android.widget.ImageView

internal class BrowserStyle(private val context: Context) {
    private val night = context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val frame = 0xff101216.toInt()
    val home = if (night) 0xff191e25.toInt() else 0xfff6f8fa.toInt()
    val page = if (night) 0xff191e25.toInt() else Color.WHITE
    val surface = if (night) 0xff282f39.toInt() else 0xfff0f2f5.toInt()
    val ink = if (night) 0xfff1f4f8.toInt() else 0xff191e25.toInt()
    val muted = if (night) 0xffb2bac7.toInt() else 0xff5b6370.toInt()
    val accent = if (night) 0xff91c5ff.toInt() else 0xff065fb4.toInt()
    val blue = 0xff096bcf.toInt()

    fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

    fun shape(fill: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }

    fun action(fill: Int, radius: Int = 24, inset: Int = 0): RippleDrawable {
        val face = shape(fill, radius)
        val content = if (inset == 0) face else InsetDrawable(face, dp(inset))
        return RippleDrawable(ColorStateList.valueOf(0x3365aaff), content, null)
    }

    fun menuGlyph(label: Int) = object : Drawable() {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            strokeCap = Paint.Cap.ROUND
        }

        override fun isStateful() = true
        override fun getIntrinsicWidth() = dp(20)
        override fun getIntrinsicHeight() = dp(20)
        override fun onStateChange(state: IntArray): Boolean {
            invalidateSelf()
            return true
        }
        override fun setAlpha(alpha: Int) { pen.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { pen.colorFilter = colorFilter }
        @Deprecated("Deprecated in Android")
        override fun getOpacity() = PixelFormat.TRANSLUCENT

        override fun draw(canvas: Canvas) {
            pen.color = if (android.R.attr.state_enabled in state) accent else muted
            val save = canvas.save()
            canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
            canvas.scale(bounds.width() / 20f, bounds.height() / 20f)
            when (label) {
                R.string.new_tab, R.string.close_tab -> {
                    if (label == R.string.close_tab) canvas.rotate(45f)
                    canvas.drawLine(-6f, 0f, 6f, 0f, pen)
                    canvas.drawLine(0f, -6f, 0f, 6f, pen)
                }
                R.string.back, R.string.forward -> {
                    if (label == R.string.forward) canvas.rotate(180f)
                    canvas.drawLine(-6f, 0f, 6f, 0f, pen)
                    canvas.drawLine(-6f, 0f, -1f, -5f, pen)
                    canvas.drawLine(-6f, 0f, -1f, 5f, pen)
                }
                R.string.reload -> {
                    canvas.drawArc(-6f, -6f, 6f, 6f, 28f, 290f, false, pen)
                    canvas.drawLine(5f, -8f, 5f, -4f, pen)
                    canvas.drawLine(5f, -4f, 1f, -4f, pen)
                }
                R.string.turn_off -> {
                    canvas.drawArc(-6f, -6f, 6f, 6f, -51f, 282f, false, pen)
                    canvas.drawLine(0f, -8f, 0f, -2f, pen)
                }
            }
            canvas.restoreToCount(save)
        }
    }

    fun portrait() = object : ImageView(context) {
        private val circle = Path()

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(R.drawable.browser_portrait)
            scaleType = ScaleType.CENTER_CROP
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            circle.rewind()
            circle.addCircle(w / 2f, h / 2f, minOf(w, h) / 2f, Path.Direction.CW)
        }

        override fun onDraw(canvas: Canvas) {
            val save = canvas.save()
            canvas.clipPath(circle)
            // Remove the adaptive icon's outer safe zone, keeping its original white ring.
            canvas.scale(1.48f, 1.48f, width / 2f, height / 2f)
            super.onDraw(canvas)
            canvas.restoreToCount(save)
        }
    }

    fun icon(label: Int, onTap: () -> Unit) = object : ImageButton(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (label == R.string.reload) muted else Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 1.9f
            strokeCap = Paint.Cap.ROUND
        }

        init {
            contentDescription = context.getString(label)
            tooltipText = contentDescription
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            background = if (label == R.string.reload) action(surface) else action(0xff2b3038.toInt(), 18, 6)
            setOnClickListener { onTap() }
        }

        override fun onDraw(canvas: Canvas) {
            val save = canvas.save()
            canvas.translate(width / 2f, height / 2f)
            val scale = resources.displayMetrics.density
            canvas.scale(scale, scale)
            when (label) {
                R.string.close_browser -> {
                    canvas.drawLine(-5.5f, -5.5f, 5.5f, 5.5f, pen)
                    canvas.drawLine(-5.5f, 5.5f, 5.5f, -5.5f, pen)
                }
                R.string.more -> {
                    pen.strokeWidth = 3.2f
                    for (x in -1..1) canvas.drawPoint(x * 6f, 0f, pen)
                }
                R.string.reload -> {
                    canvas.drawArc(-7f, -7f, 7f, 7f, 24f, 296f, false, pen)
                    canvas.drawLine(6f, -9f, 6f, -4f, pen)
                    canvas.drawLine(6f, -4f, 1f, -4f, pen)
                }
            }
            canvas.restoreToCount(save)
        }
    }
}
