package com.murrscribe.feature.floating

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/**
 * Adapted from HumType's `WaveView` (MIT, see HUMTYPE-LICENSE.txt): bars
 * carrying the voice outward from the middle; at rest a still, quiet wave.
 * Level history scrolls in from [FloatingHost.audioLevel].
 */
class WaveView(context: Context, holeDp: Float = 0f, private val small: Boolean = true) : View(context) {

    private val levels = FloatArray(64)
    private val bar: Float
    private val gap: Float
    private val hole: Float
    private var state: Int = MicView.IDLE
    private var lastStep = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        val density = resources.displayMetrics.density
        hole = holeDp * density
        bar = (if (small) 3 else 4) * density
        gap = (if (small) 3 else 5) * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = bar
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setState(next: Int) {
        if (state == next) return
        state = next
        levels.fill(0f)
        invalidate()
    }

    private fun height(i: Int, now: Long, moving: Boolean): Float = when (state) {
        MicView.LISTENING ->
            if (moving) 0.06f + 0.94f * levels[minOf(i, levels.lastIndex)] else 0.35f
        MicView.WORKING, MicView.STARTING ->
            if (moving) {
                0.1f + 0.22f * (sin(now / 260.0 - i * 0.45).toFloat().coerceAtLeast(0f)).pow(2)
            } else {
                0.15f
            }
        else -> 0.08f + 0.16f * abs(sin(i * 0.7 + 0.6).toFloat() * sin(i * 0.23 + 1).toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        val moving = ValueAnimator.areAnimatorsEnabled()
        if (state == MicView.LISTENING && now - lastStep >= STEP_MS) {
            lastStep = now
            System.arraycopy(levels, 0, levels, 1, levels.lastIndex)
            levels[0] = FloatingHost.audioLevel
        }
        val cx = width / 2f
        val cy = height / 2f
        val room = height / 2f - bar
        val color = if (state == MicView.LISTENING || state == MicView.STARTING) {
            CORAL
        } else {
            MINT
        }
        var i = 0
        while (true) {
            val x = waveBarX(i, hole, gap, bar)
            if (x > cx - bar || x < 0) break
            val half = room * height(i, now, moving)
            val fade = if (small) 1f else 1f - x / cx
            paint.color = color
            paint.alpha = (230 * minOf(1f, fade * 1.6f) * if (state == MicView.IDLE) 0.5f else 1f)
                .toInt().coerceIn(0, 255)
            canvas.drawLine(cx + x, cy - half, cx + x, cy + half, paint)
            if (x > 0) canvas.drawLine(cx - x, cy - half, cx - x, cy + half, paint)
            i++
        }
        if (state != MicView.IDLE && moving) postInvalidateOnAnimation()
    }

    private companion object {
        const val STEP_MS = 45L
        val CORAL = 0xffff8a70.toInt()
        val MINT = 0xff8eddbb.toInt()
    }
}

/**
 * X offset of bar [i] from the center. Regression note (ANR 2026-12-29):
 * the Java original is `hole + (hole == 0 ? 0 : gap) + i * (bar + gap)` —
 * the `i` term sits OUTSIDE the conditional. Dropping those parentheses in
 * the Kotlin port made x constant 0 when hole==0 and the draw loop
 * infinite (main thread ANR on the first Listening frame).
 */
internal fun waveBarX(i: Int, hole: Float, gap: Float, bar: Float): Float =
    hole + (if (hole == 0f) 0f else gap) + i * (bar + gap)
