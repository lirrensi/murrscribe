package com.murrscribe.engine.remote

import com.murrscribe.core.AsrEngine
import com.murrscribe.core.AsrSession
import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.LoadRequest

/**
 * Placeholder for cloud ASR adapters (Groq/OpenAI/Deepgram-style endpoints).
 * By design a remote engine is just an [AsrEngine] whose session buffers
 * audio and posts it on finish() — same contract, no runtime, no model.
 *
 * Not wired up yet: endpoint selection, auth, and upload formats are a
 * post-base feature (see docs/EXPANSION_WISHLIST.md). Until then this
 * engine honestly reports itself unavailable.
 */
class RemoteAsrEngine(
    private val endpointProvider: () -> String? = { null },
) : AsrEngine {
    override val id: String = "remote"
    override val displayName: String = "Remote service (not configured)"
    override val isAvailable: Boolean = false

    override fun supportsLanguage(language: String): Boolean = true

    override suspend fun load(request: LoadRequest) = Unit

    override suspend fun newSession(language: String?): AsrSession {
        if (endpointProvider() == null) {
            throw AsrUnavailableException("remote engine: no endpoint configured")
        }
        return object : AsrSession {
            override suspend fun push(samples: ShortArray) = Unit
            override suspend fun finish(): com.murrscribe.core.Transcript =
                throw AsrUnavailableException("remote engine: upload not implemented yet")
            override fun cancel() = Unit
        }
    }

    override fun close() = Unit
}
