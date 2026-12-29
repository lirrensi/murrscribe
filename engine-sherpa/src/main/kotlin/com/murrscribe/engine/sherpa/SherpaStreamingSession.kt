package com.murrscribe.engine.sherpa

import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineStream
import com.murrscribe.core.AsrSession
import com.murrscribe.core.Transcript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext

/**
 * Live Sherpa online session: audio chunks are decoded incrementally and
 * running hypotheses are emitted on [partials] (deduplicated, non-blank
 * only). [finish] flushes via `inputFinished()` and returns the final
 * transcript. All native calls are confined to [Dispatchers.Default];
 * callers must push sequentially (the floating capture forwarder does).
 */
class SherpaStreamingSession(
    private val recognizer: OnlineRecognizer,
    private val stream: OnlineStream,
    private val language: String?,
) : AsrSession {

    private val _partials = MutableSharedFlow<Transcript>(extraBufferCapacity = 16)
    @Volatile private var cancelled = false
    @Volatile private var lastText = ""

    override fun partials(): Flow<Transcript> = _partials.asSharedFlow()

    override suspend fun push(samples: ShortArray) {
        if (cancelled || samples.isEmpty()) return
        withContext(Dispatchers.Default) {
            val floats = FloatArray(samples.size) { samples[it] / 32768f }
            stream.acceptWaveform(floats, 16_000)
            while (recognizer.isReady(stream)) {
                recognizer.decode(stream)
                emitCurrent()
            }
        }
    }

    override suspend fun finish(): Transcript = withContext(Dispatchers.Default) {
        if (!cancelled) {
            stream.inputFinished()
            while (recognizer.isReady(stream)) {
                recognizer.decode(stream)
            }
        }
        val text = currentText()
        Transcript(
            text = text.ifEmpty { lastText },
            language = language,
            rawText = text.ifEmpty { lastText },
        )
    }

    override fun cancel() {
        cancelled = true
        runCatching { stream.release() }
    }

    // Confined to Dispatchers.Default (called from push/finish).
    private fun emitCurrent() {
        val text = currentText()
        if (text.isNotEmpty() && text != lastText) {
            lastText = text
            if (!_partials.tryEmit(Transcript(text = text, language = language, rawText = text))) {
                Log.d(TAG, "partial dropped (subscriber slow): $text")
            }
        }
    }

    private fun currentText(): String = try {
        recognizer.getResult(stream).text.trim()
    } catch (e: Exception) {
        Log.w(TAG, "online getResult failed: ${e.message}")
        ""
    }

    private companion object {
        const val TAG = "SherpaStreaming"
    }
}
