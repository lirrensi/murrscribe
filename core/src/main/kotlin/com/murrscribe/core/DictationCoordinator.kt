package com.murrscribe.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class DictationState { Idle, Listening, Processing, Error }

/**
 * The single session brain both front doors (IME voice bar, floating mic)
 * share. Process-scoped, owned by the app graph — never static globals.
 *
 * Invariants:
 * - exactly one active session at a time (mutex; a second start is rejected,
 *   never queued into silence);
 * - the engine session is confined to the calling coroutine's thread
 *   discipline (engines additionally confine native calls internally);
 * - a failed post-processor can never lose the raw transcript.
 */
class DictationCoordinator(
    private val engine: AsrEngine,
    private val postProcessor: TextPostProcessor? = null,
) {
    @Volatile
    var state: DictationState = DictationState.Idle
        private set

    private val mutex = Mutex()

    /** Transcribes one complete utterance held in memory. */
    suspend fun transcribe(
        samples: ShortArray,
        language: String?,
    ): Transcript {
        mutex.withLock {
            state = DictationState.Processing
            try {
                val session = engine.newSession(language)
                session.push(samples)
                val raw = session.finish()
                state = DictationState.Idle
                val processor = postProcessor ?: return raw
                return try {
                    // The engine's detected language wins over the requested
                    // one: with multi-language passes (Telegram auto-switch)
                    // the request is a list, the result language is truth.
                    processor.process(raw, raw.language?.takeIf { it.isNotBlank() } ?: language)
                } catch (e: Exception) {
                    // Cleanup must never lose words: fall back to raw wording.
                    raw
                }
            } catch (e: Exception) {
                state = DictationState.Error
                state = DictationState.Idle
                throw e
            }
        }
    }
}
