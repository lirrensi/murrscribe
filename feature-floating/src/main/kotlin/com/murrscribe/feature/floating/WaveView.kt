package com.murrscribe.feature.floating

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.View
import kotlin.math.sin

/** Tiny level meter beside the mic button: five bars driven by live RMS. */
class WaveView(context: Context) : View(context) {

    private var listening = false

    @Volatile
    private var level: Float = 0f

    private val handler = Handler(Looper.getMainLooper())
    private var phase = 0f
    private val tick = object : Runnable {
        override fun run() {
            if (listening) {
                phase += 0.7f
                invalidate()
                handler.postDelayed(this, 50)
            }
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isFocusable = false
    }

    fun setListening(active: Boolean) {
        listening = active
        if (!active) level = 0f
        handler.removeCallbacks(tick)
        if (active) handler.post(tick)
        invalidate()
    }

    fun setLevel(newLevel: Float) {
        level = newLevel.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bars = 5
        val gap = 4f * resources.displayMetrics.density
        val barWidth = (width - gap * (bars - 1)) / bars.toFloat()
        val maxBar = height.toFloat()
        paint.color = if (listening) {
            Color.parseColor("#FF6B57")
        } else {
            Color.argb(90, 255, 255, 255)
        }
        for (i in 0 until bars) {
            val wave = 0.45f + 0.55f * kotlin.math.abs(sin(phase + i * 1.1f).toFloat())
            val h = (maxBar * (0.15f + 0.85f * level * wave)).coerceAtLeast(3f)
            val left = i * (barWidth + gap)
            val top = (height - h) / 2f
            val rect = RectF(left, top, left + barWidth, top + h)
            canvas.drawRoundRect(rect, barWidth / 2f, barWidth / 2f, paint)
        }
    }
}
