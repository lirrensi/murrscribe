package com.murrscribe.feature.floating

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Horizontal bubble coordinates, measured from the physical left edge. */
object BubbleLayoutMath {
    fun clampX(x: Int, screen: Int, width: Int, margin: Int): Int {
        val room = maxOf(0, screen - width)
        val inset = minOf(room / 2, margin)
        return maxOf(inset, minOf(x, room - inset))
    }

    fun snapX(x: Int, screen: Int, width: Int, margin: Int): Int =
        clampX(if (2L * x < screen - width) 0 else screen, screen, width, margin)
}

/**
 * The floating door, ported 1-to-1 from HumType's behaviour (MIT, see
 * HUMTYPE-LICENSE.txt): an Accessibility service that hosts the bubble,
 * tracks only the active editor (its text is never kept; one check looks
 * for a space at the cursor), and auto-inserts dictated words at the
 * cursor via an `AccessibilityInputConnection.commitText` obtained from a
 * tracking fake IME. Insert/Copy are offered only when auto-insert could
 * not happen (field moved, protected, partial) — insertion is the default.
 */
class MurrscribeAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var session = 0L
    private var spaceNeeded = false
    private var touched: AccessibilityNodeInfo? = null
    private var wm: WindowManager? = null

    private var bubble: LinearLayout? = null
    private var mic: MicButton? = null
    private var wave: WaveView? = null
    private var note: TextView? = null
    private var insertBtn: TextView? = null
    private var copyBtn: TextView? = null
    private var cancelBtn: TextView? = null
    private var layout: WindowManager.LayoutParams? = null
    private var shown = false
    private var rightEdge = false
    private var sizePercent = 0
    private var steady = false
    private var dragSlop = 0f
    private var gestures: GestureMachine? = null

    private val guard = DestinationGuard()
    @Volatile private var noteText = ""
    @Volatile private var noteUntil = 0L
    private var lastSight = ""
    private var copyUntil = 0L
    private var undelivered = false
    private var copyPending = false
    private var problem = ""
    private var lastText: String? = null
    private var wasOpen = false

    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 200)
        }
    }
    private val held = Runnable {
        gestures?.onTime(SystemClock.uptimeMillis())?.let { dispatch(it) }
    }

    override fun onCreateInputMethod(): InputMethod = TrackingMethod(this)

    private inner class TrackingMethod(service: AccessibilityService) : InputMethod(service) {
        override fun onStartInput(info: EditorInfo, restarting: Boolean) {
            super.onStartInput(info, restarting)
            session++
            refresh()
        }

        override fun onFinishInput() {
            super.onFinishInput()
            refresh()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        FloatingHost.accessibilityService = this
        wm = getSystemService(WindowManager::class.java)
        handler.post(tick)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            type == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) {
            val source = event.source
            if (source != null && source.isEditable) touched = source
        }
        refresh()
    }

    override fun onInterrupt() {
        sendCaptureAction(FloatingCaptureService.ACTION_CANCEL)
        guard.cancel()
        hide()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (busy()) {
            sendCaptureAction(FloatingCaptureService.ACTION_CANCEL)
            guard.cancel()
        }
        hide()
        if (FloatingHost.accessibilityService === this) {
            FloatingHost.accessibilityService = null
        }
        super.onDestroy()
    }

    // --- snapshot -------------------------------------------------------------

    private fun snapshot(): DestinationSnapshot? {
        val method = try {
            getInputMethod()
        } catch (e: RuntimeException) {
            null
        }
        val info = try {
            method?.currentInputEditorInfo
        } catch (e: RuntimeException) {
            null
        }
        val root = rootInActiveWindow
        var node = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (node != null && !node.isEditable && touched != null &&
            touched!!.windowId == node.windowId && touched!!.refresh()
        ) {
            node = touched
        }
        if (node == null || !node.isEditable || !node.isFocused || !node.isVisibleToUser ||
            info == null || method == null || !method.currentInputStarted ||
            node.packageName == null ||
            node.packageName.toString() != info.packageName
        ) {
            return null
        }
        val secret = node.isPassword || protectedType(info.inputType) ||
            protectedType(node.inputType) ||
            (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0 ||
            isSensitivePackage(info.packageName)
        spaceNeeded = !secret && !node.isShowingHintText &&
            needsSpaceAt(
                node.text,
                minOf(node.textSelectionStart, node.textSelectionEnd),
            )
        val multiLine =
            (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
                (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0 &&
                (info.imeOptions and EditorInfo.IME_MASK_ACTION) != EditorInfo.IME_ACTION_SEND
        return DestinationSnapshot(
            packageName = info.packageName,
            windowId = node.windowId,
            viewId = "field-" + node.hashCode(),
            sessionId = session,
            protectedField = secret,
            multiLine = multiLine,
        )
    }

    private fun focusedInputNode(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
    }

    private fun protectedType(type: Int): Boolean {
        val cls = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT &&
            (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
            cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
    }

    // --- insertion (the default operation) ------------------------------------

    /**
     * Auto-insert attempt for a finished dictation. True means one commit
     * was issued into the bound field at the cursor. On failure the result
     * is kept and the bubble offers Insert/Copy.
     */
    fun deliverAuto(text: String, generation: Long): Boolean {
        problem = getString(R.string.float_a11y_off)
        val requested = try {
            requestInsert(generation, text)
        } catch (e: RuntimeException) {
            problem = getString(R.string.float_field_closed)
            false
        }
        if (requested) {
            undelivered = false
            lastText = null
        } else {
            undelivered = true
            lastText = text
            copyPending = true
            copyUntil = SystemClock.uptimeMillis() + 5_000
            if (problem.isNotEmpty()) say(problem)
        }
        refresh()
        return requested
    }

    /** Keeps [text] as the pending Insert/Copy offer without attempting insert. */
    fun offerUndelivered(text: String) {
        undelivered = true
        lastText = text
        copyPending = true
        copyUntil = SystemClock.uptimeMillis() + 5_000
        refresh()
    }

    // --- live insertion (streaming partials, floating door) -------------------
    // Provisional text shown in the field while a streaming pack transcribes.
    // Strategy: delta only — AccessibilityInputConnection has no composing
    // API (commitText/deleteSurroundingText only, SDK-verified), so each
    // throttled partial deletes what we inserted and commits the new
    // hypothesis whole. Provisional churn is the price of live text here.
    // Live edits deliberately do NOT spend the guard's single commit claim;
    // finalizeLive claims it once for the real commit. If the focused field
    // changes mid-live, applying stops (provisional text already landed
    // stays put) and the final path falls back to the Insert/Copy offer.

    private var liveGeneration = -1L
    private var liveDeadGeneration = -1L
    private var liveMode = "" // "", "composing", "delta"
    private var liveInserted = ""
    private var livePrefix = ""
    private var liveSpace = false
    private var liveMultiLine = false
    private var liveBaseHash = 0
    private var liveBound: DestinationSnapshot? = null

    fun onLivePartial(text: String, generation: Long) {
        val words = text.trim()
        if (words.isEmpty()) return
        if (!FloatingHost.autoInsert) {
            // Preview only: hypothesis in the bubble note, nothing inserted.
            noteText = words.take(140)
            noteUntil = SystemClock.uptimeMillis() + 1_500
            handler.post { refresh() }
            return
        }
        if (liveDeadGeneration == generation) return
        if (liveGeneration != generation) {
            resetLive()
            if (!initLive(generation)) return
        }
        val bound = liveBound ?: return
        val focused = focusedInputNode()
        if (focused == null || focused.windowId != bound.windowId ||
            focused.packageName?.toString() != bound.packageName
        ) {
            Log.d(TAG, "live: field changed mid-stream, stopping live insertion")
            liveDeadGeneration = generation
            resetLive()
            return
        }
        val candidate = livePrefix + forDestination(words, liveMultiLine)
        if (candidate == liveInserted) return
        val connection = inputConnectionOrNull() ?: return
        try {
            applyDelta(connection, candidate)
        } catch (e: RuntimeException) {
            Log.w(TAG, "live partial apply failed: ${e.message}")
        }
    }

    private fun applyDelta(
        connection: android.accessibilityservice.InputMethod.AccessibilityInputConnection,
        candidate: String,
    ) {
        if (liveInserted.isNotEmpty()) {
            connection.deleteSurroundingText(liveInserted.length, 0)
        }
        connection.commitText(candidate, 1, null)
        liveInserted = candidate
    }

    private fun initLive(generation: Long): Boolean {
        val target = guard.target()
        val current = snapshot() ?: return false
        if (target == null || !sameField(target, current)) {
            Log.d(TAG, "live: focused field is not the bound target, live disabled")
            liveDeadGeneration = generation
            return false
        }
        inputConnectionOrNull() ?: return false
        liveGeneration = generation
        liveBound = current
        liveMultiLine = current.multiLine
        liveSpace = spaceNeeded
        livePrefix = if (liveSpace) " " else ""
        liveInserted = ""
        liveBaseHash = focusedInputNode()?.text?.toString().orEmpty().hashCode()
        liveMode = "delta"
        Log.d(TAG, "live: init gen=$generation mode=delta (no composing API on AccessibilityInputConnection)")
        return true
    }

    /**
     * Ends a live session, replacing provisional text with the final result
     * under the guard's single claim. Falls back to the normal claimed
     * insert when live never engaged.
     */
    fun finalizeLive(text: String, generation: Long): Boolean {
        if (liveGeneration != generation) return deliverAuto(text, generation)
        val inserted = liveInserted
        val prefix = livePrefix
        val baseHash = liveBaseHash
        val bound = liveBound
        resetLive()
        val current = snapshot()
        val connection = inputConnectionOrNull()
        if (bound == null || current == null || connection == null ||
            !guard.acceptsResult(generation) || !sameField(bound, current)
        ) {
            Log.d(TAG, "live finalize: field changed/unavailable, offer path applies")
            return false
        }
        if (!guard.claimCommit(generation, current)) return false
        val finalWords = prefix + forDestination(text, current.multiLine)
        return try {
            if (inserted.isNotEmpty()) {
                connection.deleteSurroundingText(inserted.length, 0)
            }
            if (finalWords.isNotEmpty()) {
                connection.commitText(finalWords, 1, null)
            }
            if (finalWords.isEmpty()) {
                true
            } else {
                waitForTextChange(baseHash, COMMIT_VERIFY_MS) ||
                    focusedInputNode()?.text?.toString()?.contains(finalWords.trim()) == true
            }
        } catch (e: RuntimeException) {
            problem = getString(R.string.float_field_closed)
            false
        }
    }

    /** Removes provisional live text (cancel path), best effort. */
    fun clearLive(generation: Long) {
        if (liveGeneration != generation) return
        val mode = liveMode
        val inserted = liveInserted
        resetLive()
        val connection = inputConnectionOrNull() ?: return
        try {
            if (inserted.isNotEmpty()) {
                connection.deleteSurroundingText(inserted.length, 0)
            }
            Log.d(TAG, "live: provisional text cleared (gen=$generation, mode=$mode)")
        } catch (e: RuntimeException) {
            Log.w(TAG, "live: clear failed: ${e.message}")
        }
    }

    private fun resetLive() {
        liveGeneration = -1L
        liveMode = ""
        liveInserted = ""
        livePrefix = ""
        liveSpace = false
        liveMultiLine = false
        liveBaseHash = 0
        liveBound = null
    }

    private fun inputConnectionOrNull() = try {
        getInputMethod()?.currentInputConnection
    } catch (e: RuntimeException) {
        null
    }

    private fun sameField(a: DestinationSnapshot, b: DestinationSnapshot): Boolean =
        a.packageName == b.packageName && a.windowId == b.windowId &&
            (a.viewId == b.viewId || a.sessionId == b.sessionId)

    private fun requestInsert(generation: Long, text: String): Boolean {
        if (text.isEmpty()) return false
        val current = snapshot()
        val method = getInputMethod()
        val connection = try {
            method?.currentInputConnection
        } catch (e: RuntimeException) {
            null
        }
        if (current == null || connection == null) {
            problem = getString(R.string.float_no_active_field)
            return false
        }
        if (!guard.claimCommit(generation, current)) {
            problem = when {
                current.protectedField -> "This field is protected."
                guard.target() == null -> "Dictation did not start in a text field."
                else -> "You moved to another text field."
            }
            return false
        }
        val words = forDestination(text, current.multiLine)
        val toCommit = if (spaceNeeded) withLeadingSpace(words) else words
        val beforeText = focusedInputNode()?.text?.toString().orEmpty()
        val beforeHash = beforeText.hashCode()
        Log.d(
            TAG,
            "commitText attempt: pkg=${current.packageName} win=${current.windowId} " +
                "view=${current.viewId} session=${current.sessionId} space=$spaceNeeded " +
                "multi=${current.multiLine} conn=${connection.javaClass.simpleName}" +
                "@${System.identityHashCode(connection)} beforeLen=${beforeText.length} " +
                "beforeHash=$beforeHash len=${toCommit.length}",
        )
        try {
            // Android finishes the keyboard's half-typed word first, so
            // nothing is replaced.
            connection.commitText(toCommit, 1, null)
        } catch (e: RuntimeException) {
            problem = getString(R.string.float_field_closed)
            return false
        }
        // commitText is fire-and-forget AND asynchronous: the target app
        // applies it on its own main thread, so an immediate hash check
        // races the landing (false "no-op" -> paste fallback -> DOUBLE
        // insertion, observed on device). Poll for the change first.
        if (waitForTextChange(beforeHash, COMMIT_VERIFY_MS)) {
            Log.d(TAG, "commitText landed (verified by hash change)")
            return true
        }
        Log.d(
            TAG,
            "commitText no-op after ${COMMIT_VERIFY_MS}ms grace; trying ACTION_PASTE fallback",
        )
        if (!copySensitive(toCommit)) {
            problem = getString(R.string.float_field_wont_accept)
            return false
        }
        val pasted = focusedInputNode()?.performAction(
            AccessibilityNodeInfo.ACTION_PASTE,
        ) == true
        if (pasted && waitForTextChange(beforeHash, PASTE_VERIFY_MS)) {
            Log.d(TAG, "paste landed (verified by hash change)")
            return true
        }
        Log.d(TAG, "paste performed=$pasted but no hash change")
        problem = getString(R.string.float_field_wont_accept)
        return false
    }

    /**
     * Polls the focused node's text until its hash differs from [beforeHash]
     * or [timeoutMs] elapses. Runs on the caller's thread: the auto-insert
     * path is a background capture thread; the explicit-Insert path may
     * block the main thread briefly (bounded by the timeouts below).
     */
    private fun waitForTextChange(beforeHash: Int, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val nowText = focusedInputNode()?.text?.toString().orEmpty()
            if (nowText.hashCode() != beforeHash) return true
            if (SystemClock.uptimeMillis() >= deadline) return false
            try {
                Thread.sleep(50)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    /** The user asked for the text in whatever field is focused now. */
    fun insertExplicit(text: String): Boolean {
        if (busy() || text.isBlank()) return false
        val target = snapshot()
        if (!DestinationGuard.eligible(target)) return false
        val generation = guard.bind(target)
        val requested = try {
            requestInsert(generation, text)
        } catch (e: RuntimeException) {
            problem = getString(R.string.float_field_closed)
            false
        }
        if (requested) {
            undelivered = false
            lastText = null
            say(getString(R.string.float_inserted))
        }
        refresh()
        return requested
    }

    fun cancelGuard() {
        guard.cancel()
        undelivered = false
        lastText = null
        refresh()
    }

    fun onRecordingFinished() {
        handler.removeCallbacks(held)
        gestures?.onFinished(SystemClock.uptimeMillis())
    }

    // --- status / state ---------------------------------------------------------

    fun say(words: String) {
        noteText = words
        noteUntil = SystemClock.uptimeMillis() + 4_000
        refresh()
    }

    /** Clears the bubble note now (success path: no lingering "Transcribing…"). */
    fun clearNote() {
        noteText = ""
        noteUntil = 0L
        handler.post { refresh() }
    }

    fun postStatus(text: String) = say(text)

    fun postState(state: FloatingUiState) {
        // Flip the visuals FIRST, on the main thread, without waiting for
        // refresh()'s snapshot() Binder work (which can block for seconds
        // while the target app is busy, e.g. Settings filtering search
        // results after an insert — the reported "stuck transcribing"
        // tail). State is already stored in FloatingHost by the caller.
        handler.post {
            val micState = MicView.currentState()
            mic?.setState(micState)
            wave?.setState(micState)
            wave?.visibility = if (micState == MicView.LISTENING) View.VISIBLE else View.GONE
            refresh()
        }
    }

    private fun busy(): Boolean =
        FloatingHost.isCapturing || FloatingHost.isProcessing

    private fun sessionActive(): Boolean = busy()

    private fun feel() {
        val open = FloatingHost.isCapturing &&
            (FloatingHost.uiState == FloatingUiState.Listening ||
                FloatingHost.uiState == FloatingUiState.Starting)
        if (open == wasOpen) return
        wasOpen = open
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            }
            vibrator?.vibrate(
                if (open) {
                    VibrationEffect.createOneShot(15, VibrationEffect.DEFAULT_AMPLITUDE)
                } else {
                    VibrationEffect.createWaveform(longArrayOf(0, 15, 90, 15), -1)
                },
            )
        } catch (e: Exception) {
            // Haptics are garnish.
        }
    }

    private fun refresh() {
        // Capture-service callers arrive on Dispatchers.Default; every view
        // touch below must happen on the main thread (HumType's coordinator
        // is main-thread-only for the same reason).
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { refresh() }
            return
        }
        val wm = wm ?: return
        // Visual state first (cheap, no Binder): never let snapshot() below
        // delay the mic face returning to Idle.
        MicView.currentState().let { micState ->
            mic?.setState(micState)
            wave?.setState(micState)
        }
        feel()
        val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val target = if (locked) null else snapshot()
        if (locked && busy()) {
            sendCaptureAction(FloatingCaptureService.ACTION_CANCEL)
            guard.cancel()
        }
        var keyboard = sessionActive() || SystemClock.uptimeMillis() < noteUntil
        if (!keyboard) {
            for (w in windowsList()) {
                if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    keyboard = true
                    break
                }
            }
        }
      val visible = !locked && Settings.canDrawOverlays(this) && target != null &&
            !target.protectedField && keyboard
        val sight = when {
            locked -> "Button hidden: phone locked"
            target == null -> "Button hidden: no text field"
            target.protectedField -> "Button hidden: protected field in ${target.packageName}"
            !keyboard -> "Button hidden: keyboard closed in ${target.packageName}"
            !visible -> "Button hidden: not allowed over other apps"
            else -> "Button shown in ${target.packageName}"
        }
        if (sight != lastSight) {
            Log.d(TAG, sight)
            lastSight = sight
        }
        if (!visible) {
            hide()
            return
        }
        if (!shown) show()
        if (!shown) return
        applyAppearance()
        val micState = MicView.currentState()
        mic?.setState(micState)
        wave?.setState(micState)
        wave?.visibility = if (micState == MicView.LISTENING) View.VISIBLE else View.GONE
        mic?.contentDescription = when {
            micState != MicView.WORKING && FloatingHost.isCapturing -> "Stop dictation"
            busy() -> "Working on your dictation"
            steady -> "Tap to dictate"
            else -> "Tap or hold to dictate"
        }
        val noted = SystemClock.uptimeMillis() < noteUntil && !FloatingHost.isCapturing
        if (noted && note?.text?.toString() != noteText) note?.text = noteText
        note?.visibility = if (noted) View.VISIBLE else View.GONE
        if (!noted) note?.text = ""
        insertBtn?.text = "Insert"
        insertBtn?.contentDescription = "Insert here and finish the current keyboard word"
        val available = undelivered && !busy() && !lastText.isNullOrEmpty()
        insertBtn?.visibility = if (available) View.VISIBLE else View.GONE
        cancelBtn?.visibility = if (sessionActive()) View.VISIBLE else View.GONE
        val now = SystemClock.uptimeMillis()
        if (available && copyPending) {
            copyPending = false
            copyUntil = now + 5_000
        }
        copyBtn?.visibility = if (available && now < copyUntil) View.VISIBLE else View.GONE
    }

    private fun windowsList(): List<AccessibilityWindowInfo> =
        try {
            windows ?: emptyList()
        } catch (e: RuntimeException) {
            emptyList()
        }

    // --- bubble -----------------------------------------------------------------

    private fun show() {
        val wm = wm ?: return
        if (bubble == null) {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
                val bg = GradientDrawable().apply {
                    setColor(BUBBLE_BG)
                    cornerRadius = dp(40).toFloat()
                    setStroke(dp(1), BUBBLE_STROKE)
                }
                background = bg
                elevation = dp(6).toFloat()
            }
            bubble = container
            mic = MicButton().apply {
                setOnClickListener {
                    val now = SystemClock.uptimeMillis()
                    if (beginGesture(now, 0f, 0f)) {
                        gestures?.onUp(now, 0f, 0f)?.let { dispatch(it) }
                    }
                }
            }
            container.addView(mic)
            wave = WaveView(this, 0f, small = true)
            container.addView(wave)
            note = actionButton("").apply {
                setTextColor(CREAM)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            insertBtn = actionButton("")
            copyBtn = actionButton("Copy")
            cancelBtn = actionButton("✕").apply {
                contentDescription = "Cancel dictation"
                setOnClickListener {
                    if (sessionActive()) {
                        onRecordingFinished()
                        sendCaptureAction(FloatingCaptureService.ACTION_CANCEL)
                        guard.cancel()
                    }
                }
            }
            copyBtn?.setOnClickListener {
                val text = lastText
                if (!busy() && !text.isNullOrEmpty() && copySensitive(text)) {
                    undelivered = false
                    lastText = null
                    copyUntil = 0
                    refresh()
                }
            }
            insertBtn?.setOnClickListener {
                val text = lastText
                if (!busy() && !text.isNullOrEmpty()) insertExplicit(text)
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            dp(60),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        )
        layout = params
        val prefs = getSharedPreferences("bubble", MODE_PRIVATE)
        steady = prefs.getBoolean("steady", false)
        // Owner call (2026-12-29): hold forgiveness is generous (36dp of
        // drift before a press means "move the bubble"), and cancelling a
        // hold needs a deliberate 80dp pull — drift while recording never
        // cancels and never drags the bubble (see GestureMachine).
        dragSlop = dp(if (steady) 48 else 36).toFloat()
        gestures = if (steady) {
            GestureMachine.steady(dragSlop)
        } else {
            GestureMachine(350, dragSlop, dp(80).toFloat())
        }
        val screenWidth = screenWidth()
        rightEdge = prefs.getBoolean("right", prefs.getInt("x", screenWidth) >= screenWidth / 2)
        pinToEdge()
        sizePercent = 0
        applyAppearance()
        params.y = prefs.getInt("y", dp(300))
        clamp()
        if (bubble?.parent != null) {
            // Already attached (a hide() removal raced us): never add twice.
            shown = true
            return
        }
        try {
            wm.addView(bubble, params)
            shown = true
        } catch (e: RuntimeException) {
            shown = false
            // Deliberately NO say()/refresh() here (HumType parity): refresh
            // would re-enter show() synchronously and recurse until ANR.
            Log.e(TAG, "Button could not be shown", e)
        }
    }

    private fun actionButton(caption: String): TextView {
        val view = TextView(this)
        view.text = caption
        view.setTextColor(MINT)
        view.gravity = Gravity.CENTER
        view.setPadding(dp(10), 0, dp(10), 0)
        view.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        view.isFocusable = false
        bubble?.addView(view)
        return view
    }

    private fun applyAppearance() {
        val params = layout ?: return
        val prefs = getSharedPreferences("bubble", MODE_PRIVATE)
        val size = prefs.getInt("size", 100)
        val opacity = prefs.getInt("opacity", 100) / 100f
        if (sizePercent == size && params.alpha == opacity) return
        sizePercent = size
        params.alpha = opacity
        val scale = size / 100f
        val round = (dp(52) * scale).roundToInt()
        mic?.layoutParams = LinearLayout.LayoutParams(round, round)
        wave?.layoutParams = LinearLayout.LayoutParams(round, round / 2).apply {
            gravity = Gravity.CENTER_VERTICAL
            setMargins(dp(8), 0, dp(4), 0)
        }
        listOfNotNull(note, insertBtn, copyBtn, cancelBtn).forEach { view ->
            view.textSize = (if (view === cancelBtn) 24f else 14f) * scale
            view.minimumWidth = (dp(48) * scale).roundToInt()
            view.minimumHeight = (dp(52) * scale).roundToInt()
        }
        params.height = (dp(52) * scale).roundToInt() + dp(8)
        if (shown) {
            runCatching {
                wm?.updateViewLayout(bubble, params)
            }
        }
    }

    private fun beginGesture(now: Long, x: Float, y: Float): Boolean {
        val machine = gestures ?: return false
        if (machine.tracking()) return refuse("already pressed", null)
        if (MicView.currentState() == MicView.WORKING) return refuse("still busy", "One moment")
        val target = snapshot()
        if (target == null) return refuse("no text field", "Tap your text field first")
        if (target.protectedField) return refuse("protected field", "Not in this field")
        val event = machine.onDown(now, x, y, FloatingHost.isCapturing, target)
        if (!machine.tracking()) return refuse("too soon after the last tap", null)
        Log.d(TAG, "Mic pressed")
        return true
    }

    private fun refuse(reason: String, words: String?): Boolean {
        Log.d(TAG, "Mic press ignored: $reason")
        if (words != null) say(words)
        return false
    }

    private fun dispatch(event: GestureMachine.Event) {
        if (event.action != GestureMachine.Action.NONE) {
            Log.d(TAG, "Mic: ${event.action}")
        }
        when (event.action) {
            GestureMachine.Action.START -> {
                val target = event.target ?: return
                // RECORD_AUDIO can vanish without any user tap (Android
                // auto-revoke/hibernation). Starting the typed-mic FGS
                // without it throws SecurityException and kills the
                // process, which ActivityManager then restart-loops.
                // Refuse with a spoken hint instead — the IME door and
                // MainActivity already guard this; the bubble must too.
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    guard.cancel()
                    refuse(
                        "microphone permission denied",
                        getString(R.string.float_mic_permission_needed),
                    )
                    return
                }
                val generation = guard.bind(target)
                sendCaptureAction(FloatingCaptureService.ACTION_START, generation)
            }
            GestureMachine.Action.STOP ->
                sendCaptureAction(FloatingCaptureService.ACTION_STOP)
            GestureMachine.Action.CANCEL -> {
                guard.cancel()
                sendCaptureAction(FloatingCaptureService.ACTION_CANCEL)
            }
            GestureMachine.Action.NONE -> Unit
        }
    }

    private fun sendCaptureAction(action: String, generation: Long = -1L) {
        val intent = Intent(this, FloatingCaptureService::class.java).setAction(action)
        if (generation >= 0) intent.putExtra(FloatingCaptureService.EXTRA_GENERATION, generation)
        startService(intent)
    }

    private inner class MicButton : MicView(this@MurrscribeAccessibilityService, 0.84f) {
        private var tap: GestureMachine.Event? = null

        override fun performClick(): Boolean {
            val pending = tap ?: return super.performClick()
            dispatch(pending)
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val now = SystemClock.uptimeMillis()
            val x = event.rawX
            val y = event.rawY
            val machine = gestures ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    if (!beginGesture(now, x, y)) return false
                    isPressed = true
                    mic?.cancelArmed = false
                    downX = x
                    downY = y
                    startX = layout?.x ?: 0
                    startY = layout?.y ?: 0
                    handler.postDelayed(held, HOLD_THRESHOLD_MS)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    dispatch(machine.onMove(now, x, y))
                    if (machine.isDragging()) {
                        dragging = true
                        handler.removeCallbacks(held)
                    }
                    mic?.cancelArmed = machine.isCancelArmed()
                    if (dragging) {
                        val params = layout ?: return true
                        params.x = startX + (if (rightEdge) downX - x else x - downX).toInt()
                        params.y = startY + (y - downY).toInt()
                        clamp()
                        if (shown) updateBubbleLayout()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    isPressed = false
                    mic?.cancelArmed = false
                    handler.removeCallbacks(held)
                    tap = machine.onUp(now, x, y)
                    if (tap?.action != GestureMachine.Action.NONE) performClick()
                    tap = null
                    if (dragging) {
                        dragging = false
                        val screen = screenWidth()
                        val widthPx = bubble?.width?.takeIf { it > 0 } ?: dp(64)
                        val params = layout
                        val left = if (rightEdge && params != null) {
                            screen - widthPx - params.x
                        } else {
                            params?.x ?: 0
                        }
                        val snapped = BubbleLayoutMath.snapX(left, screen, widthPx, dp(4))
                        rightEdge = snapped > dp(4)
                        pinToEdge()
                        if (shown) updateBubbleLayout()
                        getSharedPreferences("bubble", MODE_PRIVATE).edit()
                            .putBoolean("right", rightEdge)
                            .putInt("x", snapped)
                            .putInt("y", layout?.y ?: 0)
                            .apply()
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (steady) return true
                    // Falls through to cancel.
                    isPressed = false
                    mic?.cancelArmed = false
                    dragging = false
                    handler.removeCallbacks(held)
                    if (machine.onCancel(now).action == GestureMachine.Action.CANCEL) {
                        dispatch(GestureMachine.Event(GestureMachine.Action.CANCEL, null))
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    isPressed = false
                    mic?.cancelArmed = false
                    dragging = false
                    handler.removeCallbacks(held)
                    if (machine.onCancel(now).action == GestureMachine.Action.CANCEL) {
                        dispatch(GestureMachine.Event(GestureMachine.Action.CANCEL, null))
                    }
                    return true
                }
                else -> return true
            }
        }
    }

    private fun clamp() {
        val bounds = screenBounds()
        val params = layout ?: return
        val widthPx = bubble?.width?.takeIf { it > 0 } ?: dp(64)
        params.x = BubbleLayoutMath.clampX(params.x, bounds.width(), widthPx, dp(4))
        params.y = maxOf(dp(32), minOf(params.y, bounds.height() - params.height - dp(20)))
    }

    /** Measured from its own edge, so it can grow and shrink without being moved. */
    private fun pinToEdge() {
        val params = layout ?: return
        params.gravity = Gravity.TOP or if (rightEdge) Gravity.RIGHT else Gravity.LEFT
        params.x = dp(4)
        bubble?.layoutDirection =
            if (rightEdge) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
    }

    private fun hide() {
        copyUntil = 0
        dragging = false
        handler.removeCallbacks(held)
        val machine = gestures
        if (machine != null &&
            machine.onCancel(SystemClock.uptimeMillis()).action == GestureMachine.Action.CANCEL
        ) {
            sendCaptureAction(FloatingCaptureService.ACTION_CANCEL)
            guard.cancel()
        }
        if (shown) {
            try {
                wm?.removeView(bubble)
                shown = false
            } catch (e: RuntimeException) {
                // Removal failed: keep shown=true so show() never re-adds an
                // already-parented view (that path must not spin refresh()).
                if (bubble?.parent == null) shown = false
            }
        }
    }

    private fun updateBubbleLayout() {
        val params = layout ?: return
        if (shown) runCatching { wm?.updateViewLayout(bubble, params) }
    }

    private fun screenWidth(): Int = screenBounds().width()

    private fun screenBounds(): Rect =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm?.currentWindowMetrics?.bounds
                ?: Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        } else {
            @Suppress("DEPRECATION")
            Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    private fun copySensitive(text: String): Boolean {
        if (text.isEmpty()) return false
        return try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            val clip = ClipData.newPlainText("Murrscribe", text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                clip.description?.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            clipboard.setPrimaryClip(clip)
            true
        } catch (e: RuntimeException) {
            false
        }
    }

    companion object {
        private const val TAG = "MurrBubble"
        private const val HOLD_THRESHOLD_MS = 350L
        // Grace for an async commit/paste to land in the target app before
        // we conclude it no-op'd (immediate checks race and double-insert).
        private const val COMMIT_VERIFY_MS = 700L
        private const val PASTE_VERIFY_MS = 500L
        private val BUBBLE_BG = 0xf2102019.toInt()
        private const val BUBBLE_STROKE = 0x33ffffff
        private val MINT = 0xff8eddbb.toInt()
        private val CREAM = 0xfff4efe3.toInt()

        // Sensitive apps (banking/payments/password managers/authenticators),
        // adapted from HumType's AppStyleClassifier SENSITIVE list (MIT).
        private val SENSITIVE_PACKAGES = setOf(
            "com.x8bit.bitwarden", "com.onepassword.android", "com.agilebits.onepassword",
            "com.kunzisoft.keepass.free", "com.kunzisoft.keepass.pro", "com.kunzisoft.keepass.libre",
            "com.android.keepass", "com.lastpass.lpandroid", "com.dashlane", "proton.android.pass",
            "com.google.android.apps.authenticator2", "com.beemdevelopment.aegis",
            "com.authy.authy", "com.azure.authenticator", "com.duosecurity.duomobile",
            "com.bitwarden.authenticator", "com.chase.sig.android", "com.infonow.bofa",
            "com.wf.wellsfargomobile", "com.konylabs.capitalone", "com.td", "com.tdbank",
            "com.rbc.mobile.android", "com.scotiabank.banking", "com.bmo.mobile",
            "com.cibc.android.mobi", "com.wealthsimple.trade", "com.wealthsimple",
            "com.coinbase.android", "org.toshi", "com.squareup.cash", "com.venmo",
            "com.paypal.android.p2pmobile", "com.revolut.revolut", "com.transferwise.android",
            "com.google.android.apps.walletnfcrel",
        )

        private fun isSensitivePackage(packageName: String?): Boolean =
            packageName != null && packageName.lowercase() in SENSITIVE_PACKAGES

        /** Newlines become spaces unless the destination is multiline. */
        private val BREAK_RUN = Regex("[\\r\\n\\u000B\\f\\u0085\\u2028\\u2029]+")

        fun forDestination(text: String, allowNewlines: Boolean): String =
            if (allowNewlines) text else BREAK_RUN.replace(text, " ")

        fun needsSpaceAt(text: CharSequence?, cursor: Int): Boolean {
            if (text == null || cursor < 1 || cursor > text.length) return false
            val before = text[cursor - 1]
            return before.isLetterOrDigit() || ".,!?;:)%”".contains(before)
        }

        fun withLeadingSpace(text: String): String =
            if (text.isEmpty() || text[0].isWhitespace() ||
                ".,!?;:)%”".contains(text[0])
            ) {
                text
            } else {
                " $text"
            }
    }
}
