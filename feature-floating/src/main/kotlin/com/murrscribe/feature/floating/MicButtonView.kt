package com.murrscribe.feature.floating

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import kotlin.math.min

/**
 * The bubble's face (HumType-style): a circular mic button that turns
 * coral with a stop icon while listening, pulses with the live audio
 * level, and shows a spinning ring while transcribing.
 */
class MicButtonView(context: Context) : View(context) {

    var state: FloatingUiState = FloatingUiState.Idle
        private set

    @Volatile
    var level: Float = 0f
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var spinAngle = 0f
    private val spinTick = object : Runnable {
        override fun run() {
            if (state == FloatingUiState.Processing) {
                spinAngle = (spinAngle + 10f) % 360f
                invalidate()
                handler.postDelayed(this, 16)
            }
        }
    }

    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    init {
        contentDescription = "Talk — tap to toggle dictation, hold to talk"
        isFocusable = true
        isClickable = true
    }

    fun setState(newState: FloatingUiState) {
        state = newState
        handler.removeCallbacks(spinTick)
        if (newState == FloatingUiState.Processing) {
            handler.post(spinTick)
        }
        invalidate()
    }

    fun setLevel(newLevel: Float) {
        level = newLevel.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val diameter = min(width, height).toFloat()
        val radius = diameter / 2f
        val cx = width / 2f
        val cy = height / 2f

        circlePaint.color = when (state) {
            FloatingUiState.Idle -> Color.parseColor("#3C4043")
            FloatingUiState.Listening -> Color.parseColor("#FF6B57")
            FloatingUiState.Processing -> Color.parseColor("#5F6368")
        }
        canvas.drawCircle(cx, cy, radius - 2f, circlePaint)

        if (state == FloatingUiState.Listening) {
            ringPaint.color = Color.argb((60 + level * 160).toInt(), 255, 255, 255)
            ringPaint.strokeWidth = 2f * resources.displayMetrics.density
            canvas.drawCircle(cx, cy, radius - 4f - level * 4f, ringPaint)
        }

        val iconRes = if (state == FloatingUiState.Listening) {
            R.drawable.ic_stop
        } else {
            R.drawable.ic_mic
        }
        val icon: Drawable? = context.getDrawable(iconRes)?.mutate()
        if (icon != null) {
            val iconSize = (diameter * 0.58f).toInt()
            val left = (cx - iconSize / 2f).toInt()
            val top = (cy - iconSize / 2f).toInt()
            icon.setBounds(left, top, left + iconSize, top + iconSize)
            icon.draw(canvas)
        }

        if (state == FloatingUiState.Processing) {
            ringPaint.color = Color.WHITE
            ringPaint.strokeWidth = 3f * resources.displayMetrics.density
            val box = RectF(cx - radius + 6f, cy - radius + 6f, cx + radius - 6f, cy + radius - 6f)
            canvas.drawArc(box, spinAngle, 80f, false, ringPaint)
        }
    }
}
