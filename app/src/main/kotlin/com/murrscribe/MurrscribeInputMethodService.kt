package com.murrscribe

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.TextView
import com.murrscribe.core.LoadRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Door A — the IME voice-bar keyboard.
 *
 * Skeleton behaviour: hold the mic button to record, release to transcribe
 * and commitText into the current field. Uses Telegram tinyasr when its
 * downloaded pack is present, otherwise the fake engine (clearly labelled
 * in the status line). Target-fingerprint guarding, real settings, and hot
 * language switching arrive with the coordinator hardening pass.
 */
class MurrscribeInputMethodService : InputMethodService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var recordingJob: Job? = null
    private val captured = mutableListOf<ShortArray>()
    private lateinit var status: TextView

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.voice_service, null)
        status = view.findViewById(R.id.status)
        val mic = view.findViewById<Button>(R.id.btnMic)
        mic.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRecording()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopAndTranscribe()
                    true
                }
                else -> false
            }
        }
        status.text = getString(R.string.ime_hint)
        return view
    }

    private fun hasMicPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("ClickableViewAccessibility") // touch handled explicitly above
    private fun startRecording() {
        if (recordingJob?.isActive == true) return
        if (!hasMicPermission()) {
            status.text = "Microphone permission missing — grant it in the Murrscribe app."
            return
        }
        captured.clear()
        val graph = appGraph()
        recordingJob = scope.launch {
            status.text = "Listening… (release to transcribe)"
            runCatching {
                graph.audioSource.capture { chunk ->
                    synchronized(captured) { captured += chunk }
                }
            }
        }
    }

    private fun stopAndTranscribe() {
        val job = recordingJob ?: return
        val graph = appGraph()
        scope.launch {
            job.cancel()
            recordingJob = null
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
            captured.clear()
            if (samples.isEmpty()) {
                status.text = "No audio captured."
                return@launch
            }
            try {
                val (transcript, engineLabel) = withContext(Dispatchers.Default) {
                    if (graph.tinyModelsPresent()) {
                        val (pack, vad) = graph.tinyModelFiles()
                        graph.tinyAsrEngine.load(
                            LoadRequest(pack.absolutePath, vad.absolutePath, "en"),
                        )
                        graph.coordinatorFor(graph.tinyAsrEngine)
                            .transcribe(samples, "en") to "tinyasr"
                    } else {
                        graph.coordinatorFor(graph.fakeEngine)
                            .transcribe(samples, "en") to "fake (no model pack yet)"
                    }
                }
                val connection = currentInputConnection
                if (connection == null) {
                    status.text = "No input connection: $transcript"
                } else {
                    connection.commitText(transcript.text + " ", 1)
                    status.text = "[$engineLabel] ${transcript.text}"
                }
            } catch (e: Exception) {
                status.text = "Error: ${e.message}"
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
