package com.murrscribe.engine.fake

import com.murrscribe.core.AsrEngine
import com.murrscribe.core.AsrSession
import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.LoadRequest
import com.murrscribe.core.Transcript

/**
 * Deterministic fake engine for skeleton tests and UI previews: proves the
 * whole door -> coordinator -> engine -> text -> sink path without a mic
 * model. Never shipped as a user-facing dictation engine.
 */
class FakeAsrEngine : AsrEngine {
    override val id: String = "fake"
    override val displayName: String = "Fake engine (testing)"
    override val isAvailable: Boolean = true

    override fun supportsLanguage(language: String): Boolean = true

    override suspend fun load(request: LoadRequest) = Unit

    override suspend fun newSession(language: String?): AsrSession = object : AsrSession {
        private var sampleCount = 0
        private var cancelled = false

        override suspend fun push(samples: ShortArray) {
            sampleCount += samples.size
        }

        override suspend fun finish(): Transcript {
            if (cancelled) throw AsrUnavailableException("fake session cancelled")
            return Transcript(
                text = "this is a fake dictation test",
                language = language ?: "en",
                rawText = "this is a fake dictation test",
            )
        }

        override fun cancel() {
            cancelled = true
        }
    }

    override fun close() = Unit
}
