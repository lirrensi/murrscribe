# OpenRouter STT live test — 2026-12-31

All 39 OpenRouter speech-to-text models confirmed working through the
same request shape Murrscribe sends for its OpenAI-compatible presets.
Total live-test spend for the 39-model matrix: **≈ $0.01013**
(of a $3 balance; plus one earlier single-model probe at $0.00004251).

## Method

- Model list fetched live from
  `GET https://openrouter.ai/api/v1/audio/transcriptions/models` (39 models).
- One generated test clip (~5.7 s of speech: "Hello from Murrscribe.
  This is a live OpenRouter transcription test.", Windows TTS).
- One `POST https://openrouter.ai/api/v1/audio/transcriptions` per model
  with exactly the fields `RemoteRequestBuilder.openAiMultipart` sends:
  multipart `file=audio.wav`, `model=<namespaced id>`, `language=en`,
  `response_format=json`, `Authorization: Bearer <key>`.
- The key lives in the gitignored repo-root `.env`
  (`OPENROUTER_API_KEY=…`, see `.env.example`); it is not stored in
  this repo or in this document.
- Success criterion: HTTP 200 with non-empty top-level `text`
  (the field `RemoteResponseParser` reads for `OPENAI_MULTIPART`).

## Results (39/39 with app-shaped audio)

38/39 passed on the first clip (22.05 kHz TTS WAV). The one failure,
`meta/muse-voice-transcribe-1.0`, passed when re-run with a 16 kHz WAV —
the rate Murrscribe itself records at (see Adaptations). Costs below
are the `usage.cost` OpenRouter reported for that ~5.7 s clip.

| Model | HTTP | Cost (USD) | Note |
|---|---|---|---|
| `inworld/inworld-stt-1.5` | 200 | 0.000157 | |
| `mistralai/voxtral-small-transcribe-3-1` | 200 | 0.000333 | |
| `mistralai/voxtral-mini-transcribe-3-1` | 200 | 0.000292 | |
| `stepfun/stepaudio-3-asr-max` | 200 | 0.001000 | priciest tier |
| `cohere/transcribe-2-nano` | 200 | 0.000047 | |
| `cohere/transcribe-2` | 200 | 0.000142 | |
| `qwen/qwen-audio-3.1-asr-flash-filetrans` | 200 | 0.000017 | cheapest |
| `qwen/qwen-audio-3.1-asr-flash` | 200 | 0.000018 | |
| `microsoft/mai-transcribe-2.5` | 200 | 0.000167 | |
| `microsoft/azure-llm-speech` | 200 | 0.000600 | |
| `elevenlabs/scribe-v3` | 200 | 0.000315 | |
| `x-ai/grok-stt-2.0` | 200 | 0.000157 | |
| `moondream/parakeet-ultra` | 200 | 0.000094 | |
| `nvidia/nemotron-3.5-transcribe` | 200 | 0.000094 | |
| `mistralai/voxtral-small-transcribe-3-0` | 200 | 0.000333 | |
| `mistralai/voxtral-mini-transcribe-3-0` | 200 | 0.000292 | |
| `assemblyai/universal-3-6-pro` | 200 | 0.000472 | |
| `elevenlabs/scribe-v2` | 200 | 0.000346 | |
| `elevenlabs/scribe-v2-medical` | 200 | 0.000346 | |
| `google/gemini-3.5-transcribe` | 200 | 0.000466 | |
| `fish-audio/transcribe-1-pro` | 200 | 0.000600 | prepends `<\|speaker:0\|>` to text (see below) |
| `assemblyai/universal-3-5-pro` | 200 | 0.000472 | |
| `meta/muse-voice-transcribe-1.0` | 400 → 200 | 0.000284 | 400 at 22.05 kHz; 200 at 16 kHz (see below) |
| `microsoft/mai-transcribe-2` | 200 | 0.000167 | |
| `nvidia/nemotron-3.5-asr-streaming-multilingual-0.6b` | 200 | 0.000019 | |
| `mistralai/voxtral-small-24b-2507-stt` | 200 | 0.000283 | |
| `mistralai/voxtral-mini-3b-2507` | 200 | 0.000094 | |
| `qwen/qwen3-asr-1.7b` | 200 | 0.000043 | |
| `qwen/qwen3-asr-0.6b` | 200 | 0.000019 | |
| `openai/gpt-transcribe` | 200 | 0.000000 | cost reported as 0 by the API |
| `deepgram/nova-3` | 200 | 0.000406 | via OpenRouter, not Deepgram-direct |
| `nvidia/parakeet-tdt-0.6b-v3` | 200 | 0.000142 | |
| `mistralai/voxtral-mini-transcribe` | 200 | 0.000250 | |
| `google/chirp-3` | 200 | 0.001600 | most expensive per clip |
| `openai/gpt-4o-mini-transcribe` | 200 | 0.000000 | cost reported as 0 by the API |
| `openai/whisper-large-v3-turbo` | 200 | 0.000019 | preset-tier default candidate |
| `openai/whisper-large-v3` | 200 | 0.000043 | **our preset default** (also the single-model probe) |
| `openai/whisper-1` | 200 | 0.000000 | cost reported as 0 by the API |
| `openai/gpt-4o-transcribe` | 200 | 0.000000 | cost reported as 0 by the API |

Every model returned a transcript of the test sentence (proper nouns
from TTS audio vary by model — expected, not a failure).

## Adaptations made

1. **OpenRouter preset (code):** added as the 12th preset in
   `RemoteProviders.presets` reusing the existing `OPENAI_MULTIPART`
   wire format — no new wire format, builder, or parser code.
   Endpoint `https://openrouter.ai/api/v1/audio/transcriptions`,
   Bearer auth, default model `openai/whisper-large-v3` (the model
   OpenRouter's own STT docs use as the example). Any other model is
   selectable via the existing Settings model-override field.
2. **Meta Muse (`meta/muse-voice-transcribe-1.0`) sample-rate rule:**
   the model rejects WAV that is not 16 kHz or 24 kHz
   (`HTTP 400 … requires a 16000 Hz or 24000 Hz WAV sample rate
   (received 22050 Hz)`). That was a defect of the *test asset*
   (Windows TTS default 22.05 kHz), not of the app:
   `RemoteRequestBuilder.openAiMultipart` already encodes mic PCM as
   16 kHz mono WAV (`WavEncoder.encodePcm16Mono(pcm, 16_000)`), which
   satisfies Meta's rule. **No app code change was needed**; the test
   clip was regenerated at 16 kHz and the model passed (HTTP 200).
3. **`gpt-transcribe` via OpenRouter:** the builder's `languages[]`
   special case triggers only for the exact direct-OpenAI model id
   `gpt-transcribe`. The namespaced `openai/gpt-transcribe` was live
   tested through OpenRouter with the singular `language` field and
   returned HTTP 200, so no adaptation was made or needed there.
4. **Fish Audio speaker token (observed, not adapted):**
   `fish-audio/transcribe-1-pro` prepends `<|speaker:0|>` to the
   returned text. The parser returns provider text as-is, so that
   token would reach cleanup/dictation if this model is selected.
   Noted here; stripping it would be a separate deliberate change.
5. **Env-file hygiene (repo):** `.gitignore` now ignores `.env` /
   `.env.*` (except the committed blank `.env.example` template)
   so the local provider key can never be committed by accident.

## Unit tests added the same day

- `everyPresetBuildsSaneRequest` — builds a request for all 12
  presets and asserts method, resolved endpoint, declared auth
  header, non-empty body, and default-model presence.
- `everyOpenAiCompatiblePresetRunsEndToEnd` — drives all six
  `OPENAI_MULTIPART` presets (OpenAI, Groq, Mistral, DeepInfra,
  OpenRouter, Custom) end-to-end through `RemoteAsrEngine` against
  a localhost mock, asserting each preset's default model and auth
  actually land on the wire.
- Full suite after the additions: `.\gradlew.bat :engine-remote:test
  --offline` → **30 tests, 0 failures** (2026-12-31). `:app:assembleDebug`
  also verified green with the new preset (Settings lists presets
  dynamically from `RemoteProviders.presets`).

## Not covered by this live test

- Direct (non-OpenRouter) endpoints of the other 11 presets: no keys
  exist locally for them; they remain covered by the mock/unit suite.
- An on-device remote dictation run on the phone (the preset is
  compiled in and Settings-driven; driving mic audio from a speaker
  was not part of this test).
- Language forcing beyond `en` on OpenRouter models (the app sends
  the checked/primary language the same way for every model).
