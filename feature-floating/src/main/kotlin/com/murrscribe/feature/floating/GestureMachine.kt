package com.murrscribe.feature.floating

/**
 * Adapted from HumType's `GestureMachine` (MIT, see HUMTYPE-LICENSE.txt):
 * pure pointer gesture interpretation; the controller owns actual
 * recording state. Tap toggles, holding `holdThresholdMillis` is
 * push-to-talk, dragging past the slop moves the bubble instead.
 */
class GestureMachine(
    private val holdThresholdMillis: Long,
    private val dragSlopPx: Float,
    private val guardMs: Long = 500,
    private val steady: Boolean = false,
) {
    enum class Action { NONE, START, STOP, CANCEL }

    data class Event(val action: Action, val target: DestinationSnapshot?)

    constructor(holdThresholdMillis: Long, dragSlopPx: Float) : this(holdThresholdMillis, dragSlopPx, 500, false)

    private var down = false
    private var alreadyRecording = false
    private var holdStarted = false
    private var dragged = false
    private var lastFinish: Long = -guardMs
    private var toggleStart: Long = -guardMs
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var initialTarget: DestinationSnapshot? = null

    init {
        require(holdThresholdMillis > 0 && dragSlopPx.isFinite() && dragSlopPx >= 0) {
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
        initialTarget = target
        return NONE_EVENT
    }

    @Synchronized
    fun onMove(time: Long, x: Float, y: Float): Event {
        if (!down) return NONE_EVENT
        if (time < downTime || !x.isFinite() || !y.isFinite()) return onCancel(time)
        if (dragged) return NONE_EVENT
        val dx = x.toDouble() - downX.toDouble()
        val dy = y.toDouble() - downY.toDouble()
        val slopSq = dragSlopPx.toDouble() * dragSlopPx.toDouble()
        if (dx * dx + dy * dy > slopSq) {
            dragged = true
            if (holdStarted) {
                holdStarted = false
                lastFinish = time
                return Event(Action.CANCEL, initialTarget)
            }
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
        val movement = onMove(time, x, y)
        if (movement.action == Action.CANCEL || !down || dragged) {
            reset()
            return movement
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
        initialTarget = null
    }

    companion object {
        private val NONE_EVENT = Event(Action.NONE, null)

        /** For hands that shake: a press of any length is one tap, nothing held. */
        fun steady(dragSlopPx: Float): GestureMachine =
            GestureMachine(Long.MAX_VALUE, dragSlopPx, 1000, steady = true)
    }
}
