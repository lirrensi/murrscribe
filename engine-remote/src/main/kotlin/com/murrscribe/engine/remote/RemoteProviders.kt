package com.murrscribe.engine.remote

/**
 * Wire shapes for hosted speech-to-text APIs. Every shape here is a single
 * buffered upload of one finished utterance (the same shape the local
 * engines present to the core contract) — no streaming sockets, no jobs
 * framework except AssemblyAI's documented upload+poll flow.
 */
enum class WireFormat {
    /** multipart file+model (+language/response_format) — OpenAI and clones. */
    OPENAI_MULTIPART,

    /** multipart file+model_id+language_code, `xi-api-key` header. */
    ELEVENLABS_MULTIPART,

    /** Raw WAV body, options in the query string, `Authorization: Token`. */
    DEEPGRAM_RAW,

    /** Raw WAV body, `?language=<locale>` query, subscription-key header. */
    AZURE_RAW,

    /** JSON body with base64 raw PCM (LINEAR16), Google API-key header. */
    GOOGLE_JSON,

    /** Raw WAV body, model in the URL path, Bearer auth. */
    HUGGINGFACE_RAW,

    /** Upload raw audio -> create transcript -> poll until completed. */
    ASSEMBLYAI_ASYNC,
}

/** How the API key travels. Kept explicit so a preset is data, not code. */
enum class AuthStyle {
    BEARER,
    TOKEN,
    XI_API_KEY,
    OCP_APIM_SUBSCRIPTION_KEY,
    X_GOOG_API_KEY,
    BARE,
    OPTIONAL_BEARER,
}

/**
 * One built-in remote provider. Adding a provider that speaks a wire shape
 * we already have is one entry here (endpoint + default model + auth);
 * adding a genuinely new wire shape is one [WireFormat] plus its builder /
 * parser in [RemoteRequestBuilder] / [RemoteResponseParser].
 *
 * [endpointUrl] may contain `{model}` and `{region}` placeholders, replaced
 * from the config in [RemoteAsrConfig.resolvedEndpointUrl] — that is how
 * Hugging Face (model in path) and Azure (region in host) stay presets
 * instead of special cases. Users can always override the endpoint.
 */
data class RemoteProviderPreset(
    val id: String,
    val displayName: String,
    /** One-line UI subtitle: model/auth hint. */
    val subtitle: String,
    val wireFormat: WireFormat,
    val authStyle: AuthStyle,
    val endpointUrl: String,
    val defaultModel: String,
    val requiresApiKey: Boolean = true,
)

/**
 * The providers everyone actually uses, verified against their public docs
 * (endpoint + auth + default model). Deliberately not exhaustive: AWS
 * Transcribe (S3 + SigV4 jobs), Speechmatics (JWT flow), Rev AI / Gladia /
 * Soniox (async job APIs) and Cloudflare Workers AI (account id in the
 * path) are deferred — see docs/REMOTE_PROVIDERS.md. They would each be a
 * new wire format, added only on demand.
 */
object RemoteProviders {

    val presets: List<RemoteProviderPreset> = listOf(
        RemoteProviderPreset(
            id = "openai",
            displayName = "OpenAI",
            subtitle = "whisper-1 (or gpt-transcribe) · Bearer key",
            wireFormat = WireFormat.OPENAI_MULTIPART,
            authStyle = AuthStyle.BEARER,
            endpointUrl = "https://api.openai.com/v1/audio/transcriptions",
            defaultModel = "whisper-1",
        ),
        RemoteProviderPreset(
            id = "groq",
            displayName = "Groq",
            subtitle = "whisper-large-v3-turbo · fast & cheap · Bearer key",
            wireFormat = WireFormat.OPENAI_MULTIPART,
            authStyle = AuthStyle.BEARER,
            endpointUrl = "https://api.groq.com/openai/v1/audio/transcriptions",
            defaultModel = "whisper-large-v3-turbo",
        ),
        RemoteProviderPreset(
            id = "mistral",
            displayName = "Mistral (Voxtral)",
            subtitle = "voxtral-mini-latest · Bearer key",
            wireFormat = WireFormat.OPENAI_MULTIPART,
            authStyle = AuthStyle.BEARER,
            endpointUrl = "https://api.mistral.ai/v1/audio/transcriptions",
            defaultModel = "voxtral-mini-latest",
        ),
        RemoteProviderPreset(
            id = "deepinfra",
            displayName = "DeepInfra",
            subtitle = "openai/whisper-large-v3-turbo · Bearer key",
            wireFormat = WireFormat.OPENAI_MULTIPART,
            authStyle = AuthStyle.BEARER,
            endpointUrl = "https://api.deepinfra.com/v1/openai/audio/transcriptions",
            defaultModel = "openai/whisper-large-v3-turbo",
        ),
        RemoteProviderPreset(
            id = "openrouter",
            displayName = "OpenRouter",
            subtitle = "openai/whisper-large-v3 · many STT models · Bearer key",
            wireFormat = WireFormat.OPENAI_MULTIPART,
            authStyle = AuthStyle.BEARER,
            endpointUrl = "https://openrouter.ai/api/v1/audio/transcriptions",
            defaultModel = "openai/whisper-large-v3",
        ),
        RemoteProviderPreset(
            id = "custom-openai",
            displayName = "Custom server (OpenAI-compatible)",
            subtitle = "Your own Whisper server · key optional",
            wireFormat = WireFormat.OPENAI_MULTIPART,
            authStyle = AuthStyle.OPTIONAL_BEARER,
            endpointUrl = "",
            defaultModel = "whisper-1",
            requiresApiKey = false,
        ),
        RemoteProviderPreset(
            id = "elevenlabs",
            displayName = "ElevenLabs (Scribe)",
            subtitle = "scribe_v1 · xi-api-key header",
            wireFormat = WireFormat.ELEVENLABS_MULTIPART,
            authStyle = AuthStyle.XI_API_KEY,
            endpointUrl = "https://api.elevenlabs.io/v1/speech-to-text",
            defaultModel = "scribe_v1",
        ),
        RemoteProviderPreset(
            id = "deepgram",
            displayName = "Deepgram",
            subtitle = "nova-3 · Token key · raw audio upload",
            wireFormat = WireFormat.DEEPGRAM_RAW,
            authStyle = AuthStyle.TOKEN,
            endpointUrl = "https://api.deepgram.com/v1/listen",
            defaultModel = "nova-3",
        ),
        RemoteProviderPreset(
            id = "azure",
            displayName = "Azure Speech",
            subtitle = "Speech key · replace {region} or set endpoint",
            wireFormat = WireFormat.AZURE_RAW,
            authStyle = AuthStyle.OCP_APIM_SUBSCRIPTION_KEY,
            endpointUrl = "https://{region}.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1",
            defaultModel = "",
        ),
        RemoteProviderPreset(
            id = "google",
            displayName = "Google Cloud Speech",
            subtitle = "API key · latest_long model",
            wireFormat = WireFormat.GOOGLE_JSON,
            authStyle = AuthStyle.X_GOOG_API_KEY,
            endpointUrl = "https://speech.googleapis.com/v1/speech:recognize",
            defaultModel = "latest_long",
        ),
        RemoteProviderPreset(
            id = "huggingface",
            displayName = "Hugging Face",
            subtitle = "openai/whisper-large-v3 · Bearer token",
            wireFormat = WireFormat.HUGGINGFACE_RAW,
            authStyle = AuthStyle.BEARER,
            endpointUrl = "https://router.huggingface.co/hf-inference/models/{model}",
            defaultModel = "openai/whisper-large-v3",
        ),
        RemoteProviderPreset(
            id = "assemblyai",
            displayName = "AssemblyAI",
            subtitle = "Upload + poll · bare key header",
            wireFormat = WireFormat.ASSEMBLYAI_ASYNC,
            authStyle = AuthStyle.BARE,
            endpointUrl = "https://api.assemblyai.com/v2",
            defaultModel = "",
        ),
    )

    fun byId(id: String?): RemoteProviderPreset? =
        presets.firstOrNull { it.id == id }

    /**
     * Short app language code (`en`, `ru`, `uk`, …) -> BCP-47 locale for the
     * APIs that demand one (Azure `language=`, Google `languageCode=`).
     * Already-regional codes are normalised (`en_us` -> `en-US`).
     */
    fun localeCode(language: String?): String {
        val raw = language?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("auto", ignoreCase = true)) return "en-US"
        val normalized = raw.replace('_', '-')
        if ('-' in normalized) {
            val parts = normalized.split('-')
            return parts[0].lowercase() + "-" + parts.drop(1).joinToString("-") { it.uppercase() }
        }
        val base = normalized.lowercase()
        return LOCALES[base] ?: if (base.length == 2) "$base-${base.uppercase()}" else "en-US"
    }

    /** Language part only (`en-US` -> `en`), for APIs taking ISO-639-1. */
    fun baseCode(language: String?): String? {
        val raw = language?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("auto", ignoreCase = true)) return null
        return raw.replace('_', '-').substringBefore('-').lowercase()
    }

    private val LOCALES = mapOf(
        "en" to "en-US", "ru" to "ru-RU", "uk" to "uk-UA", "de" to "de-DE",
        "fr" to "fr-FR", "es" to "es-ES", "zh" to "zh-CN", "ja" to "ja-JP",
        "ko" to "ko-KR", "pt" to "pt-BR", "it" to "it-IT", "pl" to "pl-PL",
        "nl" to "nl-NL", "tr" to "tr-TR", "ar" to "ar-SA", "hi" to "hi-IN",
        "cs" to "cs-CZ", "sv" to "sv-SE", "fi" to "fi-FI", "da" to "da-DK",
        "nb" to "nb-NO", "no" to "nb-NO", "id" to "id-ID", "vi" to "vi-VN",
        "th" to "th-TH", "he" to "he-IL", "el" to "el-GR", "hu" to "hu-HU",
        "ro" to "ro-RO", "bg" to "bg-BG", "sk" to "sk-SK", "hr" to "hr-HR",
        "sl" to "sl-SI", "sr" to "sr-RS", "et" to "et-EE", "lv" to "lv-LV",
        "lt" to "lt-LT", "ca" to "ca-ES", "eu" to "eu-ES", "gl" to "gl-ES",
        "ms" to "ms-MY", "tl" to "tl-PH", "fa" to "fa-IR", "ur" to "ur-PK",
        "bn" to "bn-IN", "ta" to "ta-IN", "te" to "te-IN", "ml" to "ml-IN",
        "mr" to "mr-IN", "gu" to "gu-IN", "kn" to "kn-IN", "pa" to "pa-IN",
        "sw" to "sw-KE", "af" to "af-ZA", "az" to "az-AZ", "kk" to "kk-KZ",
        "uz" to "uz-UZ", "ka" to "ka-GE", "hy" to "hy-AM", "mn" to "mn-MN",
    )
}
