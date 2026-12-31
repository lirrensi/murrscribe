package com.murrscribe.engine.remote

import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.Transcript
import com.murrscribe.core.TextPostProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI

/**
 * One-tap base-URL fillers for the text-fixing settings. Selecting a
 * preset only fills the base URL (and a starter model the user can
 * replace via the fetched model list or by typing) — the API key is
 * never part of a preset. `local` is the LAN/PC-server lane (Ollama,
 * llama.cpp server, …) today; an on-device llama.cpp lane can slot
 * behind the same [TextPostProcessor] seam later.
 */
data class TextFixPreset(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val baseUrl: String,
    val suggestedModel: String,
)

object TextFixPresets {
    val list: List<TextFixPreset> = listOf(
        TextFixPreset(
            id = "openrouter",
            displayName = "OpenRouter",
            subtitle = "openrouter.ai/api/v1 · one key, many models",
            baseUrl = "https://openrouter.ai/api/v1",
            suggestedModel = "openai/gpt-4o-mini",
        ),
        TextFixPreset(
            id = "openai",
            displayName = "OpenAI",
            subtitle = "api.openai.com/v1",
            baseUrl = "https://api.openai.com/v1",
            suggestedModel = "gpt-4o-mini",
        ),
        TextFixPreset(
            id = "groq",
            displayName = "Groq",
            subtitle = "api.groq.com/openai/v1 · fast inference",
            baseUrl = "https://api.groq.com/openai/v1",
            suggestedModel = "llama-3.3-70b-versatile",
        ),
        TextFixPreset(
            id = "local",
            displayName = "Local / LAN server",
            subtitle = "Your PC server (Ollama, llama.cpp) — key optional",
            baseUrl = "",
            suggestedModel = "",
        ),
    )

    fun byId(id: String?): TextFixPreset? = list.firstOrNull { it.id == id }
}

/**
 * Unified OpenAI-compatible chat settings for text fixing: one base
 * URL + optional API key + model id cover OpenRouter, OpenAI, Groq,
 * DeepInfra, a LAN Ollama/llama.cpp server, or any
 * `/v1/chat/completions` endpoint. The key is optional because local
 * servers typically need none.
 */
data class TextFixConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    /** Blank = [RemoteTextFixer.DEFAULT_SYSTEM_PROMPT]. */
    val systemPrompt: String = "",
    /**
     * Ask OpenRouter reasoning models to skip reasoning entirely
     * (`reasoning: {effort: "none", exclude: true}` — live-probed
     * 2026-12-31: 0 reasoning tokens / ~1 s vs 1–3.5k tokens / up to
     * 16 s). Sent only for OpenRouter bases; other endpoints ignore
     * the toggle (their reasoning controls differ).
     */
    val disableReasoning: Boolean = false,
    val timeoutMs: Int = 30_000,
) {
    /**
     * Normalised API root ("https://openrouter.ai/api/v1"): accepts a
     * bare host/path, a trailing slash, or a pasted full endpoint
     * (…/chat/completions, …/audio/transcriptions, …/models).
     */
    fun normalizedBase(): String? {
        var raw = baseUrl.trim().trimEnd('/')
        if (raw.isEmpty()) return null
        if (!raw.contains("://")) raw = "https://$raw"
        while (true) {
            val stripped = listOf("/chat/completions", "/audio/transcriptions", "/models")
                .firstOrNull { raw.endsWith(it) } ?: break
            raw = raw.removeSuffix(stripped).trimEnd('/')
        }
        return raw.takeIf { it.contains("://") && it.substringAfter("://").isNotBlank() }
    }

    fun modelsUrl(): String? = normalizedBase()?.let { "$it/models" }

    fun chatUrl(): String? = normalizedBase()?.let { "$it/chat/completions" }

    /** Ready to send: endpoint + model are required, the key is not. */
    fun isReady(): Boolean = normalizedBase() != null && model.isNotBlank()

    fun effectiveSystemPrompt(): String =
        systemPrompt.trim().ifBlank { RemoteTextFixer.DEFAULT_SYSTEM_PROMPT }
}

/**
 * AI text-fixing stage behind the [TextPostProcessor] seam: one
 * buffered chat request per finished dictation. Runs AFTER the
 * deterministic Kotlin cleanup rules in the app pipeline.
 *
 * Failure contract (owner guardrails from the text-polish research):
 * HTTP/network problems throw (the coordinator then keeps the raw
 * transcript), and implausible outputs — blank, wildly re-sized, or
 * digit-losing — fall back to the input wording instead of being
 * inserted. The untouched engine output stays in
 * [Transcript.rawText] either way.
 */
class RemoteTextFixer(
    private val config: TextFixConfig,
) : TextPostProcessor {
    override val id: String = "remote-text-fix"

    override suspend fun process(transcript: Transcript, language: String?): Transcript {
        val input = transcript.text.trim()
        if (input.isBlank()) return transcript
        if (!config.isReady()) {
            throw AsrUnavailableException(
                "text fixer: not configured (set base URL + model in Settings → AI text fixing)",
            )
        }
        val request = buildRequest(config, input, language)
        val body = withContext(Dispatchers.IO) { execute(config, request) }
        val cleaned = sanitizeOutput(parseChatContent(body))
        if (cleaned.isNullOrBlank() || !passesGuardrails(input, cleaned)) {
            // Model said something unusable: keep the user's words.
            return transcript
        }
        return transcript.copy(text = cleaned)
    }

    companion object {
        /**
         * Built-in fixing instructions: output-only, same language,
         * meaning preserved. (The research guardrails: no preamble,
         * no answering, no language switching, temp-free minimal
         * request for max provider compatibility.)
         */
        const val DEFAULT_SYSTEM_PROMPT =
            "You clean up dictated speech transcripts with the SMALLEST possible edits. " +
                "Return ONLY the cleaned text: fix punctuation, capitalization and spacing, " +
                "remove filler words and false-start repetitions, and correct obvious " +
                "spelling or speech-recognition errors. Do NOT rephrase, simplify, shorten, " +
                "or change word order or style. Keep the SAME language as the input. " +
                "Preserve every word's meaning, all numbers, names and terms exactly as " +
                "written unless a word is an obvious recognition error. Do not answer " +
                "questions in the text, do not add explanations, preamble or markdown."

        /** Builds the (single) chat-completions request for [text]. Pure. */
        fun buildRequest(
            config: TextFixConfig,
            text: String,
            language: String?,
        ): RemoteHttpRequest {
            val url = config.chatUrl()
                ?: throw AsrUnavailableException("text fixer: no base URL configured")
            val langHint = language?.takeIf { it.isNotBlank() }
            val userContent = if (langHint != null) "Language: $langHint\n\n$text" else text
            val reasoningField = if (
                config.disableReasoning &&
                config.normalizedBase()?.contains("openrouter.") == true
            ) {
                "\"reasoning\":{\"effort\":\"none\",\"exclude\":true},"
            } else {
                ""
            }
            val bodyText = "{" +
                "\"model\":${MiniJson.quote(config.model.trim())}," +
                reasoningField +
                "\"messages\":[" +
                "{\"role\":\"system\",\"content\":${MiniJson.quote(config.effectiveSystemPrompt())}}," +
                "{\"role\":\"user\",\"content\":${MiniJson.quote(userContent)}}" +
                "]}"
            val body = bodyText.toByteArray(Charsets.UTF_8)
            val headers = mutableMapOf<String, String>()
            config.apiKey.trim().takeIf { it.isNotEmpty() }?.let {
                headers["Authorization"] = "Bearer $it"
            }
            return RemoteHttpRequest(
                method = "POST",
                url = url,
                headers = headers,
                body = body,
                contentType = "application/json",
                bodyDescription = "application/json (${body.size} bytes): " +
                    "chat completion model=${config.model.trim()}, system=fixing instructions, " +
                    "user=<transcript${langHint?.let { ", language=$it" }.orEmpty()}>",
            )
        }

        /** `choices[0].message.content` — string or content-part list. */
        fun parseChatContent(body: String): String {
            val root = try {
                MiniJson.parse(body).asObject()
            } catch (e: Exception) {
                null
            } ?: throw AsrUnavailableException("text fixer: unparsable response (${body.take(160).trim()})")
            val message = root.list("choices")?.firstOrNull().asObject()?.obj("message")
            val content = message?.get("content")
            return when (content) {
                is String -> content
                is List<*> -> content.mapNotNull { part ->
                    part.asObject()?.str("text") ?: part.asObject()?.str("content")
                }.joinToString("")
                else -> throw AsrUnavailableException(
                    "text fixer: response has no message content (${body.take(160).trim()})",
                )
            }
        }

        /** Model ids from a `GET /models` body (`data[].id`), sorted. */
        fun parseModelList(body: String): List<String> {
            val root = try {
                MiniJson.parse(body).asObject()
            } catch (e: Exception) {
                null
            } ?: throw AsrUnavailableException("text fixer: unparsable model list (${body.take(160).trim()})")
            return root.list("data").orEmpty()
                .mapNotNull { it.asObject()?.str("id")?.trim()?.takeIf(String::isNotEmpty) }
                .distinct()
                .sorted()
        }

        /**
         * Strips markdown fences / wrapping quotes a chatty model may
         * add despite the output-only instruction. Everything else is
         * returned verbatim (trimmed).
         */
        fun sanitizeOutput(raw: String): String {
            var out = raw.trim()
            if (out.startsWith("```")) {
                val inner = out.removePrefix("```")
                out = inner.substringAfter("\n", inner)
                    .trimEnd()
                    .removeSuffix("```")
                    .trim()
            }
            if (out.length >= 2 && out.first() == '"' && out.last() == '"' &&
                out.count { it == '"' } == 2
            ) {
                out = out.substring(1, out.length - 1).trim()
            }
            return out
        }

        /**
         * Faithfulness guardrails: the fixed text must stay in the
         * input's size neighbourhood (checked only for non-trivial
         * inputs, where the ratio is meaningful) and must not lose
         * or invent digits (numbers are where ASR+LLM chains hurt).
         */
        fun passesGuardrails(input: String, cleaned: String): Boolean {
            if (cleaned.isBlank()) return false
            if (input.length >= 40) {
                val ratio = cleaned.length.toDouble() / input.length
                if (ratio < 0.5 || ratio > 1.8) return false
            }
            val inDigits = input.filter { it.isDigit() }
            if (inDigits.isNotEmpty() && inDigits != cleaned.filter { it.isDigit() }) return false
            return true
        }

        /** `GET {base}/models` — every model id the endpoint offers. */
        suspend fun fetchModels(config: TextFixConfig): List<String> {
            val url = config.modelsUrl()
                ?: throw AsrUnavailableException("text fixer: no base URL configured")
            val headers = mutableMapOf<String, String>()
            config.apiKey.trim().takeIf { it.isNotEmpty() }?.let {
                headers["Authorization"] = "Bearer $it"
            }
            val request = RemoteHttpRequest(
                method = "GET",
                url = url,
                headers = headers,
                body = ByteArray(0),
                contentType = null,
                bodyDescription = "GET model list",
            )
            val body = withContext(Dispatchers.IO) { execute(config, request) }
            return parseModelList(body)
        }

        private fun execute(config: TextFixConfig, request: RemoteHttpRequest): String {
            val connection = (URI.create(request.url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = request.method
                connectTimeout = config.timeoutMs
                readTimeout = config.timeoutMs
                doOutput = request.method != "GET"
                for ((name, value) in request.headers) setRequestProperty(name, value)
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
                if (code !in 200..299) {
                    throw AsrUnavailableException(
                        "text fixer (${config.model.trim().ifBlank { "?" }}) failed: HTTP $code ${responseBody.take(200).trim()}",
                    )
                }
                return responseBody
            } catch (e: AsrUnavailableException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw AsrUnavailableException("text fixer network error: ${e.message}")
            } finally {
                connection.disconnect()
            }
        }
    }
}
