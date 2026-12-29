package com.murrscribe.feature.floating

/** Transcription callback supplied by the app (:app graph) to the floating door. */
fun interface FloatingTranscriber {
    suspend fun transcribe(samples: ShortArray, language: String?): String
}

enum class FloatingUiState { Idle, Listening, Processing }

/**
 * The bridge between :app (which owns engines/coordinator) and this
 * feature module's services. Same-process by design (single-process v1);
 * the app registers one transcriber at startup, the accessibility service
 * registers itself while alive. No static session state lives here — the
 * capture service owns the recording, this only routes calls.
 */
object FloatingHost {
    @Volatile var transcriber: FloatingTranscriber? = null

    @Volatile var language: String? = null // null = use the user's selected language

    @Volatile var isCapturing: Boolean = false

    @Volatile var accessibilityService: MurrscribeAccessibilityService? = null

    fun showStatus(text: String) = accessibilityService?.postStatus(text)

    fun showState(state: FloatingUiState) = accessibilityService?.postState(state)

    fun onAudioLevel(level: Float) = accessibilityService?.postLevel(level)

    fun deliver(text: String): Boolean = accessibilityService?.deliver(text) ?: false
}

/** Backwards-readable placeholder kept for status UIs. */
object FloatingMicController {
    const val STATUS: String =
        "floating mode: bubble + capture service wired (enable Accessibility + Overlay in Settings)"
}
