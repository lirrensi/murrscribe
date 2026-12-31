# Remote transcription providers

Opt-in cloud / self-hosted speech-to-text behind the same `AsrEngine`
contract as the local engines. **Off by default**: with it off, Murrscribe
is fully offline exactly as before. Turn it on in
**Settings → Remote transcription**, pick a provider, paste that
provider's API key. When enabled and fully configured, a dictation is
tried remotely first; any failure (network, bad key, blank result) falls
through to the normal local rescue chain, and the usual text cleanup
still applies to the remote transcript.

Everything is a single buffered upload of one finished utterance —
the same shape the local engines present — no streaming sockets.

## Providers (12 presets)

| Preset | Endpoint (default) | Default model | Auth | Wire shape |
|---|---|---|---|---|
| OpenAI | `api.openai.com/v1/audio/transcriptions` | `whisper-1` | `Authorization: Bearer` | multipart `file`/`model`/`language`/`response_format=json` |
| Groq | `api.groq.com/openai/v1/audio/transcriptions` | `whisper-large-v3-turbo` | Bearer | OpenAI-compatible multipart |
| Mistral (Voxtral) | `api.mistral.ai/v1/audio/transcriptions` | `voxtral-mini-latest` | Bearer | OpenAI-compatible multipart |
| DeepInfra | `api.deepinfra.com/v1/openai/audio/transcriptions` | `openai/whisper-large-v3-turbo` | Bearer | OpenAI-compatible multipart |
| OpenRouter | `openrouter.ai/api/v1/audio/transcriptions` | `openai/whisper-large-v3` | Bearer | OpenAI-compatible multipart — override model for any OpenRouter STT model (`openai/whisper-1`, `deepgram/nova-3`, `elevenlabs/scribe-v2`, `nvidia/parakeet-tdt-0.6b-v3`, …) |
| Custom server | *(you enter it)* | `whisper-1` | Bearer (optional) | OpenAI-compatible multipart — your Whisper server (Speaches/faster-whisper, whisper.cpp server, LocalAI, OVMS, any `/v1/audio/transcriptions` clone) |
| ElevenLabs (Scribe) | `api.elevenlabs.io/v1/speech-to-text` | `scribe_v1` | `xi-api-key` | multipart `file`/`model_id`/`language_code` |
| Deepgram | `api.deepgram.com/v1/listen` | `nova-3` | `Authorization: Token` | raw WAV body, `model`/`language`/`smart_format=true` in query |
| Azure Speech | `{region}.stt.speech.microsoft.com/…/cognitiveservices/v1` | — | `Ocp-Apim-Subscription-Key` | raw WAV body, `?language=<locale>&format=json` |
| Google Cloud Speech | `speech.googleapis.com/v1/speech:recognize` | `latest_long` | `X-Goog-Api-Key` | JSON `{config{LINEAR16, …}, audio{content: base64 PCM}}` |
| Hugging Face | `router.huggingface.co/hf-inference/models/{model}` | `openai/whisper-large-v3` | Bearer | raw WAV body, model in URL path |
| AssemblyAI | `api.assemblyai.com/v2` | — | bare `Authorization` | upload raw → create job → poll to `completed` |

**Live-tested 2026-12-31:** every OpenRouter STT model (39/39) was
called live with the app's exact multipart shape — all confirmed
working for ≈ $0.0101 total. Costs per model, the Meta Muse 16 kHz
sample-rate adaptation (already satisfied by the app's 16 kHz WAV),
and other quirks are recorded in
[`OPENROUTER_TEST_2026-12-31.md`](OPENROUTER_TEST_2026-12-31.md).
The other presets are covered by the mock/unit suite (30 tests);
direct live calls need each provider's own key.

**Text fixing (same endpoint style, different stage):** after
transcription, an opt-in AI fixer can clean the text via any
OpenAI-compatible chat endpoint — unified base URL + key + model
settings, quick-fill presets, fetch-models picker, editable prompt.
See [`TEXT_FIXING.md`](TEXT_FIXING.md).

Notes:

- **Model / endpoint fields are overrides.** Blank = the preset default
  shown as the field hint. Switching provider resets both overrides.
  Azure needs your region in the host: either edit the endpoint
  (e.g. `https://westeurope.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1`)
  or accept the `eastus` default for a first syntax check.
- **OpenAI `gpt-transcribe`** is selectable as the model: the builder
  then sends `languages[]` instead of the singular `language` field
  that model rejects. `whisper-1` (accepted by every OpenAI-compatible
  clone) stays the default.
- **Language codes** are expanded where the API demands a locale
  (Azure `en-US`, Google `languageCode`): `en→en-US`, `ru→ru-RU`,
  `uk→uk-UA`, … (`RemoteProviders.localeCode`).
- **Custom server needs no key** (plain LAN Whisper server) — leave the
  key blank. If your server checks one, Bearer is sent when a key is set.
- The API key is stored in this app's on-device preferences only. Treat
  it like a password: anyone holding it can spend your provider quota.
  Audio goes only to the endpoint you configured, only when you dictate.

## Testing without a key (syntax only)

You never need a real key to verify the request shape:

1. **In the app**: Settings → Remote transcription →
   *Preview request syntax* shows the exact method, URL, headers (key
   values masked) and a body summary for a short silent sample, for the
   currently selected provider — nothing is sent. Works with no key set.
2. **In the test suite** (`engine-remote/src/test/…/RemoteProvidersTest.kt`):
   pure request-builder assertions per provider (URL/query, auth header,
   multipart fields, Google base64 body, AssemblyAI's three steps),
   canned-response parser fixtures shaped like the real docs, and
   end-to-end runs against a localhost mock HTTP server per wire shape
   (including AssemblyAI queued→completed polling and a 401 that must
   surface as `HTTP 401` without leaking the key).

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :engine-remote:test :app:assembleDebug
```

## Adding a provider

- **Speaks an existing wire shape?** One entry in
  `RemoteProviders.presets` (endpoint + default model + auth style) —
  no new code paths.
- **New wire shape?** Add a `WireFormat`, its builder in
  `RemoteRequestBuilder`, its parser in `RemoteResponseParser`, a preset,
  and mock/canned tests in the same style. Keep it a buffered request.

Deferred on purpose (each is a new wire shape, add on demand): AWS
Transcribe (S3 + SigV4 job flow), Speechmatics (JWT flow), Rev AI /
Gladia / Soniox (async job polling variants), Cloudflare Workers AI
(account id in the URL path).

## Code map

| File | Role |
|---|---|
| `engine-remote/…/RemoteProviders.kt` | `WireFormat`, `AuthStyle`, the 12 presets, locale mapping |
| `engine-remote/…/RemoteRequests.kt` | Pure `RemoteRequestBuilder` (incl. redacted `preview()`), `RemoteResponseParser`, `Pcm16Encoder` |
| `engine-remote/…/MiniJson.kt` | Dependency-free JSON reader/writer for nested provider responses |
| `engine-remote/…/RemoteAsrEngine.kt` | `AsrEngine` adapter: config resolution (preset defaults, `{model}`/`{region}` placeholders), HTTP execution, AssemblyAI polling |
| `app/…/AppGraph.kt` | `remoteEnabled/ProviderId/ApiKey/Model/Endpoint` prefs, `remoteReady()`, remote-first attempt in `transcribeBest` |
| `app/…/SettingsActivity.kt` | Remote section: switch, provider radio list, key/model/endpoint fields, preview dialog |
