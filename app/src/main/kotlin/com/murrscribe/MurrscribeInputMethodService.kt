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
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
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
    private lateinit var inputRoot: LinearLayout

    /** Open language panel inside the bar (null = closed). */
    private var languagePanel: View? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateInputView(): View {
        // The IME window's inflater carries the *system* dialog theme, which
        // MaterialButton rejects (requires a MaterialComponents descendant).
        // Inflate under our app theme instead.
        val themedContext = android.view.ContextThemeWrapper(this, R.style.Theme_Murrscribe)
        val view = layoutInflater.cloneInContext(themedContext)
            .inflate(R.layout.voice_service, null)
        inputRoot = view as LinearLayout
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

    override fun onFinishInputView(finishingInput: Boolean) {
        dismissLanguagePanel()
        super.onFinishInputView(finishingInput)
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
                        showStatus(getString(R.string.ime_status_waiting))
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

    /**
     * Language picker: check any subset of the languages your installed
     * packs cover (multi-select since 0.1.3 — the checked set is the
     * whitelist engines may auto-detect among). Rendered as a panel
     * inserted into the bar itself (PopupWindow never surfaces from an
     * IME window — device-verified); changes apply immediately and
     * tapping the language button again closes the panel.
     */
    private fun showLanguagePicker(anchor: View) {
        Log.d(TAG, "showLanguagePicker panelOpen=${languagePanel != null}")
        // Toggle: tapping the language button while open closes the panel.
        if (languagePanel != null) {
            dismissLanguagePanel()
            return
        }
        val graph = appGraph()
        val installed = graph.catalogPacks
            .filter { graph.isPackInstalled(it) }
        val languages = buildList {
            installed.forEach { pack ->
                pack.languages.filter { !it.equals("auto", true) }.forEach { add(it.lowercase()) }
            }
            if (isEmpty()) {
                add(graph.selectedLanguage)
                // Still offer the default pack's languages so the user can
                // pre-pick before downloading it.
                graph.catalogById(
                    com.murrscribe.core.DefaultCatalog.DEFAULT_PACK_ID,
                )?.languages?.forEach { add(it.lowercase()) }
            }
        }.distinct()

        fun labelOf(code: String): String {
            val label = try {
                Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault())
                    .replaceFirstChar { it.titlecase(Locale.getDefault()) }
            } catch (e: Exception) {
                code
            }
            return if (label.isBlank()) code.uppercase() else "$label (${code.uppercase()})"
        }

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(
                ContextCompat.getColor(
                    this@MurrscribeInputMethodService,
                    R.color.murrscribe_surface_container,
                ),
            )
        }
        val onSurface = ContextCompat.getColor(this, R.color.murrscribe_on_surface)
        var applying = false
        var manualBeforeAuto = graph.selectedLanguages.takeIf { it.isNotEmpty() } ?: languages
        val boxes = mutableListOf<Pair<String, CheckBox>>()
        lateinit var autoBox: CheckBox
        languages.forEach { code ->
            val box = CheckBox(this).apply {
                text = labelOf(code)
                textSize = 15f
                setTextColor(onSurface)
                isChecked = graph.autoLanguageSelection ||
                    graph.selectedLanguages.any { it.equals(code, true) }
            }
            box.setOnCheckedChangeListener { _, on ->
                if (applying) return@setOnCheckedChangeListener
                // In Auto the stored set is empty but every box is checked:
                // the effective current set is the full picker list.
                val current = graph.selectedLanguages
                    .ifEmpty { languages }
                if (!on && current.size <= 1 && current.any { it.equals(code, true) }) {
                    // Last checked language: revert and say why.
                    box.isChecked = true
                    Toast.makeText(
                        this@MurrscribeInputMethodService,
                        R.string.set_languages_at_least_one,
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@setOnCheckedChangeListener
                }
                val next = current.toMutableList()
                if (on) {
                    if (next.none { it.equals(code, true) }) next.add(code)
                } else {
                    next.removeAll { it.equals(code, true) }
                }
                // Persist in picker order so the primary (first) is stable.
                val chosen = languages.filter { c -> next.any { it.equals(c, true) } }
                graph.selectedLanguages = chosen
                manualBeforeAuto = chosen
                if (autoBox.isChecked) {
                    applying = true
                    autoBox.isChecked = false
                    applying = false
                }
                refreshBar()
            }
            boxes += code to box
            container.addView(box)
        }
        // Auto row (inserted on top): empty stored selection = every pack
        // may use all of its own languages. Manual toggles below exit it.
        autoBox = CheckBox(this).apply {
            text = getString(R.string.languages_pick_auto)
            textSize = 15f
            setTextColor(onSurface)
            isChecked = graph.autoLanguageSelection
        }
        autoBox.setOnCheckedChangeListener { _, on ->
            if (applying) return@setOnCheckedChangeListener
            applying = true
            if (on) {
                manualBeforeAuto = graph.selectedLanguages.takeIf { it.isNotEmpty() }
                    ?: manualBeforeAuto
                graph.selectedLanguages = emptyList()
                boxes.forEach { (_, box) ->
                    box.isChecked = true
                    box.isEnabled = false
                    box.alpha = 0.45f
                }
            } else {
                val restored = manualBeforeAuto
                    .filter { c -> languages.any { it.equals(c, true) } }
                    .ifEmpty { languages }
                graph.selectedLanguages = restored
                boxes.forEach { (code, box) ->
                    box.isChecked = restored.any { it.equals(code, true) }
                    box.isEnabled = true
                    box.alpha = 1f
                }
            }
            applying = false
            refreshBar()
        }
        if (graph.autoLanguageSelection) {
            boxes.forEach { (_, box) ->
                box.isEnabled = false
                box.alpha = 0.45f
            }
        }
        container.addView(autoBox, 0)

        // Present inside the IME window itself: PopupWindow (any show
        // style) never surfaces from an IME window on-device — it is
        // created but clipped/z-order-hidden under the keyboard. The bar
        // root is wrap-content, so inserting the panel at its top grows
        // the IME window upward instead. Tap the language button again
        // (or start recording) to dismiss.
        languagePanel = container
        inputRoot.addView(
            container,
            0,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) },
        )
        inputRoot.requestLayout()
        anchor.rootView.requestLayout()
        Log.d(TAG, "language panel inserted, rootChildren=${inputRoot.childCount} rootH=${inputRoot.height}")
    }

    private fun dismissLanguagePanel() {
        val panel = languagePanel ?: return
        languagePanel = null
        if (::inputRoot.isInitialized) inputRoot.removeView(panel)
    }

    private fun refreshBar() {
        if (!::btnModeAuto.isInitialized) return
        val graph = appGraph()
        btnModeAuto.setImageResource(
            if (graph.imeAutoMode) R.drawable.ic_auto_on_36dp else R.drawable.ic_auto_off_36dp,
        )
        val langs = graph.selectedLanguages
        btnLanguage.text = when {
            langs.isEmpty() -> "AUTO"
            langs.size == 1 -> langs.first().uppercase().take(2)
            else -> langs.first().uppercase().take(2) + "+" + (langs.size - 1)
        }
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
        if (recording) dismissLanguagePanel()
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
            showStatus(getString(R.string.ime_status_mic_permission))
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
        showStatus(getString(R.string.ime_status_listening))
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
                showStatus(getString(R.string.ime_status_mic_failed))
            }
        }
        // Endpoint watcher: auto mode stops after ~0.9 s of quiet following
        // speech; both modes hard-stop at 30 s (upstream recorder cap).
        monitorJob = scope.launch {
            while (isActive) {
                delay(100)
                val at = SystemClock.uptimeMillis()
                val silenceMs = graph.silenceAutoStopMs
                val silenceStop = silenceMs > 0 && graph.imeAutoMode && speechSeen &&
                    at - lastVoiceAtMs >= silenceMs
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
                    showStatus(getString(R.string.ime_status_no_audio))
                    return@launch
                }
                if (samples.size < 4_000) {
                    showStatus(getString(R.string.ime_status_too_short))
                    return@launch
                }
                // AppGraph owns the empty-result rescue chain (trimmed +
                // gain-boosted retry, then next installed engine).
                val (transcript, engineLabel) = graph.transcribeBest(
                    samples,
                    hasSpeechEnergy = peakRms > 0.008f,
                )
                val text = transcript.text.trim()
                Log.d(
                    TAG,
                    "result: chars=${text.length} lang=${transcript.language} engine=$engineLabel",
                )
                if (text.isEmpty()) {
                    showStatus(getString(R.string.ime_status_no_speech))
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
                showStatus(getString(R.string.ime_status_error, e.message))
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
