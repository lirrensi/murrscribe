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
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.PopupMenu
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
import java.util.Locale
import kotlin.math.sqrt

/**
 * Door A — the IME voice bar, owner-reversed layout (2026-12-29):
 *
 * ```
 * Row 1: [⌨ switch]        [🎤 voice]        [⌫ backspace]
 * Row 2: [A auto/manual]   [EN language ▾]   [↵ enter]
 * ```
 *
 * The mic is **always** in the top row. In manual mode it is hold-to-talk
 * (press, speak, release transcribes). In auto mode dictation starts when
 * the keyboard appears, stops after ~0.9 s of silence following speech,
 * and the same top-row button becomes Stop while recording.
 *
 * **EN** is a language picker across every language your installed packs
 * already cover (tap → popup). It replaced the old 1/2 preset slots and
 * the translate toggle. A switches auto/manual (persisted) and, as in
 * upstream Whisper+, hands back to the previous keyboard afterwards.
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
    @Volatile private var peakRms = 0f

    private lateinit var btnRecord: MaterialButton
    private lateinit var btnKeyboard: ImageButton
    private lateinit var btnModeAuto: ImageButton
    private lateinit var btnLanguage: MaterialButton
    private lateinit var btnEnter: ImageButton
    private lateinit var btnDel: ImageButton
    private lateinit var processingBar: LinearProgressIndicator
    private lateinit var tvStatus: TextView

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
        btnModeAuto = view.findViewById(R.id.btnModeAuto)
        btnLanguage = view.findViewById(R.id.btnLanguage)
        btnEnter = view.findViewById(R.id.btnEnter)
        btnDel = view.findViewById(R.id.btnDel)
        processingBar = view.findViewById(R.id.processing_bar)
        tvStatus = view.findViewById(R.id.tv_status)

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
            // Pre-create the recorder so a press captures instantly —
            // opening the mic after the press clips short utterances.
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                scope.launch { runCatching { appGraph().audioSource.prepare() } }
            }
            if (appGraph().imeAutoMode) startRecording()
        }
    }

    override fun onFinishInput() {
        cancelRecording()
        scope.launch { runCatching { appGraph().audioSource.releasePrepared() } }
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
            val auto = appGraph().imeAutoMode
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (auto) {
                        // In auto mode the top-row mic is the Stop button.
                        if (recordingJob?.isActive == true) stopAndTranscribe()
                    } else if (transcribing) {
                        showStatus("Please wait…")
                    } else if (checkRecordPermission()) {
                        vibrate()
                        setRecordTint(recording = true)
                        startRecording()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!auto) {
                        setRecordTint(recording = false)
                        if (recordingJob?.isActive == true) stopAndTranscribe()
                    }
                    true
                }
                else -> false
            }
        }

        btnKeyboard.setOnClickListener {
            cancelRecording()
            switchToPreviousInputMethod()
        }

        btnModeAuto.setOnClickListener {
            val graph = appGraph()
            graph.imeAutoMode = !graph.imeAutoMode
            refreshBar()
            // Upstream behaviour: after toggling, hand back to the previous
            // keyboard (auto dictation then runs from there).
            switchToPreviousInputMethod()
        }

        btnLanguage.setOnClickListener { anchor ->
            showLanguagePicker(anchor)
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

    /** Language picker: every language your installed packs already cover. */
    private fun showLanguagePicker(anchor: View) {
        val graph = appGraph()
        val installed = com.murrscribe.core.DefaultCatalog.packs
            .filter { graph.isPackInstalled(it) }
        val languages = buildList {
            installed.forEach { pack ->
                pack.languages.filter { !it.equals("auto", true) }.forEach { add(it.lowercase()) }
            }
            if (isEmpty()) {
                add(graph.selectedLanguage)
                // Still offer the default pack's languages so the user can
                // pre-pick before downloading it.
                com.murrscribe.core.DefaultCatalog.byId(
                    com.murrscribe.core.DefaultCatalog.DEFAULT_PACK_ID,
                )?.languages?.forEach { add(it.lowercase()) }
            }
        }.distinct()

        val popup = PopupMenu(this, anchor)
        languages.forEachIndexed { index, code ->
            val label = try {
                Locale.forLanguageTag(code).getDisplayLanguage(Locale.ROOT)
            } catch (e: Exception) {
                code
            }
            val title = if (label.isBlank()) code.uppercase() else "$label (${code.uppercase()})"
            popup.menu.add(0, index, 0, title)
        }
        popup.menu.setGroupCheckable(0, true, true)
        val currentIndex = languages.indexOfFirst {
            it.equals(graph.selectedLanguage, ignoreCase = true)
        }
        if (currentIndex >= 0) popup.menu.findItem(currentIndex)?.isChecked = true
        popup.setOnMenuItemClickListener { item ->
            graph.selectedLanguage = languages[item.itemId]
            refreshBar()
            true
        }
        popup.show()
    }

    private fun refreshBar() {
        if (!::btnModeAuto.isInitialized) return
        val graph = appGraph()
        btnModeAuto.setImageResource(
            if (graph.imeAutoMode) R.drawable.ic_auto_on_36dp else R.drawable.ic_auto_off_36dp,
        )
        btnLanguage.text = graph.selectedLanguage.uppercase().take(2)
        updateRecordIcon()
    }

    private fun updateRecordIcon() {
        if (!::btnRecord.isInitialized) return
        val showStop = appGraph().imeAutoMode && recordingJob?.isActive == true
        btnRecord.icon = ContextCompat.getDrawable(
            this,
            if (showStop) R.drawable.ic_stop_recording_36dp else R.drawable.ic_mic_48dp,
        )
        btnRecord.contentDescription =
            if (showStop) "Stop recording" else "Hold to talk"
    }

    private fun setRecordTint(recording: Boolean) {
        val colorRes = if (recording) R.color.murrscribe_coral else R.color.murrscribe_primary
        btnRecord.backgroundTintList =
            android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
        updateRecordIcon()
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
        peakRms = 0f
        val now = SystemClock.uptimeMillis()
        lastVoiceAtMs = now
        recordStartedAtMs = now
        showStatus("Listening…")
        processingBar.visibility = View.VISIBLE
        processingBar.isIndeterminate = false
        processingBar.setProgressCompat(100, false)
        setRecordTint(recording = true)
        Log.d(TAG, "record requested (auto=${appGraph().imeAutoMode})")

        val graph = appGraph()
        recordingJob = scope.launch {
            try {
                graph.audioSource.capture { chunk ->
                    synchronized(captured) { captured += chunk }
                    var sumSq = 0.0
                    for (s in chunk) sumSq += s.toDouble() * s.toDouble()
                    val rms = if (chunk.isEmpty()) 0.0 else sqrt(sumSq / chunk.size) / 32768.0
                    if (rms.toFloat() > peakRms) peakRms = rms.toFloat()
                    if (rms > 0.02) {
                        speechSeen = true
                        lastVoiceAtMs = SystemClock.uptimeMillis()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "capture failed", e)
                showStatus("Microphone failed to start")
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
        if (::btnRecord.isInitialized) {
            setRecordTint(recording = false)
            updateRecordIcon()
        }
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
            // Join BEFORE slicing: the capture loop may still be holding the
            // final chunk(s) — slicing immediately clips the utterance tail.
            runCatching { job.join() }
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
            updateRecordIcon()
            processingBar.isIndeterminate = true
            processingBar.visibility = View.VISIBLE
            val durationMs = samples.size * 1000 / 16_000
            Log.d(
                TAG,
                "attempt done: samples=${samples.size} durationMs=$durationMs " +
                    "peakRms=${"%.3f".format(peakRms)} speechSeen=$speechSeen",
            )
            try {
                if (samples.isEmpty()) {
                    showStatus("No audio captured — hold the mic and talk")
                    return@launch
                }
                if (samples.size < 4_000) {
                    showStatus("Too short — hold the mic while you talk")
                    return@launch
                }
                var (transcript, engineLabel) = graph.transcribeBest(samples)
                var text = transcript.text.trim()
                if (text.isEmpty() && peakRms > 0.02f) {
                    // Speech energy exists but the engine heard nothing:
                    // retry once on the speech-trimmed slice (long leading/
                    // trailing silence can bury a short utterance).
                    val trimmed = trimToSpeech(samples)
                    if (trimmed.size != samples.size && trimmed.isNotEmpty()) {
                        Log.d(TAG, "empty result with energy: retrying trimmed (${trimmed.size} samples)")
                        val retry = graph.transcribeBest(trimmed)
                        if (retry.first.text.isNotBlank()) {
                            transcript = retry.first
                            engineLabel = retry.second
                            text = transcript.text.trim()
                        }
                    }
                }
                Log.d(
                    TAG,
                    "result: chars=${text.length} lang=${transcript.language} engine=$engineLabel",
                )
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
                updateRecordIcon()
            }
        }
    }

    /**
     * Slices [samples] to first..last speech-energy window (±300 ms pad).
     * Returns the input unchanged when no window crosses the threshold.
     */
    private fun trimToSpeech(samples: ShortArray): ShortArray {
        val window = 160 // 10 ms at 16 kHz
        var first = -1
        var last = -1
        var i = 0
        while (i < samples.size) {
            var peak = 0
            val end = minOf(i + window, samples.size)
            for (j in i until end) {
                val a = kotlin.math.abs(samples[j].toInt())
                if (a > peak) peak = a
            }
            if (peak > 800) {
                if (first < 0) first = i
                last = end
            }
            i = end
        }
        if (first < 0) return samples
        val pad = 4_800 // 300 ms
        val from = maxOf(0, first - pad)
        val to = minOf(samples.size, last + pad)
        return if (from == 0 && to == samples.size) samples else samples.copyOfRange(from, to)
    }

    private companion object {
        const val TAG = "MurrIME"
    }
}
