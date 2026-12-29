package com.murrscribe.engine.tinyasr

import com.murrscribe.asr.TinyAsr
import com.murrscribe.core.AsrEngine
import com.murrscribe.core.AsrSession
import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.LoadRequest
import com.murrscribe.core.Transcript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Adapter exposing Telegram tinyasr behind the shared [AsrEngine] contract.
 * This is the **default** engine (owner decision): tiny, fast, offline,
 * `en/ru/uk` pack. Model files live outside the APK (downloaded packs);
 * only the 6 MB `.so` ships in code.
 */
class TinyAsrEngine(
    private val tinyAsr: TinyAsr = TinyAsr(),
) : AsrEngine {
    override val id: String = "tinyasr"
    override val displayName: String = "Telegram tinyasr"
    override val isAvailable: Boolean get() = TinyAsr.version() >= 0

    override fun supportsLanguage(language: String): Boolean =
        tinyAsr.getLanguages().any { it.equals(language, ignoreCase = true) }

    override suspend fun load(request: LoadRequest) {
        val vad = request.secondaryPath
            ?: throw AsrUnavailableException("tinyasr: VAD model path missing in LoadRequest")
        val ok = withContext(Dispatchers.Default) {
            tinyAsr.loadModel(request.modelPath, vad)
        }
        if (!ok) throw AsrUnavailableException("tinyasr: failed to load ${request.modelPath}")
    }

    override suspend fun newSession(language: String?): AsrSession = object : AsrSession {
        private val chunks = mutableListOf<ShortArray>()
        @Volatile private var cancelled = false

        override suspend fun push(samples: ShortArray) {
            chunks += samples.copyOf()
        }

        override suspend fun finish(): Transcript {
            if (cancelled) throw AsrUnavailableException("tinyasr session cancelled")
            if (!tinyAsr.isLoaded()) {
                throw AsrUnavailableException("tinyasr models not loaded (download them in Setup)")
            }
            val total = chunks.sumOf { it.size }
            val floats = FloatArray(total)
            var offset = 0
            for (chunk in chunks) {
                for (i in chunk.indices) {
                    // Unnormalized PCM16/32768: tinyasr runs its own Silero VAD.
                    floats[offset + i] = chunk[i] / 32768f
                }
                offset += chunk.size
            }
            val result = withContext(Dispatchers.Default) {
                tinyAsr.transcribe(floats, language)
            }
            return Transcript(
                text = result.text,
                language = result.language,
                words = result.words,
                rawText = result.text,
            )
        }

        override fun cancel() {
            cancelled = true
            chunks.clear()
        }
    }

    override fun close() = tinyAsr.close()
}

/** Supported language codes of the currently shipped default pack. */
fun tinyAsrPackLanguages(): List<String> = TinyAsr.LANGUAGES.toList()
