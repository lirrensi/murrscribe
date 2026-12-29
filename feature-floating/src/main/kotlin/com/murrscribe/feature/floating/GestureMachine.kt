package com.murrscribe.feature.floating

/**
 * Adapted from HumType's `GestureMachine` (MIT, see HUMTYPE-LICENSE.txt),
 * with owner-requested hold semantics (2026-12-29): tap toggles recording;
 * holding [holdThresholdMillis] is push-to-talk. While holding, finger
 * drift is *forgiven* — it neither cancels nor drags the bubble — and
 * releasing means done (STOP). Cancelling requires an explicit, far pull
 * past [cancelPullPx] from the down point ("cancel-armed" while out there,
 * disarmed by coming back); releasing out there cancels. Before the hold
 * fires, drifting past [dragSlopPx] still means "move the bubble".
 */
class GestureMachine(
    private val holdThresholdMillis: Long,
    private val dragSlopPx: Float,
    private val cancelPullPx: Float,
    private val guardMs: Long = 500,
    private val steady: Boolean = false,
) {
    enum class Action { NONE, START, STOP, CANCEL }

    data class Event(val action: Action, val target: DestinationSnapshot?)

    constructor(holdThresholdMillis: Long, dragSlopPx: Float) :
        this(holdThresholdMillis, dragSlopPx, dragSlopPx * 2f, 500, false)

    private var down = false
    private var alreadyRecording = false
    private var holdStarted = false
    private var dragged = false
    private var cancelArmed = false
    private var lastFinish: Long = -guardMs
    private var toggleStart: Long = -guardMs
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var initialTarget: DestinationSnapshot? = null

    init {
        require(
            holdThresholdMillis > 0 && dragSlopPx.isFinite() && dragSlopPx >= 0 &&
                cancelPullPx.isFinite() && cancelPullPx >= dragSlopPx,
        ) {
            "Invalid gesture thresholds"
        }
    }

    /** Capture the editor at pointer down; never substitute one at START or release. */
    @Synchronized
    fun onDown(
        time: Long,
        x: Float,
        y: Float,
        alreadyRecording: Boolean,
        target: DestinationSnapshot?,
    ): Event {
        if (down || time < 0 || time - lastFinish < guardMs || !x.isFinite() || !y.isFinite() ||
            (steady && time - toggleStart < guardMs)
        ) {
            return NONE_EVENT
        }
        down = true
        downTime = time
        downX = x
        downY = y
        this.alreadyRecording = alreadyRecording
        holdStarted = false
        dragged = false
        cancelArmed = false
        initialTarget = target
        return NONE_EVENT
    }

    @Synchronized
    fun onMove(time: Long, x: Float, y: Float): Event {
        if (!down) return NONE_EVENT
        if (time < downTime || !x.isFinite() || !y.isFinite()) return onCancel(time)
        if (dragged) return NONE_EVENT
        val distSq = distSq(x, y)
        val recording = holdStarted || alreadyRecording
        if (recording) {
            // Holding (or a press while toggle-recording): drift is forgiven.
            // Only a far pull arms cancel — and coming back disarms it.
            // Never cancels, never turns into a bubble drag, from here.
            cancelArmed = distSq > cancelPullSq()
            return NONE_EVENT
        }
        if (distSq > slopSq()) {
            // Pre-hold drift this far means "move the bubble".
            dragged = true
        }
        return NONE_EVENT
    }

    @Synchronized
    fun onTime(time: Long): Event {
        if (down && time < downTime) return onCancel(time)
        if (!down || dragged || alreadyRecording || holdStarted ||
            time - downTime < holdThresholdMillis
        ) {
            return NONE_EVENT
        }
        holdStarted = true
        return Event(Action.START, initialTarget)
    }

    @Synchronized
    fun onUp(time: Long, x: Float, y: Float): Event {
        if (!down) return NONE_EVENT
        val recording = holdStarted || alreadyRecording
        if (!dragged && recording) {
            // Release point decides: out past the cancel pull = cancelled,
            // anywhere else = done. (Coming back inside disarms.)
            cancelArmed = distSq(x, y) > cancelPullSq()
        } else if (!recording && distSq(x, y) > slopSq()) {
            dragged = true
        }
        if (dragged) {
            reset()
            return NONE_EVENT
        }
        if (cancelArmed && recording) {
            lastFinish = time
            val event = Event(Action.CANCEL, initialTarget)
            reset()
            return event
        }
        var action = if (holdStarted || alreadyRecording) Action.STOP else Action.START
        if (alreadyRecording && downTime - toggleStart < guardMs &&
            time - downTime < holdThresholdMillis
        ) {
            action = Action.CANCEL
        }
        // A delayed/missing hold timer must not turn an intended release
        // into a latched recording.
        if (!holdStarted && !alreadyRecording && time - downTime >= holdThresholdMillis) {
            action = Action.NONE
        }
        if (action == Action.START) toggleStart = time
        if (action == Action.STOP || action == Action.CANCEL) lastFinish = time
        val event = if (action == Action.NONE) NONE_EVENT else Event(action, initialTarget)
        reset()
        return event
    }

    @Synchronized
    fun tracking(): Boolean = down

    /** True once a pre-hold press turned into a bubble drag. */
    @Synchronized
    fun isDragging(): Boolean = dragged

    /** True while the finger is out past the cancel pull during recording. */
    @Synchronized
    fun isCancelArmed(): Boolean = cancelArmed

    @Synchronized
    fun onFinished(time: Long) {
        lastFinish = time
        toggleStart = -guardMs
        reset()
    }

    @Synchronized
    fun onCancel(time: Long): Event {
        val event = if (down && holdStarted) Event(Action.CANCEL, initialTarget) else NONE_EVENT
        if (event.action == Action.CANCEL) lastFinish = maxOf(downTime, time)
        reset()
        return event
    }

    private fun reset() {
        down = false
        holdStarted = false
        alreadyRecording = false
        dragged = false
        cancelArmed = false
        initialTarget = null
    }

    private fun distSq(x: Float, y: Float): Double {
        val dx = x.toDouble() - downX.toDouble()
        val dy = y.toDouble() - downY.toDouble()
        return dx * dx + dy * dy
    }

    private fun slopSq(): Double = dragSlopPx.toDouble() * dragSlopPx.toDouble()
    private fun cancelPullSq(): Double = cancelPullPx.toDouble() * cancelPullPx.toDouble()

    companion object {
        private val NONE_EVENT = Event(Action.NONE, null)

        /** For hands that shake: a press of any length is one tap, nothing held. */
        fun steady(dragSlopPx: Float): GestureMachine =
            GestureMachine(Long.MAX_VALUE, dragSlopPx, dragSlopPx, 1000, steady = true)
    }
}
