package com.murrscribe.feature.floating

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.content.ClipDescription
import android.os.PersistableBundle

/**
 * The floating door (HumType shape): this Accessibility service hosts the
 * overlay mic bubble, tracks the focused editable field, and owns the
 * insertion sinks. The capture itself lives in [FloatingCaptureService].
 *
 * Gesture: a quick tap toggles recording; holding the button >=350 ms is
 * push-to-talk (release stops). The bubble hides itself when there is no
 * eligible field, the focused field is a password field, or the overlay
 * permission is missing.
 */
class MurrscribeAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bubble: LinearLayout? = null
    private var bubbleStatus: TextView? = null
    private var bubbleAdded = false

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

    private fun buildBubble(): LinearLayout {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#CC222222"))
            setPadding(24, 16, 24, 16)
        }
        val status = TextView(this).apply {
            text = "Murrscribe"
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        bubbleStatus = status
        val talk = Button(this).apply {
            text = "Talk"
            contentDescription = "Talk — tap to toggle dictation, hold to talk"
        }
        talk.setOnTouchListener(TalkGestureListener())
        container.addView(status)
        container.addView(talk)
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
                        // Quick tap = toggle. (A long-press that somehow races
                        // the runnable takes the push-to-talk stop path above.)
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

    private fun sendCaptureAction(action: String) {
        startService(
            Intent(this, FloatingCaptureService::class.java).setAction(action),
        )
    }

    fun postStatus(text: String) {
        bubbleStatus?.post { bubbleStatus?.text = text }
    }

    private fun refreshVisibility() {
        val view = bubble ?: return
        if (!Settings.canDrawOverlays(this)) {
            hideBubble()
            return
        }
        if (!hasEligibleField()) {
            hideBubble()
            return
        }
        if (bubbleAdded) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = 16
            y = 120
        }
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
     * sensitive-flagged clipboard copy. Returns true only when text was
     * actually inserted into the field; the caller tells the user to paste
     * when this returns false.
     */
    fun deliver(text: String): Boolean {
        val node = focusedInputNode()
        if (node != null && node.isEditable && !node.isPassword) {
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
                postStatus("Inserted")
                return true
            }
        }
        copySensitive(text)
        postStatus("Copied — paste manually")
        return false
    }

    private fun copySensitive(text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText("Murrscribe dictation", text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // API 33+: mark the clip sensitive (hidden preview, kept out of
            // clipboard history / cross-device sync).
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
