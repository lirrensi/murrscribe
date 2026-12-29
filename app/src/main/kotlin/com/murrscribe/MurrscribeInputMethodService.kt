package com.murrscribe

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Door A — the IME voice-bar keyboard, ported faithfully from the proven
 * Whisper+ bar (same controls, same behaviours) onto the new core:
 *
 * - **A** toggles auto mode (persisted; switches back to the previous IME,
 *   upstream behaviour — dictation then starts automatically and stops on
 *   ~0.9 s of silence after speech; the big-mic row hides, Stop appears)
 * - **1 / 2** select language slots (default en / ru; the Setup language
 *   spinner writes the active slot)
 * - **keyboard** switches to the previous IME
 * - **Stop** ends an auto recording immediately
 * - **EN globe** toggles translate-to-English (honoured by Sherpa Whisper
 *   packs via the task parameter; tinyasr has no translate mode)
 * - **big mic**: hold-to-talk in manual mode (release transcribes)
 * - **backspace**: tap deletes, hold repeats (500 ms delay, then 100 ms)
 * - **enter**: sends KEYCODE_ENTER
 */
class MurrscribeInputMethodService : InputMethodService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    private var recordingJob: Job? = null
    private var monitorJob: Job? = null
    private var transcribing = false
    private val captured = mutableListOf<ShortArray>()

    @Volatile private var speechSeen = false
    @Volatile private var lastVoiceAtMs = 0L
    @Volatile private var recordStartedAtMs = 0L

    private var translate = false

    private lateinit var btnRecord: MaterialButton
    private lateinit var btnKeyboard: ImageButton
    private lateinit var btnStop: ImageButton
    private lateinit var btnTranslate: ImageButton
    private lateinit var btnModeAuto: ImageButton
    private lateinit var btnEnter: ImageButton
    private lateinit var btnDel: ImageButton
    private lateinit var btnLang1: ImageButton
    private lateinit var btnLang2: ImageButton
    private lateinit var processingBar: LinearProgressIndicator
    private lateinit var tvStatus: TextView
    private lateinit var layoutButtons: RelativeLayout

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateInputView(): View {
        // The IME window's inflater carries the *system* dialog theme, which
        // MaterialButton rejects (requires a MaterialComponents descendant).
        // Inflate under our app theme instead.
        val themedContext = android.view.ContextThemeWrapper(this, R.style.Theme_Murrscribe)
        val view = layoutInflater.cloneInContext(themedContext)
            .inflate(R.layout.voice_service, null)
        // Lift the bar above the gesture/button navigation strip (IME
        // windows run edge-to-edge; without this the pill slides under it).
        val baseBottomPx = (14 * resources.displayMetrics.density).toInt()
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val navBottom = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.navigationBars(),
            ).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, maxOf(baseBottomPx, navBottom))
            insets
        }

        btnRecord = view.findViewById(R.id.btnRecord)
        btnKeyboard = view.findViewById(R.id.btnKeyboard)
        btnStop = view.findViewById(R.id.btnStop)
        btnTranslate = view.findViewById(R.id.btnTranslate)
        btnModeAuto = view.findViewById(R.id.btnModeAuto)
        btnEnter = view.findViewById(R.id.btnEnter)
        btnDel = view.findViewById(R.id.btnDel)
        btnLang1 = view.findViewById(R.id.btnLang1)
        btnLang2 = view.findViewById(R.id.btnLang2)
        processingBar = view.findViewById(R.id.processing_bar)
        tvStatus = view.findViewById(R.id.tv_status)
        layoutButtons = view.findViewById(R.id.layout_buttons)

        wireButtons()
        refreshBar()
        checkRecordPermission()
        if (appGraph().imeAutoMode) {
            vibrate()
            startRecording()
        }
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (::btnRecord.isInitialized) {
            refreshBar()
            if (appGraph().imeAutoMode) startRecording()
        }
    }

    override fun onFinishInput() {
        cancelRecording()
        super.onFinishInput()
    }

    override fun onDestroy() {
        cancelRecording()
        scope.cancel()
        super.onDestroy()
    }

    // --- bar wiring -----------------------------------------------------------

    private fun wireButtons() {
        btnRecord.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (transcribing) {
                        showStatus("Please wait…")
                    } else if (checkRecordPermission()) {
                        vibrate()
                        setRecordTint(recording = true)
                        startRecording()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    setRecordTint(recording = false)
                    if (recordingJob?.isActive == true) stopAndTranscribe()
                    true
                }
                else -> false
            }
        }

        btnKeyboard.setOnClickListener {
            cancelRecording()
            switchToPreviousInputMethod()
        }

        btnStop.setOnClickListener {
            if (recordingJob?.isActive == true) stopAndTranscribe()
        }

        btnTranslate.setOnClickListener {
            translate = !translate
            refreshBar()
        }

        btnModeAuto.setOnClickListener {
            val graph = appGraph()
            graph.imeAutoMode = !graph.imeAutoMode
            refreshBar()
            // Upstream behaviour: after toggling, hand back to the previous
            // keyboard (auto dictation then runs from there).
            switchToPreviousInputMethod()
        }

        btnLang1.setOnClickListener {
            appGraph().imeActiveSlot = 1
            refreshBar()
        }
        btnLang2.setOnClickListener {
            appGraph().imeActiveSlot = 2
            refreshBar()
        }

        btnEnter.setOnClickListener {
            currentInputConnection?.sendKeyEvent(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER),
            )
        }

        btnDel.setOnTouchListener(object : View.OnTouchListener {
            private var initialDelete: Runnable? = null
            private var repeatDelete: Runnable? = null

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                fun sendDel() {
                    currentInputConnection?.sendKeyEvent(
                        KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL),
                    )
                }
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        sendDel()
                        val initial = Runnable {
                            sendDel()
                            val repeat = object : Runnable {
                                override fun run() {
                                    sendDel()
                                    handler.postDelayed(this, 100)
                                }
                            }
                            repeatDelete = repeat
                            handler.postDelayed(repeat, 100)
                        }
                        initialDelete = initial
                        handler.postDelayed(initial, 500)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        initialDelete?.let { handler.removeCallbacks(it) }
                        repeatDelete?.let { handler.removeCallbacks(it) }
                        initialDelete = null
                        repeatDelete = null
                    }
                }
                return true
            }
        })
    }

    private fun refreshBar() {
        if (!::btnModeAuto.isInitialized) return
        val graph = appGraph()
        val auto = graph.imeAutoMode
        btnModeAuto.setImageResource(
            if (auto) R.drawable.ic_auto_on_36dp else R.drawable.ic_auto_off_36dp,
        )
        val slot = graph.imeActiveSlot
        btnLang1.setImageResource(
            if (slot == 1) R.drawable.ic_counter_1_on_36dp else R.drawable.ic_counter_1_off_36dp,
        )
        btnLang2.setImageResource(
            if (slot == 2) R.drawable.ic_counter_2_on_36dp else R.drawable.ic_counter_2_off_36dp,
        )
        btnTranslate.setImageResource(
            if (translate) R.drawable.ic_english_on_36dp else R.drawable.ic_english_off_36dp,
        )
        layoutButtons.visibility = if (auto) View.GONE else View.VISIBLE
        btnStop.visibility = if (auto) View.VISIBLE else View.GONE
    }

    private fun setRecordTint(recording: Boolean) {
        val colorRes = if (recording) R.color.murrscribe_coral else R.color.murrscribe_primary
        btnRecord.backgroundTintList =
            android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
    }

    private fun showStatus(text: String) {
        if (!::tvStatus.isInitialized) return
        tvStatus.text = text
        tvStatus.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
    }

    private fun checkRecordPermission(): Boolean {
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            showStatus("Microphone permission needed — grant it in the Murrscribe app")
        }
        return granted
    }

    private fun vibrate() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(VibratorManager::class.java)
                manager?.defaultVibrator?.vibrate(
                    VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE),
                )
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)?.vibrate(50)
            }
        } catch (e: Exception) {
            // Haptics are garnish, never fatal.
        }
    }

    // --- recording / transcription -------------------------------------------

    private fun startRecording() {
        if (recordingJob?.isActive == true || transcribing) return
        if (!checkRecordPermission()) return
        synchronized(captured) { captured.clear() }
        speechSeen = false
        val now = SystemClock.uptimeMillis()
        lastVoiceAtMs = now
        recordStartedAtMs = now
        showStatus("")
        processingBar.visibility = View.VISIBLE
        processingBar.isIndeterminate = false
        processingBar.setProgressCompat(100, false)
        setRecordTint(recording = true)

        val graph = appGraph()
        recordingJob = scope.launch {
            runCatching {
                graph.audioSource.capture { chunk ->
                    synchronized(captured) { captured += chunk }
                    var sumSq = 0.0
                    for (s in chunk) sumSq += s.toDouble() * s.toDouble()
                    val rms = if (chunk.isEmpty()) 0.0 else sqrt(sumSq / chunk.size) / 32768.0
                    if (rms > 0.02) {
                        speechSeen = true
                        lastVoiceAtMs = SystemClock.uptimeMillis()
                    }
                }
            }
        }
        // Endpoint watcher: auto mode stops after ~0.9 s of quiet following
        // speech; both modes hard-stop at 30 s (upstream recorder cap).
        monitorJob = scope.launch {
            while (isActive) {
                delay(100)
                val at = SystemClock.uptimeMillis()
                val silenceStop = graph.imeAutoMode && speechSeen &&
                    at - lastVoiceAtMs >= 900
                val capStop = at - recordStartedAtMs >= 30_000
                if (silenceStop || capStop) {
                    stopAndTranscribe()
                    break
                }
            }
        }
    }

    private fun cancelRecording() {
        recordingJob?.cancel()
        recordingJob = null
        monitorJob?.cancel()
        monitorJob = null
        synchronized(captured) { captured.clear() }
        if (::btnRecord.isInitialized) setRecordTint(recording = false)
        if (::processingBar.isInitialized) processingBar.visibility = View.GONE
    }

    private fun stopAndTranscribe() {
        val job = recordingJob ?: return
        recordingJob = null
        monitorJob?.cancel()
        monitorJob = null
        transcribing = true
        val graph = appGraph()
        scope.launch {
            job.cancel()
            val samples: ShortArray = synchronized(captured) {
                val total = captured.sumOf { it.size }
                ShortArray(total).also { out ->
                    var off = 0
                    for (c in captured) {
                        c.copyInto(out, off)
                        off += c.size
                    }
                }
            }
            synchronized(captured) { captured.clear() }
            setRecordTint(recording = false)
            processingBar.isIndeterminate = true
            processingBar.visibility = View.VISIBLE
            try {
                if (samples.isEmpty()) {
                    showStatus("No audio captured — hold the mic and talk")
                    return@launch
                }
                val (transcript, _) = graph.transcribeBest(samples, language = null, translate = translate)
                val text = transcript.text.trim()
                if (text.isEmpty()) {
                    showStatus("No speech heard")
                    return@launch
                }
                val connection = currentInputConnection
                val committed = connection?.commitText("$text ", 1) == true
                showStatus("")
                if (committed && graph.imeAutoMode) {
                    // Slight delay: some apps drop text committed to a
                    // just-deactivated connection (upstream lesson).
                    delay(100)
                    switchToPreviousInputMethod()
                }
            } catch (e: Exception) {
                showStatus("Error: ${e.message}")
            } finally {
                transcribing = false
                processingBar.isIndeterminate = false
                processingBar.visibility = View.GONE
            }
        }
    }
}
