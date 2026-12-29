package com.murrscribe.engine.sherpa

import com.murrscribe.core.AsrEngine
import com.murrscribe.core.AsrSession
import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.LoadRequest

/**
 * Sherpa-ONNX adapter — THE unified ONNX speech engine (Parakeet, Whisper,
 * Moonshine, SenseVoice, Zipformer, Canary, …), one adapter per Sherpa
 * config shape, model packs downloaded only.
 *
 * Status: **stub until the AAR spike** (pin one release AAR by checksum —
 * HumType pins v1.13.8; research latest v2.0.4 — fetch into libs/, never add
 * regular onnxruntime-android). Reporting unavailable honestly beats a
 * half-wired recognizer. See README.md in this module for the spike plan.
 */
class SherpaOnnxEngine : AsrEngine {
    override val id: String = "sherpa-onnx"
    override val displayName: String = "Sherpa-ONNX (Parakeet/Whisper/…)"
    override val isAvailable: Boolean = false

    override fun supportsLanguage(language: String): Boolean = true

    override suspend fun load(request: LoadRequest) {
        throw AsrUnavailableException("sherpa-onnx: AAR spike not done yet (see engine-sherpa/README.md)")
    }

    override suspend fun newSession(language: String?): AsrSession =
        throw AsrUnavailableException("sherpa-onnx: AAR spike not done yet (see engine-sherpa/README.md)")

    override fun close() = Unit
}
