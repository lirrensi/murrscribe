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
import java.util.UUID

/**
 * User-configured remote ASR endpoint (OpenAI-compatible
 * `POST /audio/transcriptions`, which is also what Groq/Deepgram-style
 * hosted Whisper APIs accept): the buffered utterance is uploaded as a
 * WAV file with `model`/`language`/`response_format=json` form fields and
 * the returned `text` becomes the transcript.
 *
 * Configuration is the user's choice — endpoint URL, API key, model name,
 * language, timeout — set at construction or overridden per-load via
 * `LoadRequest.extras` (`endpoint`, `apiKey`, `model`, `language`,
 * `timeoutMs`). Nothing is sent anywhere until a session finishes, and
 * only to the endpoint the user configured.
 */
data class RemoteAsrConfig(
    val endpointUrl: String? = null,
    val apiKey: String? = null,
    val model: String = "whisper-1",
    val language: String? = null,
    val timeoutMs: Int = 120_000,
)

class RemoteAsrEngine(
    initialConfig: RemoteAsrConfig = RemoteAsrConfig(),
    private val endpointProvider: () -> String? = { null },
) : AsrEngine {
    override val id: String = "remote"
    override val displayName: String = "Remote service (user endpoint)"

    @Volatile
    private var config: RemoteAsrConfig = initialConfig

    override val isAvailable: Boolean
        get() = config.endpointUrl != null || endpointProvider() != null

    override fun supportsLanguage(language: String): Boolean = true

    override suspend fun load(request: LoadRequest) {
        val ex = request.extras
        val endpointFromPath = request.modelPath.takeIf {
            it.startsWith("http://") || it.startsWith("https://")
        }
        config = config.copy(
            endpointUrl = ex["endpoint"] ?: endpointFromPath ?: config.endpointUrl,
            apiKey = ex["apiKey"] ?: config.apiKey,
            model = ex["model"] ?: config.model,
            language = request.language ?: ex["language"] ?: config.language,
            timeoutMs = ex["timeoutMs"]?.toIntOrNull() ?: config.timeoutMs,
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
                val endpoint = config.endpointUrl ?: endpointProvider()
                    ?: throw AsrUnavailableException("remote engine: no endpoint configured")
                val total = chunks.sumOf { it.size }
                val pcm = ShortArray(total)
                var off = 0
                for (c in chunks) {
                    c.copyInto(pcm, off)
                    off += c.size
                }
                chunks.clear()
                val wav = WavEncoder.encodePcm16Mono(pcm, 16_000)
                val lang = language ?: config.language
                val body = withContext(Dispatchers.IO) {
                    postMultipart(endpoint, wav, lang)
                }
                val text = JsonText.extractString(body, "text")
                    ?: throw AsrUnavailableException("remote ASR: response has no 'text' field")
                val detected = JsonText.extractString(body, "language") ?: lang
                return Transcript(text = text.trim(), language = detected, rawText = text.trim())
            }

            override fun cancel() {
                cancelled = true
                chunks.clear()
            }
        }
    }

    override fun close() = Unit

    private fun postMultipart(endpoint: String, wav: ByteArray, language: String?): String {
        val boundary = "murrscribe-" + UUID.randomUUID().toString()
        val connection = (java.net.URI.create(endpoint).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = config.timeoutMs
            readTimeout = config.timeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            config.apiKey?.takeIf { it.isNotBlank() }?.let {
                setRequestProperty("Authorization", "Bearer $it")
            }
            setRequestProperty("Accept", "application/json")
        }
        connection.outputStream.use { out ->
            fun field(name: String, value: String) {
                out.write("--$boundary\r\n".toByteArray())
                out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray())
                out.write(value.toByteArray())
                out.write("\r\n".toByteArray())
            }
            field("model", config.model)
            language?.let { field("language", it) }
            field("response_format", "json")
            out.write("--$boundary\r\n".toByteArray())
            out.write(
                "Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n".toByteArray(),
            )
            out.write("Content-Type: audio/wav\r\n\r\n".toByteArray())
            out.write(wav)
            out.write("\r\n--$boundary--\r\n".toByteArray())
        }
        val code = connection.responseCode
        val stream = try {
            connection.inputStream
        } catch (e: FileNotFoundException) {
            connection.errorStream
        }
        val responseBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            throw AsrUnavailableException(
                "remote ASR failed: HTTP $code ${responseBody.take(200).trim()}",
            )
        }
        return responseBody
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
                        'f' -> sb.append('')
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
