package com.murrscribe.core

/**
 * Audio capture seam. Implementations stream 16 kHz mono PCM16 chunks until
 * the calling coroutine is cancelled. A fake WAV-loopback implementation of
 * this interface makes the whole pipeline testable without a microphone.
 */
interface AudioSource {
    suspend fun capture(onSamples: (ShortArray) -> Unit)
}

/** Where finished text ends up (IME commit, accessibility insert, paste…). */
fun interface TextSink {
    fun insert(text: String): SinkResult
}

data class SinkResult(val success: Boolean, val message: String = "")

/**
 * Independent spoken-language identification, as a pluggable pre-stage
 * (owner future want: enable/disable, best detector TBD by spike).
 * Implementations return a BCP-47-ish code ("en", "ru", …) or null when
 * unsure. The ASR engine's own detection is never trusted over the user's
 * explicit language pick by default.
 */
interface LanguageDetector {
    val id: String
    var enabled: Boolean
    suspend fun detect(samples: ShortArray, sampleRateHz: Int = 16_000): String?
}

/**
 * One-off text post-processing stage after ASR (cleanup rules first;
 * a small local ONNX model or a user-configured remote endpoint later).
 * Must always be able to fall back to the raw transcript.
 */
interface TextPostProcessor {
    val id: String
    suspend fun process(transcript: Transcript, language: String?): Transcript
}
