package com.murrscribe.feature.floating

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.widget.Button
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Adapted from HumType's `MicView` (MIT, see HUMTYPE-LICENSE.txt): the round
 * mic in the floating bubble. Shape as well as colour shows the state —
 * mint disc idle, coral disc + ink square while listening, dark-green disc
 * with a spinning arc while working.
 *
 * [sizeFraction] is the disc radius as a fraction of the view's half-size;
 * the rest of the view is for the moving ring.
 */
open class MicView(context: Context, private val sizeFraction: Float = 0.84f) : View(context) {

    var state: Int = IDLE
        private set

    /**
     * True while the holding finger is pulled out past the cancel distance:
     * the disc turns red and shows ✗, so releasing *here* cancelling is
     * visible before it happens. Sliding back disarms.
     */
    var cancelArmed: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private var ring = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val icon = context.getDrawable(R.drawable.ic_mic)?.mutate()

    init {
        isFocusable = false
    }

    fun setState(next: Int) {
        if (state == next) return
        state = next
        ring = 0f
        invalidate()
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val full = min(cx, cy)
        val disc = full * if (isPressed) sizeFraction - 0.05f else sizeFraction
        val moving = ValueAnimator.areAnimatorsEnabled()

        paint.style = Paint.Style.FILL
        if (state == LISTENING) {
            val level = FloatingHost.audioLevel
            ring += (level - ring) * if (level > ring) 0.5f else 0.12f
            paint.color = if (cancelArmed) CANCEL_RED else CORAL
            paint.alpha = 80
            val haloRadius = disc + (full - disc) * if (moving) (0.25f + 0.75f * ring) else 0.6f
            canvas.drawCircle(cx, cy, haloRadius, paint)
        }
        paint.color = when {
            cancelArmed && state == LISTENING -> CANCEL_RED
            state == IDLE -> MINT
            state == WORKING -> WORKING_GREEN
            else -> CORAL
        }
        paint.alpha = if (isEnabled) 255 else 90
        canvas.drawCircle(cx, cy, disc, paint)

        if (state == LISTENING && cancelArmed) {
            val half = disc * 0.32f
            paint.color = INK
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = disc * 0.14f
            paint.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(cx - half, cy - half, cx + half, cy + half, paint)
            canvas.drawLine(cx + half, cy - half, cx - half, cy + half, paint)
            paint.style = Paint.Style.FILL
        } else if (state == LISTENING) {
            val half = disc * 0.3f
            box.set(cx - half, cy - half, cx + half, cy + half)
            paint.color = INK
            canvas.drawRoundRect(box, half * 0.35f, half * 0.35f, paint)
        } else {
            icon?.let {
                val half = (disc * 0.56f).roundToInt()
                it.setTint(if (state == WORKING) MINT else INK)
                it.setBounds(
                    cx.roundToInt() - half, cy.roundToInt() - half,
                    cx.roundToInt() + half, cy.roundToInt() + half,
                )
                it.draw(canvas)
            }
        }

        if (state == STARTING || state == WORKING) {
            val stroke = (full - disc) * 0.4f
            val radius = full - stroke
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = if (state == WORKING) MINT else CORAL
            box.set(cx - radius, cy - radius, cx + radius, cy + radius)
            val turn = if (moving) {
                (SystemClock.uptimeMillis() % 1100L) * 360f / 1100f
            } else {
                270f
            }
            canvas.drawArc(box, turn, 100f, false, paint)
        }

        if (state != IDLE && moving) postInvalidateOnAnimation()
    }

    companion object {
        const val IDLE = 0
        const val STARTING = 1
        const val LISTENING = 2
        const val WORKING = 3

        private val CANCEL_RED = 0xffe5484d.toInt()
        private val MINT = 0xff8eddbb.toInt()
        private val CORAL = 0xffff8a70.toInt()
        private val INK = 0xff0d2019.toInt()
        private val WORKING_GREEN = 0xff24513f.toInt()

        /** Maps the shared UI state onto MicView states. */
        fun currentState(): Int = when (FloatingHost.uiState) {
            FloatingUiState.Listening -> LISTENING
            FloatingUiState.Starting -> STARTING
            FloatingUiState.Processing -> WORKING
            FloatingUiState.Idle -> if (FloatingHost.isCapturing) LISTENING else IDLE
        }
    }
}
