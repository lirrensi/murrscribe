package com.murrscribe.feature.floating

import kotlinx.coroutines.flow.Flow

/** Transcription callback supplied by the app (:app graph) to the floating door. */
fun interface FloatingTranscriber {
    suspend fun transcribe(samples: ShortArray, language: String?): String
}

/**
 * Live streaming session supplied by the app graph: chunks pushed in,
 * partial hypotheses out, final text from [finish]. Used only when a
 * streaming pack is installed (Settings kill-switch permitting); the
 * offline transcriber above remains the fallback path.
 */
interface FloatingStreamingSession {
    suspend fun push(samples: ShortArray)
    fun partials(): Flow<String>
    suspend fun finish(): String
    fun cancel()
}

/** Opens a live session for the floating door, or null to stay offline. */
fun interface FloatingStreamingOpener {
    suspend fun open(language: String?): FloatingStreamingSession?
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

    /** Floating quiet-stop in ms (0 = off) — Settings, synced from the app graph. */
    @Volatile var quietStopMs: Int = 0

    /** Auto-insert at the cursor (true = default HumType path; false = offer only). */
    @Volatile var autoInsert: Boolean = true

    /** Live insertion during streaming capture (Settings, synced from graph). */
    @Volatile var liveInsertEnabled: Boolean = true

    /** Streaming-session factory supplied by the app graph (null = offline only). */
    @Volatile var streamingOpener: FloatingStreamingOpener? = null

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

    /** Keeps the result pending for the bubble's Insert/Copy offer. */
    fun offer(text: String) = accessibilityService?.offerUndelivered(text)

    /** One live hypothesis during streaming capture: insert it (or preview it). */
    fun onLivePartial(text: String, generation: Long) =
        accessibilityService?.onLivePartial(text, generation)

    /** Ends a live session: replaces provisional text with the final result. */
    fun finalizeLive(text: String, generation: Long): Boolean =
        accessibilityService?.finalizeLive(text, generation) ?: false

    /** Removes provisional live text (cancel path). */
    fun clearLive(generation: Long) = accessibilityService?.clearLive(generation)

    fun cancelSession() = accessibilityService?.cancelGuard()

    /** Mic just closed: lets the gesture machine finish its tap/hold cycle. */
    fun recordingFinished() = accessibilityService?.onRecordingFinished()
}

/** Backwards-readable placeholder kept for status UIs. */
object FloatingMicController {
    const val STATUS: String =
        "floating mode: bubble + capture service wired (enable Accessibility + Overlay in Settings)"
}
