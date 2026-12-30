package com.murrscribe.engine.remote

import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.Transcript
import com.murrscribe.core.Word
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID

/** Raw PCM16 little-endian bytes (Google's LINEAR16 body, multipart-free). */
object Pcm16Encoder {
    fun encodeLittleEndian(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt() and 0xFFFF
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = (v shr 8).toByte()
        }
        return out
    }
}

/**
 * One fully-built HTTP request, as pure data. Building is separated from
 * sending on purpose: the exact method/URL/headers/body for every provider
 * can be asserted in JVM tests and previewed in Settings — with a fake key
 * or no key at all — without any network call ("test the syntax, not the
 * account"). [bodyDescription] summarises the body for humans/logs and
 * never contains audio bytes or the API key.
 */
data class RemoteHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray,
    val contentType: String?,
    val bodyDescription: String,
) {
    /** Redacted one-request summary: key values and `?key=` are masked. */
    fun describe(): String {
        val sb = StringBuilder()
        sb.append("$method ${redactUrl(url)}\n")
        for ((name, value) in headers) {
            sb.append("Header: $name: ${redactHeaderValue(name, value)}\n")
        }
        if (contentType != null) sb.append("Content-Type: $contentType\n")
        sb.append("Body: $bodyDescription")
        return sb.toString()
    }

    private fun redactHeaderValue(name: String, value: String): String {
        val authLike = name.equals("Authorization", true) ||
            name.contains("key", true) || name.equals("xi-api-key", true)
        if (!authLike) return value
        val scheme = value.substringBefore(' ', "")
        val masked = "••••"
        return if (scheme.isNotEmpty() && scheme.none { it.isLetterOrDigit() && it.code > 127 } &&
            value.length > scheme.length && value[scheme.length] == ' '
        ) {
            "$scheme $masked"
        } else {
            masked
        }
    }

    private fun redactUrl(u: String): String {
        // Mask ?key=... / &key=... values (older Google-style URLs).
        val sb = StringBuilder(u)
        var idx = 0
        while (true) {
            val hit = sb.indexOf("key=", idx)
            if (hit < 0) break
            val start = hit + 4
            var end = start
            while (end < sb.length && sb[end] != '&') end++
            if (end > start) {
                sb.replace(start, end, "••••")
                idx = start + 4
            } else {
                idx = start
            }
        }
        return sb.toString()
    }

    // ByteArray in a data class: keep equals/hashCode by reference (default
    // for arrays would differ anyway); requests are compared field-wise in
    // tests, never as whole values.
    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

/**
 * Builds the request(s) for a provider from buffered PCM. Pure: no I/O,
 * no clock, no network — the boundary is the only random-looking part and
 * nothing depends on its exact value.
 */
object RemoteRequestBuilder {

    /**
     * The first (usually only) request. For AssemblyAI this is step 1,
     * the audio upload; steps 2–3 follow via [buildAssemblyCreate] /
     * [buildAssemblyPoll].
     */
    fun build(config: RemoteAsrConfig, pcm: ShortArray, language: String?): RemoteHttpRequest {
        val endpoint = config.resolvedEndpointUrl()
            ?: throw AsrUnavailableException("remote ASR: no endpoint configured")
        val lang = language?.takeIf { it.isNotBlank() } ?: config.language
        return when (config.effectiveWire()) {
            WireFormat.OPENAI_MULTIPART -> openAiMultipart(config, endpoint, pcm, lang)
            WireFormat.ELEVENLABS_MULTIPART -> elevenLabsMultipart(config, endpoint, pcm, lang)
            WireFormat.DEEPGRAM_RAW -> deepgramRaw(config, endpoint, pcm, lang)
            WireFormat.AZURE_RAW -> azureRaw(config, endpoint, pcm, lang)
            WireFormat.GOOGLE_JSON -> googleJson(config, endpoint, pcm, lang)
            WireFormat.HUGGINGFACE_RAW -> huggingFaceRaw(config, endpoint, pcm)
            WireFormat.ASSEMBLYAI_ASYNC -> assemblyUpload(config, endpoint.trimEnd('/'), pcm)
        }
    }

    /** AssemblyAI step 2: create the transcript job for an uploaded file. */
    fun buildAssemblyCreate(
        config: RemoteAsrConfig,
        uploadUrl: String,
        language: String?,
    ): RemoteHttpRequest {
        val base = (config.resolvedEndpointUrl()
            ?: throw AsrUnavailableException("remote ASR: no endpoint configured")).trimEnd('/')
        val lang = language?.takeIf { it.isNotBlank() } ?: config.language
        val fields = mutableListOf("\"audio_url\":${MiniJson.quote(uploadUrl)}")
        RemoteProviders.baseCode(lang)?.let { fields += "\"language_code\":${MiniJson.quote(it)}" }
        config.effectiveModel().takeIf { it.isNotBlank() }?.let {
            fields += "\"speech_model\":${MiniJson.quote(it)}"
        }
        val body = ("{" + fields.joinToString(",") + "}").toByteArray(Charsets.UTF_8)
        return RemoteHttpRequest(
            method = "POST",
            url = "$base/transcript",
            headers = authHeaders(config) + ("Content-Type" to "application/json"),
            body = body,
            contentType = "application/json",
            bodyDescription = "application/json: {${fields.joinToString(", ")}} (${body.size} bytes; upload_url value elided in preview)",
        )
    }

    /** AssemblyAI step 3: poll one job. */
    fun buildAssemblyPoll(config: RemoteAsrConfig, transcriptId: String): RemoteHttpRequest {
        val base = (config.resolvedEndpointUrl()
            ?: throw AsrUnavailableException("remote ASR: no endpoint configured")).trimEnd('/')
        return RemoteHttpRequest(
            method = "GET",
            url = "$base/transcript/$transcriptId",
            headers = authHeaders(config),
            body = ByteArray(0),
            contentType = null,
            bodyDescription = "empty (poll)",
        )
    }

    /**
     * Human-readable, key-redacted preview of everything one dictation
     * would send — for the Settings "Preview request" action and tests.
     * Uses a 0.1 s silent-ish sample when [pcm] is null; sends nothing.
     */
    fun preview(config: RemoteAsrConfig, language: String?, pcm: ShortArray? = null): String {
        val sample = pcm ?: shortArrayOf(0, 1000, -1000, 2000, 0, 0, 0, 0)
        val preset = config.resolvedPreset()
        val sb = StringBuilder()
        sb.append("Provider: ${preset?.displayName ?: config.providerId}")
        sb.append(" · wire shape: ${config.effectiveWire()}")
        sb.append(" · model: ${config.effectiveModel().ifBlank { "(provider default — none)" }}\n")
        if (config.apiKey.isNullOrBlank() && preset?.requiresApiKey == true) {
            sb.append("API key: (no API key set — the live request would be rejected; syntax below is still exact)\n")
        }
        val first = build(config, sample, language)
        sb.append(first.describe()).append('\n')
        if (config.effectiveWire() == WireFormat.ASSEMBLYAI_ASYNC) {
            sb.append("Then, once the upload returns an upload_url:\n")
            sb.append(buildAssemblyCreate(config, "<upload_url-from-step-1>", language).describe()).append('\n')
            sb.append("Then poll until status=completed:\n")
            sb.append(buildAssemblyPoll(config, "<transcript-id>").describe())
        }
        return sb.toString().trimEnd()
    }

    // --- per-wire builders --------------------------------------------------

    private fun openAiMultipart(
        config: RemoteAsrConfig,
        endpoint: String,
        pcm: ShortArray,
        language: String?,
    ): RemoteHttpRequest {
        val wav = WavEncoder.encodePcm16Mono(pcm, 16_000)
        val boundary = "murrscribe-" + UUID.randomUUID()
        val model = config.effectiveModel()
        val base = RemoteProviders.baseCode(language)
        val fields = mutableListOf<Pair<String, String>>()
        // gpt-transcribe takes languages[] and rejects the singular field;
        // whisper-1 and every OpenAI-compatible clone take language.
        if (model == "gpt-transcribe") {
            base?.let { fields += "languages[]" to it }
        } else {
            base?.let { fields += "language" to it }
        }
        val body = multipart(
            boundary = boundary,
            textFields = listOf("model" to model, "response_format" to "json") + fields,
            fileField = "file" to ("audio.wav" to wav),
        )
        return RemoteHttpRequest(
            method = "POST",
            url = endpoint,
            headers = authHeaders(config),
            body = body,
            contentType = "multipart/form-data; boundary=$boundary",
            bodyDescription = "multipart/form-data (${body.size} bytes): " +
                "file=audio.wav (WAV, ${wav.size} bytes), model=$model, response_format=json" +
                fields.joinToString("") { ", ${it.first}=${it.second}" },
        )
    }

    private fun elevenLabsMultipart(
        config: RemoteAsrConfig,
        endpoint: String,
        pcm: ShortArray,
        language: String?,
    ): RemoteHttpRequest {
        val wav = WavEncoder.encodePcm16Mono(pcm, 16_000)
        val boundary = "murrscribe-" + UUID.randomUUID()
        val model = config.effectiveModel()
        val base = RemoteProviders.baseCode(language)
        val textFields = listOfNotNull(
            "model_id" to model,
            base?.let { "language_code" to it },
        )
        val body = multipart(
            boundary = boundary,
            textFields = textFields,
            fileField = "file" to ("audio.wav" to wav),
        )
        return RemoteHttpRequest(
            method = "POST",
            url = endpoint,
            headers = authHeaders(config),
            body = body,
            contentType = "multipart/form-data; boundary=$boundary",
            bodyDescription = "multipart/form-data (${body.size} bytes): " +
                "file=audio.wav (WAV, ${wav.size} bytes), model_id=$model" +
                base?.let { ", language_code=$it" }.orEmpty(),
        )
    }

    private fun deepgramRaw(
        config: RemoteAsrConfig,
        endpoint: String,
        pcm: ShortArray,
        language: String?,
    ): RemoteHttpRequest {
        val wav = WavEncoder.encodePcm16Mono(pcm, 16_000)
        val query = mutableListOf<String>()
        config.effectiveModel().takeIf { it.isNotBlank() }?.let {
            query += "model=${urlEncodeQueryValue(it)}"
        }
        RemoteProviders.baseCode(language)?.let { query += "language=${urlEncodeQueryValue(it)}" }
        query += "smart_format=true"
        val url = appendQuery(endpoint, query.joinToString("&"))
        return RemoteHttpRequest(
            method = "POST",
            url = url,
            headers = authHeaders(config) + ("Content-Type" to "audio/wav"),
            body = wav,
            contentType = "audio/wav",
            bodyDescription = "raw WAV bytes (${wav.size} bytes, RIFF); options in query string",
        )
    }

    private fun azureRaw(
        config: RemoteAsrConfig,
        endpoint: String,
        pcm: ShortArray,
        language: String?,
    ): RemoteHttpRequest {
        val wav = WavEncoder.encodePcm16Mono(pcm, 16_000)
        val locale = RemoteProviders.localeCode(language ?: config.language)
        val url = appendQuery(endpoint, "language=$locale&format=json")
        // Azure wants the audio format declared, samplerate pinned to ours.
        val contentType = "audio/wav; codecs=audio/pcm; samplerate=16000"
        return RemoteHttpRequest(
            method = "POST",
            url = url,
            headers = authHeaders(config) + ("Content-Type" to contentType) + ("Accept" to "application/json"),
            body = wav,
            contentType = contentType,
            bodyDescription = "raw WAV bytes (${wav.size} bytes, RIFF, 16 kHz mono PCM16)",
        )
    }

    private fun googleJson(
        config: RemoteAsrConfig,
        endpoint: String,
        pcm: ShortArray,
        language: String?,
    ): RemoteHttpRequest {
        val rawPcm = Pcm16Encoder.encodeLittleEndian(pcm)
        val b64 = Base64.getEncoder().encodeToString(rawPcm)
        val locale = RemoteProviders.localeCode(language ?: config.language)
        val model = config.effectiveModel()
        val configFields = mutableListOf(
            "\"encoding\":\"LINEAR16\"",
            "\"sampleRateHertz\":16000",
            "\"audioChannelCount\":1",
            "\"languageCode\":${MiniJson.quote(locale)}",
            "\"enableAutomaticPunctuation\":true",
        )
        if (model.isNotBlank()) configFields += "\"model\":${MiniJson.quote(model)}"
        val bodyText = "{\"config\":{${configFields.joinToString(",")}}," +
            "\"audio\":{\"content\":${MiniJson.quote(b64)}}}"
        val body = bodyText.toByteArray(Charsets.UTF_8)
        return RemoteHttpRequest(
            method = "POST",
            url = endpoint,
            headers = authHeaders(config) + ("Content-Type" to "application/json"),
            body = body,
            contentType = "application/json",
            bodyDescription = "application/json (${body.size} bytes): config{encoding=LINEAR16, " +
                "sampleRateHertz=16000, languageCode=$locale, model=${model.ifBlank { "(none)" }}}, " +
                "audio.content=<base64 raw PCM, ${rawPcm.size} bytes>",
        )
    }

    private fun huggingFaceRaw(
        config: RemoteAsrConfig,
        endpoint: String,
        pcm: ShortArray,
    ): RemoteHttpRequest {
        val wav = WavEncoder.encodePcm16Mono(pcm, 16_000)
        return RemoteHttpRequest(
            method = "POST",
            url = endpoint,
            headers = authHeaders(config) + ("Content-Type" to "audio/wav"),
            body = wav,
            contentType = "audio/wav",
            bodyDescription = "raw WAV bytes (${wav.size} bytes, RIFF); model is the URL path (${config.effectiveModel()})",
        )
    }

    private fun assemblyUpload(
        config: RemoteAsrConfig,
        base: String,
        pcm: ShortArray,
    ): RemoteHttpRequest {
        val wav = WavEncoder.encodePcm16Mono(pcm, 16_000)
        return RemoteHttpRequest(
            method = "POST",
            url = "$base/upload",
            headers = authHeaders(config) + ("Content-Type" to "audio/wav"),
            body = wav,
            contentType = "audio/wav",
            bodyDescription = "raw WAV bytes (${wav.size} bytes, RIFF) — step 1 of 3, returns upload_url",
        )
    }

    // --- helpers ------------------------------------------------------------

    internal fun authHeaders(config: RemoteAsrConfig): Map<String, String> {
        val key = config.apiKey?.trim().orEmpty()
        if (key.isEmpty()) return emptyMap()
        return when (config.resolvedPreset()?.authStyle ?: AuthStyle.BEARER) {
            AuthStyle.BEARER, AuthStyle.OPTIONAL_BEARER ->
                mapOf("Authorization" to "Bearer $key")
            AuthStyle.TOKEN ->
                mapOf("Authorization" to "Token $key")
            AuthStyle.XI_API_KEY ->
                mapOf("xi-api-key" to key)
            AuthStyle.OCP_APIM_SUBSCRIPTION_KEY ->
                mapOf("Ocp-Apim-Subscription-Key" to key)
            AuthStyle.X_GOOG_API_KEY ->
                mapOf("X-Goog-Api-Key" to key)
            AuthStyle.BARE ->
                mapOf("Authorization" to key)
        }
    }

    private fun appendQuery(url: String, query: String): String =
        if (query.isEmpty()) url else url + if ('?' in url) "&$query" else "?$query"

    private fun urlEncodeQueryValue(v: String): String =
        java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")

    private fun multipart(
        boundary: String,
        textFields: List<Pair<String, String>>,
        fileField: Pair<String, Pair<String, ByteArray>>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun text(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
        for ((name, value) in textFields) {
            text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
        }
        val (fieldName, fileAndBytes) = fileField
        val (filename, bytes) = fileAndBytes
        text("--$boundary\r\nContent-Disposition: form-data; name=\"$fieldName\"; filename=\"$filename\"\r\n")
        text("Content-Type: audio/wav\r\n\r\n")
        out.write(bytes)
        text("\r\n--$boundary--\r\n")
        return out.toByteArray()
    }
}

/**
 * Turns one provider JSON body into the app-owned [Transcript]. Pure and
 * unit-tested against canned responses shaped like the real docs — word
 * timings are kept when the provider sends them (Deepgram `words`,
 * OpenAI `verbose_json` `words`).
 */
object RemoteResponseParser {

    fun parse(
        wire: WireFormat,
        body: String,
        fallbackLanguage: String?,
    ): Transcript {
        val root = try {
            MiniJson.parse(body).asObject()
        } catch (e: Exception) {
            null
        }
        if (root == null) {
            // Last resort for flat providers: the legacy field extractor.
            val text = JsonText.extractString(body, "text")
                ?: throw AsrUnavailableException(
                    "remote ASR: unparsable response (${body.take(160).trim()})",
                )
            return Transcript(
                text = text.trim(),
                language = JsonText.extractString(body, "language") ?: fallbackLanguage,
                rawText = text.trim(),
            )
        }
        return when (wire) {
            WireFormat.AZURE_RAW -> parseAzure(root, fallbackLanguage)
            WireFormat.GOOGLE_JSON -> parseGoogle(root, fallbackLanguage)
            WireFormat.DEEPGRAM_RAW -> parseDeepgram(root, fallbackLanguage)
            WireFormat.ASSEMBLYAI_ASYNC -> parseAssembly(root, fallbackLanguage)
            WireFormat.ELEVENLABS_MULTIPART -> Transcript(
                text = requireText(root.str("text"), body),
                language = root.str("language_code") ?: fallbackLanguage,
            )
            WireFormat.OPENAI_MULTIPART, WireFormat.HUGGINGFACE_RAW -> Transcript(
                text = requireText(root.str("text"), body),
                language = root.str("language")
                    ?: root.list("languages")?.firstOrNull().asObject()?.str("code")
                    ?: fallbackLanguage,
                words = openAiWords(root),
            )
        }
    }

    private fun parseAzure(root: Map<String, Any?>, fallback: String?): Transcript {
        val status = root.str("RecognitionStatus").orEmpty()
        val best = root.list("NBest")?.firstOrNull().asObject()
        val text = root.str("DisplayText") ?: best?.str("Display") ?: best?.str("ITN") ?: best?.str("Lexical")
        if (status.isNotBlank() && !status.equals("Success", true) && text.isNullOrBlank()) {
            throw AsrUnavailableException("remote ASR (Azure): recognition status $status")
        }
        return Transcript(text = text.orEmpty().trim(), language = fallback)
    }

    private fun parseGoogle(root: Map<String, Any?>, fallback: String?): Transcript {
        val results = root.list("results").orEmpty()
        val parts = results.mapNotNull { r ->
            r.asObject()?.list("alternatives")?.firstOrNull().asObject()?.str("transcript")
                ?.trim()?.takeIf { it.isNotEmpty() }
        }
        val lang = results.firstOrNull().asObject()?.str("languageCode") ?: fallback
        return Transcript(text = parts.joinToString(" ").trim(), language = lang)
    }

    private fun parseDeepgram(root: Map<String, Any?>, fallback: String?): Transcript {
        val channel = root.obj("results")?.list("channels")?.firstOrNull().asObject()
        val alt = channel?.list("alternatives")?.firstOrNull().asObject()
        val text = alt?.str("transcript")?.trim().orEmpty()
        val lang = channel?.str("detected_language") ?: fallback
        val words = alt?.list("words").orEmpty().mapNotNull { w ->
            val word = w.asObject() ?: return@mapNotNull null
            val label = word.str("punctuated_word") ?: word.str("word") ?: return@mapNotNull null
            Word(
                text = label,
                startMs = word.num("start")?.let { (it * 1000).toLong() },
                endMs = word.num("end")?.let { (it * 1000).toLong() },
            )
        }
        return Transcript(text = text, language = lang, words = words)
    }

    private fun parseAssembly(root: Map<String, Any?>, fallback: String?): Transcript {
        val status = root.str("status").orEmpty()
        if (status.equals("error", true)) {
            throw AsrUnavailableException("remote ASR (AssemblyAI): ${root.str("error") ?: "transcription failed"}")
        }
        return Transcript(
            text = root.str("text").orEmpty().trim(),
            language = root.str("language_code") ?: fallback,
        )
    }

    private fun openAiWords(root: Map<String, Any?>): List<Word> =
        root.list("words").orEmpty().mapNotNull { w ->
            val word = w.asObject() ?: return@mapNotNull null
            val label = word.str("word")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Word(
                text = label,
                startMs = word.num("start")?.let { (it * 1000).toLong() },
                endMs = word.num("end")?.let { (it * 1000).toLong() },
            )
        }

    private fun requireText(text: String?, body: String): String {
        val t = text?.trim().orEmpty()
        if (t.isEmpty() && !body.contains("\"text\"")) {
            throw AsrUnavailableException(
                "remote ASR: response has no 'text' field (${body.take(160).trim()})",
            )
        }
        return t
    }
}
