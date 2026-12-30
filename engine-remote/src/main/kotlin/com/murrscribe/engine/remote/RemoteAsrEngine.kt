package com.murrscribe.engine.remote

import com.murrscribe.core.AsrEngine
import com.murrscribe.core.AsrSession
import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.LoadRequest
import com.murrscribe.core.Transcript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URI

/**
 * User-configured remote ASR: one buffered utterance uploaded to the
 * provider endpoint the user picked (see [RemoteProviders] presets).
 *
 * Configuration is the user's choice — provider preset, endpoint override,
 * API key, model, language, timeout — set at construction or overridden
 * per-load via `LoadRequest.extras` (`provider`, `endpoint`, `apiKey`,
 * `model`, `language`, `region`, `timeoutMs`, `wire`). A blank endpoint or
 * model means "the preset's default". Nothing is sent anywhere until a
 * session finishes, and then only to that endpoint. The request syntax of
 * every provider is testable without a key via [RemoteRequestBuilder].
 *
 * Backwards compatible with the original OpenAI-compatible behaviour:
 * `RemoteAsrConfig(endpointUrl = "https://…/v1/audio/transcriptions",
 * apiKey = …, model = "whisper-1")` is still the default custom shape.
 */
data class RemoteAsrConfig(
    val endpointUrl: String? = null,
    val apiKey: String? = null,
    /** Blank = the provider preset's default model. */
    val model: String = "",
    val language: String? = null,
    val timeoutMs: Int = 120_000,
    /** Preset id from [RemoteProviders]; unknown ids behave like custom. */
    val providerId: String = "custom-openai",
    /** Explicit wire override; null = the preset's wire shape. */
    val wireFormat: WireFormat? = null,
    /** Replaces `{region}` in preset endpoints (Azure). */
    val region: String = "eastus",
    /** AssemblyAI poll interval; also the pause between job checks. */
    val pollIntervalMs: Long = 1_500,
) {
    fun resolvedPreset(): RemoteProviderPreset? = RemoteProviders.byId(providerId)

    fun effectiveWire(): WireFormat =
        wireFormat ?: resolvedPreset()?.wireFormat ?: WireFormat.OPENAI_MULTIPART

    fun effectiveModel(): String =
        model.trim().ifBlank { resolvedPreset()?.defaultModel }.orEmpty()

    /**
     * Endpoint to actually call: explicit override, else the preset's,
     * with `{model}` / `{region}` placeholders substituted. Null when
     * neither is set (custom provider with no endpoint entered yet).
     */
    fun resolvedEndpointUrl(): String? {
        val raw = endpointUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: resolvedPreset()?.endpointUrl?.takeIf { it.isNotEmpty() }
            ?: return null
        val resolved = raw
            .replace("{region}", region.trim().ifBlank { "eastus" })
            .replace("{model}", effectiveModel().replace(" ", "%20"))
        return resolved.takeIf { !it.contains('{') && !it.contains('}') }
    }
}

class RemoteAsrEngine(
    initialConfig: RemoteAsrConfig = RemoteAsrConfig(),
    private val endpointProvider: () -> String? = { null },
) : AsrEngine {
    override val id: String = "remote"

    override val displayName: String
        get() = config.resolvedPreset()?.let { "Remote · ${it.displayName}" }
            ?: "Remote service (user endpoint)"

    @Volatile
    private var config: RemoteAsrConfig = initialConfig

    override val isAvailable: Boolean
        get() = effectiveConfig().resolvedEndpointUrl() != null

    override fun supportsLanguage(language: String): Boolean = true

    override suspend fun load(request: LoadRequest) {
        val ex = request.extras
        val endpointFromPath = request.modelPath.takeIf {
            it.startsWith("http://") || it.startsWith("https://")
        }
        val newProvider = ex["provider"] ?: ex["providerId"] ?: config.providerId
        val providerChanged = newProvider != config.providerId
        val newWire = (ex["wire"] ?: ex["wireFormat"])?.let { raw ->
            runCatching { WireFormat.valueOf(raw.uppercase()) }.getOrNull()
        } ?: config.wireFormat
        config = config.copy(
            // A provider switch resets endpoint/model to the new preset's
            // defaults unless this load explicitly carries overrides —
            // carrying the old provider's model/endpoint over would be wrong.
            endpointUrl = ex["endpoint"] ?: endpointFromPath
                ?: if (providerChanged) "" else config.endpointUrl,
            apiKey = ex["apiKey"] ?: config.apiKey,
            model = ex["model"] ?: if (providerChanged) "" else config.model,
            language = request.language ?: ex["language"] ?: config.language,
            timeoutMs = ex["timeoutMs"]?.toIntOrNull() ?: config.timeoutMs,
            providerId = newProvider,
            wireFormat = newWire,
            region = ex["region"] ?: config.region,
            pollIntervalMs = ex["pollIntervalMs"]?.toLongOrNull() ?: config.pollIntervalMs,
        )
    }

    override suspend fun newSession(language: String?): AsrSession {
        if (!isAvailable) {
            throw AsrUnavailableException(
                "remote engine: no endpoint configured (set one in Settings/extras)",
            )
        }
        return object : AsrSession {
            private val chunks = mutableListOf<ShortArray>()
            @Volatile private var cancelled = false

            override suspend fun push(samples: ShortArray) {
                chunks += samples.copyOf()
            }

            override suspend fun finish(): Transcript {
                if (cancelled) throw AsrUnavailableException("remote session cancelled")
                val total = chunks.sumOf { it.size }
                val lang = language ?: config.language
                if (total == 0) return Transcript(text = "", language = lang, rawText = "")
                val cfg = effectiveConfig()
                val preset = cfg.resolvedPreset()
                if (preset?.requiresApiKey == true && cfg.apiKey.isNullOrBlank()) {
                    throw AsrUnavailableException(
                        "remote ASR: no API key set for ${preset.displayName} " +
                            "(Settings → Remote transcription)",
                    )
                }
                val pcm = ShortArray(total)
                var off = 0
                for (c in chunks) {
                    c.copyInto(pcm, off)
                    off += c.size
                }
                chunks.clear()
                return withContext(Dispatchers.IO) {
                    transcribe(cfg, pcm, lang)
                }
            }

            override fun cancel() {
                cancelled = true
                chunks.clear()
            }
        }
    }

    override fun close() = Unit

    private fun effectiveConfig(): RemoteAsrConfig {
        if (config.resolvedEndpointUrl() != null) return config
        val provided = endpointProvider()?.trim()
        return if (!provided.isNullOrEmpty()) config.copy(endpointUrl = provided) else config
    }

    private fun transcribe(cfg: RemoteAsrConfig, pcm: ShortArray, language: String?): Transcript {
        val wire = cfg.effectiveWire()
        if (wire == WireFormat.ASSEMBLYAI_ASYNC) return transcribeAssembly(cfg, pcm, language)
        val request = RemoteRequestBuilder.build(cfg, pcm, language)
        val body = executeOrThrow(cfg, request)
        return RemoteResponseParser.parse(wire, body, RemoteProviders.baseCode(language))
    }

    /** AssemblyAI: upload -> create job -> poll to completion (bounded). */
    private fun transcribeAssembly(
        cfg: RemoteAsrConfig,
        pcm: ShortArray,
        language: String?,
    ): Transcript {
        val uploadBody = executeOrThrow(cfg, RemoteRequestBuilder.build(cfg, pcm, language))
        val uploadUrl = try {
            MiniJson.parse(uploadBody).asObject()?.str("upload_url")
        } catch (e: Exception) {
            null
        } ?: JsonText.extractString(uploadBody, "upload_url")
            ?: throw AsrUnavailableException(
                "remote ASR (AssemblyAI): upload response has no 'upload_url'",
            )
        val createBody = executeOrThrow(
            cfg,
            RemoteRequestBuilder.buildAssemblyCreate(cfg, uploadUrl, language),
        )
        val jobId = try {
            MiniJson.parse(createBody).asObject()?.str("id")
        } catch (e: Exception) {
            null
        } ?: JsonText.extractString(createBody, "id")
            ?: throw AsrUnavailableException(
                "remote ASR (AssemblyAI): create response has no job 'id'",
            )
        val deadline = System.currentTimeMillis() + cfg.timeoutMs.coerceAtLeast(1_000)
        while (true) {
            val pollBody = executeOrThrow(cfg, RemoteRequestBuilder.buildAssemblyPoll(cfg, jobId))
            val status = try {
                MiniJson.parse(pollBody).asObject()?.str("status")
            } catch (e: Exception) {
                null
            } ?: JsonText.extractString(pollBody, "status")
            when {
                status.equals("completed", true) ->
                    return RemoteResponseParser.parse(
                        WireFormat.ASSEMBLYAI_ASYNC, pollBody,
                        RemoteProviders.baseCode(language),
                    )
                status.equals("error", true) ->
                    // parseAssembly turns an error status into the exception.
                    return RemoteResponseParser.parse(
                        WireFormat.ASSEMBLYAI_ASYNC, pollBody,
                        RemoteProviders.baseCode(language),
                    )
                System.currentTimeMillis() >= deadline ->
                    throw AsrUnavailableException(
                        "remote ASR (AssemblyAI): timed out waiting for job $jobId (status: $status)",
                    )
                else -> Thread.sleep(cfg.pollIntervalMs.coerceIn(0, 10_000))
            }
        }
    }

    private fun executeOrThrow(cfg: RemoteAsrConfig, request: RemoteHttpRequest): String {
        val (code, body) = execute(cfg, request)
        if (code !in 200..299) {
            val who = cfg.resolvedPreset()?.displayName ?: cfg.providerId
            throw AsrUnavailableException(
                "remote ASR ($who) failed: HTTP $code ${body.take(200).trim()}",
            )
        }
        return body
    }

    private fun execute(cfg: RemoteAsrConfig, request: RemoteHttpRequest): Pair<Int, String> {
        val connection = (URI.create(request.url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = request.method
            connectTimeout = cfg.timeoutMs
            readTimeout = cfg.timeoutMs
            doOutput = request.method != "GET"
            for ((name, value) in request.headers) {
                setRequestProperty(name, value)
            }
            request.contentType?.let { setRequestProperty("Content-Type", it) }
            if (getRequestProperty("Accept") == null) {
                setRequestProperty("Accept", "application/json")
            }
        }
        try {
            if (request.body.isNotEmpty()) {
                connection.outputStream.use { it.write(request.body) }
            }
            val code = connection.responseCode
            // Branch on the status first: reading inputStream on an error
            // status throws IOException on desktop JDKs (and FileNotFound
            // on some Android stacks) instead of handing us the error body.
            val stream = if (code in 200..299) {
                try {
                    connection.inputStream
                } catch (e: Exception) {
                    connection.errorStream
                }
            } else {
                connection.errorStream
            }
            val responseBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to responseBody
        } catch (e: AsrUnavailableException) {
            throw e
        } catch (e: Exception) {
            val who = cfg.resolvedPreset()?.displayName ?: cfg.providerId
            throw AsrUnavailableException("remote ASR ($who) network error: ${e.message}")
        } finally {
            connection.disconnect()
        }
    }
}

/** Minimal PCM16 mono WAV writer (44-byte RIFF header). */
object WavEncoder {
    fun encodePcm16Mono(samples: ShortArray, sampleRateHz: Int): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        fun u32(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
        }
        fun u16(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        }
        out.write("RIFF".toByteArray()); u32(36 + dataBytes); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); u32(16); u16(1); u16(1)
        u32(sampleRateHz); u32(sampleRateHz * 2); u16(2); u16(16)
        out.write("data".toByteArray()); u32(dataBytes)
        for (s in samples) u16(s.toInt() and 0xFFFF)
        return out.toByteArray()
    }
}

/** Tiny JSON string-field extractor (no extra dependency); null when absent. */
object JsonText {
    fun extractString(json: String, field: String): String? {
        val key = "\"$field\""
        val keyIndex = json.indexOf(key)
        if (keyIndex < 0) return null
        var i = json.indexOf(':', keyIndex + key.length)
        if (i < 0) return null
        i++
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != '"') return null
        i++
        val sb = StringBuilder()
        while (i < json.length) {
            val c = json[i]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i + 1 >= json.length) return null
                    when (val esc = json[i + 1]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> {
                            if (i + 5 >= json.length) return null
                            val hex = json.substring(i + 2, i + 6).toIntOrNull(16) ?: return null
                            sb.append(hex.toChar())
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                    i += 2
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return null
    }
}
