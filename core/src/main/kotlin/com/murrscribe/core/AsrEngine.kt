package com.murrscribe.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Files/paths an engine needs loaded before it can recognize. */
data class LoadRequest(
    /** Primary model file or pack path (engine-defined meaning). */
    val modelPath: String,
    /** Optional secondary file (e.g. VAD model for tinyasr). */
    val secondaryPath: String? = null,
    /** Language the engine should be prepared for, when it is not universal. */
    val language: String? = null,
    /** Pack directory for multi-file model packs (e.g. Sherpa-ONNX). */
    val packDir: String? = null,
    /** Runtime family/config shape inside the owning engine, when it has several. */
    val family: String? = null,
    /** Engine-defined overrides (file roles, modelType, numThreads, endpoints…). */
    val extras: Map<String, String> = emptyMap(),
)

/** Thrown (or returned via session failure) when an engine cannot run yet. */
class AsrUnavailableException(message: String) : Exception(message)

/**
 * The single engine contract every ASR backend implements (local ONNX via
 * Sherpa, tinyasr, remote endpoints, fakes in tests). Adding an engine =
 * adding one adapter module implementing this interface; nothing else in
 * the app changes.
 */
interface AsrEngine {
    /** Stable machine id, e.g. "tinyasr", "sherpa-onnx", "fake". */
    val id: String

    /** Human-readable name for UI/catalog purposes. */
    val displayName: String

    /** True when this build can actually run (native lib present, stub done). */
    val isAvailable: Boolean

    fun supportsLanguage(language: String): Boolean

    /** Heavy init. Must be called off the main thread. */
    suspend fun load(request: LoadRequest)

    /** Starts a session pinned to [language] (or auto when null, if supported). */
    suspend fun newSession(language: String?): AsrSession

    /** True when this engine can stream partial results for a loaded pack. */
    val supportsStreaming: Boolean
        get() = false

    /**
     * Starts a streaming session: [AsrSession.push] feeds audio live and
     * [AsrSession.partials] emits running hypotheses until [AsrSession.finish]
     * returns the final transcript (after inputFinished/flush semantics).
     */
    suspend fun newStreamingSession(language: String?): AsrSession =
        throw AsrUnavailableException("streaming not supported by $id")

    fun close()
}

/** One recognition session. Audio is pushed as 16 kHz mono PCM16 chunks. */
interface AsrSession {
    suspend fun push(samples: ShortArray)
    suspend fun finish(): Transcript
    fun cancel()

    /**
     * Running hypotheses for streaming-capable sessions (live insertion /
     * previews). Offline sessions emit nothing; post-processing applies
     * only to the [finish] result, never to partials.
     */
    fun partials(): Flow<Transcript> = emptyFlow()
}
