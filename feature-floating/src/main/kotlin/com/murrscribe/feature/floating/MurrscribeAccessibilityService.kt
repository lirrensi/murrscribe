package com.murrscribe.feature.floating

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The floating door (HumType-shaped): this Accessibility service hosts the
 * bubble — circular mic face, live wave, status note, Insert/Copy/× — drags
 * to either screen edge, hides in password fields / without overlay
 * permission / with no eligible field, and owns the insertion sinks. The
 * capture itself lives in [FloatingCaptureService].
 *
 * Gesture on the mic face: tap toggles recording; holding >=350 ms is
 * push-to-talk (release stops). Dragging the bubble background moves it;
 * releasing snaps it to the nearer screen edge.
 */
class MurrscribeAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bubble: LinearLayout? = null
    private var bubbleStatus: TextView? = null
    private var micView: MicButtonView? = null
    private var waveView: WaveView? = null
    private var insertBtn: Button? = null
    private var copyBtn: Button? = null
    private var cancelBtn: Button? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleAdded = false
    private var lastText: String? = null
    private var currentState: FloatingUiState = FloatingUiState.Idle

    override fun onServiceConnected() {
        super.onServiceConnected()
        FloatingHost.accessibilityService = this
        bubble = buildBubble()
        refreshVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        refreshVisibility()
    }

    override fun onInterrupt() {
        sendCaptureAction(FloatingCaptureService.ACTION_CANCEL)
        hideBubble()
    }

    override fun onDestroy() {
        hideBubble()
        if (FloatingHost.accessibilityService === this) {
            FloatingHost.accessibilityService = null
        }
        super.onDestroy()
    }

    // --- bubble -------------------------------------------------------------

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildBubble(): LinearLayout {
        val bgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(28f).toFloat()
            setColor(Color.parseColor("#E622202B"))
            setStroke(dp(1f), Color.parseColor("#33FFFFFF"))
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(8f), dp(12f), dp(8f))
            setBackground(bgDrawable)
            minimumWidth = dp(190f)
        }

        val mic = MicButtonView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(58f), dp(58f)).apply {
                setMarginEnd(dp(10f))
            }
        }
        micView = mic
        mic.setOnTouchListener(TalkGestureListener())

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(dp(150f), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val status = TextView(this).apply {
            text = "Murrscribe"
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 3
        }
        bubbleStatus = status
        val wave = WaveView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(20f),
            ).apply { setMargins(0, dp(4f), 0, 0) }
        }
        waveView = wave

        fun smallAction(label: String): Button = Button(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            minWidth = 0
            minHeight = 0
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            visibility = View.GONE
        }
        insertBtn = smallAction("Insert").apply {
            contentDescription = "Insert dictation here"
            setOnClickListener { lastText?.let { deliver(it) } }
        }
        copyBtn = smallAction("Copy").apply {
            contentDescription = "Copy dictation"
            setOnClickListener {
                lastText?.let {
                    copySensitive(it)
                    postStatus("Copied")
                }
            }
        }
        cancelBtn = smallAction("✕").apply {
            contentDescription = "Cancel dictation"
            setOnClickListener {
                sendCaptureAction(FloatingCaptureService.ACTION_CANCEL)
            }
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(insertBtn)
            addView(copyBtn)
            addView(cancelBtn)
        }

        column.addView(status)
        column.addView(wave)
        column.addView(actions)
        container.addView(mic)
        container.addView(column)
        container.setOnTouchListener(BubbleDragListener())
        return container
    }

    private inner class TalkGestureListener : View.OnTouchListener {
        private var downAtMs = 0L
        private var pushStarted = false
        private val pushRunnable = Runnable {
            pushStarted = true
            sendCaptureAction(FloatingCaptureService.ACTION_START)
        }

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAtMs = System.currentTimeMillis()
                    pushStarted = false
                    mainHandler.postDelayed(pushRunnable, HOLD_THRESHOLD_MS)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(pushRunnable)
                    if (pushStarted) {
                        sendCaptureAction(FloatingCaptureService.ACTION_STOP)
                    } else if (System.currentTimeMillis() - downAtMs < HOLD_THRESHOLD_MS) {
                        sendCaptureAction(
                            if (FloatingHost.isCapturing) {
                                FloatingCaptureService.ACTION_STOP
                            } else {
                                FloatingCaptureService.ACTION_START
                            },
                        )
                    }
                    pushStarted = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(pushRunnable)
                    if (pushStarted) {
                        sendCaptureAction(FloatingCaptureService.ACTION_STOP)
                    }
                    pushStarted = false
                    return true
                }
            }
            return false
        }
    }

    private inner class BubbleDragListener : View.OnTouchListener {
        private var startRawX = 0f
        private var startRawY = 0f
        private var startX = 0
        private var startY = 0

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val params = bubbleParams ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val metrics = resources.displayMetrics
                    params.x = (startX + (event.rawX - startRawX)).toInt()
                        .coerceIn(0, (metrics.widthPixels - dp(60f)).coerceAtLeast(0))
                    params.y = (startY + (event.rawY - startRawY)).toInt()
                        .coerceIn(0, (metrics.heightPixels - dp(90f)).coerceAtLeast(0))
                    updateBubbleLayout()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val metrics = resources.displayMetrics
                    val bubbleWidth = view.width.takeIf { it > 0 } ?: dp(220f)
                    val center = params.x + bubbleWidth / 2
                    params.x = if (center < metrics.widthPixels / 2) {
                        dp(8f)
                    } else {
                        (metrics.widthPixels - bubbleWidth - dp(8f)).coerceAtLeast(0)
                    }
                    updateBubbleLayout()
                    return true
                }
            }
            return false
        }
    }

    private fun updateBubbleLayout() {
        val view = bubble ?: return
        val params = bubbleParams ?: return
        if (bubbleAdded) {
            runCatching { getSystemService(WindowManager::class.java).updateViewLayout(view, params) }
        }
    }

    private fun sendCaptureAction(action: String) {
        startService(Intent(this, FloatingCaptureService::class.java).setAction(action))
    }

    fun postStatus(text: String) {
        bubbleStatus?.post { bubbleStatus?.text = text }
    }

    fun postState(state: FloatingUiState) {
        currentState = state
        micView?.post {
            micView?.setState(state)
            waveView?.setListening(state == FloatingUiState.Listening)
            cancelBtn?.visibility =
                if (state == FloatingUiState.Idle) View.GONE else View.VISIBLE
            updateActionButtons()
        }
    }

    fun postLevel(level: Float) {
        micView?.post {
            micView?.setLevel(level)
            waveView?.setLevel(level)
        }
    }

    private fun updateActionButtons() {
        val showActions = currentState == FloatingUiState.Idle && lastText != null
        val visibility = if (showActions) View.VISIBLE else View.GONE
        insertBtn?.visibility = visibility
        copyBtn?.visibility = visibility
    }

    private fun refreshVisibility() {
        val view = bubble ?: return
        if (!Settings.canDrawOverlays(this) || !hasEligibleField()) {
            hideBubble()
            return
        }
        if (bubbleAdded) return
        val metrics = resources.displayMetrics
        val params = bubbleParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = (metrics.widthPixels - dp(230f)).coerceAtLeast(0)
            y = (metrics.heightPixels * 0.62f).toInt()
        }
        bubbleParams = params
        runCatching {
            getSystemService(WindowManager::class.java).addView(view, params)
            bubbleAdded = true
        }
    }

    private fun hideBubble() {
        val view = bubble ?: return
        if (bubbleAdded) {
            runCatching { getSystemService(WindowManager::class.java).removeView(view) }
            bubbleAdded = false
        }
    }

    // --- field snapshot + insertion sinks -----------------------------------

    private fun focusedInputNode(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
    }

    private fun hasEligibleField(): Boolean {
        val node = focusedInputNode() ?: return false
        return try {
            node.isEditable && !node.isPassword
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Ranked sinks (v1): ACTION_SET_TEXT on the focused editable node, else
     * sensitive-flagged clipboard copy with Insert/Copy offered on the
     * bubble. Returns true only when text landed in the field.
     */
    fun deliver(text: String): Boolean {
        lastText = text
        val node = focusedInputNode()
        // ACTION_SET_TEXT replaces the whole field value: only use it on an
        // empty field (never clobber what the user already typed). Non-empty
        // fields go to the clipboard fallback; a true cursor insert needs
        // the AccessibilityInputConnection (HumType's fake-IME trick), which
        // is the planned sink upgrade.
        if (node != null && node.isEditable && !node.isPassword && node.text.isNullOrBlank()) {
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    text,
                )
            }
            val performed = runCatching {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }.getOrDefault(false)
            if (performed) {
                lastText = null
                postState(FloatingUiState.Idle)
                postStatus("Inserted")
                return true
            }
        }
        copySensitive(text)
        postState(FloatingUiState.Idle)
        postStatus("Copied — tap Insert to retry here")
        return false
    }

    private fun copySensitive(text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText("Murrscribe dictation", text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val description = ClipDescription(
                clip.description.label,
                arrayOf("text/plain"),
            ).apply {
                extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            clipboard.setPrimaryClip(ClipData(description, clip.getItemAt(0)))
        } else {
            clipboard.setPrimaryClip(clip)
        }
    }

    companion object {
        private const val HOLD_THRESHOLD_MS = 350L
    }
}
