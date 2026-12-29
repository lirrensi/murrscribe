package com.murrscribe.feature.floating

/** Transcription callback supplied by the app (:app graph) to the floating door. */
fun interface FloatingTranscriber {
    suspend fun transcribe(samples: ShortArray, language: String?): String
}

enum class FloatingUiState { Idle, Starting, Listening, Processing }

/**
 * The bridge between :app (which owns engines/coordinator) and this
 * feature module's services. Same-process by design (single-process v1);
 * the app registers one transcriber at startup, the accessibility service
 * registers itself while alive. Session state (guard, target snapshot)
 * lives in the accessibility service, mirroring HumType's topology.
 */
object FloatingHost {
    @Volatile var transcriber: FloatingTranscriber? = null

    @Volatile var language: String? = null // null = use the user's selected language

    @Volatile var isCapturing: Boolean = false

    /** True between STOP and transcribe-finish (the "Finishing" phase). */
    @Volatile var isProcessing: Boolean = false

    /** Live mic loudness 0..1 for the bubble ring/wave (RMS, capture-fed). */
    @Volatile var audioLevel: Float = 0f

    @Volatile var uiState: FloatingUiState = FloatingUiState.Idle

    @Volatile var accessibilityService: MurrscribeAccessibilityService? = null

    fun showStatus(text: String) = accessibilityService?.say(text)

    /** Clears any lingering bubble note immediately (success path). */
    fun clearNote() = accessibilityService?.clearNote()

    fun showState(state: FloatingUiState) {
        uiState = state
        android.util.Log.d("MurrBubble", "uiState -> $state")
        accessibilityService?.postState(state)
    }

    fun onAudioLevel(level: Float) {
        audioLevel = level.coerceIn(0f, 1f)
    }

    /** Auto-insert attempt for a finished dictation. True only if committed. */
    fun deliver(text: String, generation: Long): Boolean =
        accessibilityService?.deliverAuto(text, generation) ?: false

    fun cancelSession() = accessibilityService?.cancelGuard()

    /** Mic just closed: lets the gesture machine finish its tap/hold cycle. */
    fun recordingFinished() = accessibilityService?.onRecordingFinished()
}

/** Backwards-readable placeholder kept for status UIs. */
object FloatingMicController {
    const val STATUS: String =
        "floating mode: bubble + capture service wired (enable Accessibility + Overlay in Settings)"
}
