package com.murrscribe.engine.sherpa

import android.util.Log
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentification
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationConfig
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationWhisperConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Sherpa-ONNX spoken language identification (Settings → detector choice
 * "Sherpa Whisper LID"). Sherpa's SLID reuses a multilingual Whisper
 * pack's encoder+decoder graphs — no separate LID weights exist to
 * download; whichever Whisper multilingual pack is installed (tiny
 * recommended) drives it. Returns a Whisper language code ("en", "ru",
 * "uk", …) or null when no usable pack / detection fails — callers fall
 * back to the user's selected language, never guess silently.
 */
class SherpaLanguageDetector {

    private var detector: SpokenLanguageIdentification? = null
    private var loadedKey: String? = null

    val isAvailable: Boolean
        get() = try {
            Class.forName("com.k2fsa.sherpa.onnx.SpokenLanguageIdentification")
            true
        } catch (e: Throwable) {
            false
        }

    /** Loads (or reuses) the SLID recognizer for one Whisper pack's graphs. */
    suspend fun load(encoderPath: String, decoderPath: String) {
        val key = "$encoderPath|$decoderPath"
        if (key == loadedKey && detector != null) return
        val created = withContext(Dispatchers.Default) {
            SpokenLanguageIdentification(
                null,
                SpokenLanguageIdentificationConfig(
                    whisper = SpokenLanguageIdentificationWhisperConfig(
                        encoder = encoderPath,
                        decoder = decoderPath,
                    ),
                    numThreads = 2,
                ),
            )
        }
        withContext(Dispatchers.Default) { detector?.release() }
        detector = created
        loadedKey = key
        Log.d(TAG, "SLID loaded: encoder=${encoderPath.substringAfterLast('/')}")
    }

    /** Detected language code for [samples] (16 kHz mono PCM16), or null. */
    suspend fun detect(samples: ShortArray): String? {
        val engine = detector ?: return null
        if (samples.isEmpty()) return null
        return withContext(Dispatchers.Default) {
            val stream = engine.createStream()
            try {
                val floats = FloatArray(samples.size) { samples[it] / 32768f }
                stream.acceptWaveform(floats, 16_000)
                engine.compute(stream)?.takeIf { it.isNotBlank() }?.lowercase()
            } catch (e: Exception) {
                Log.w(TAG, "SLID compute failed: ${e.message}")
                null
            } finally {
                runCatching { stream.release() }
            }
        }
    }

    fun close() {
        detector?.release()
        detector = null
        loadedKey = null
    }

    private companion object {
        const val TAG = "SherpaLid"
    }
}
