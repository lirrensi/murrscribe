# Murrscribe

Offline voice dictation for Android — a voice-bar keyboard (IME) *and* a
floating-mic mode that works beside your existing keyboard. Your voice
never leaves the phone.

> **Status: Kotlin-rewrite skeleton (2026-12-29).** This repository is the
> new, separate home of Murrscribe. The proven Java/tinyasr prototype it
> replaces lives in the author's other checkout and is not modified by this
> rewrite. Expect rough edges; the architecture wishlist and swarm-validated
> decisions are in [`docs/EXPANSION_WISHLIST.md`](docs/EXPANSION_WISHLIST.md)
> and [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md). Documented on-device
> failures (evidence + fixes) live in [`docs/FAIL_CASES.md`](docs/FAIL_CASES.md).

## Highlights (design)

- **Two parallel doors, one brain:** enable the Murrscribe keyboard, the
  floating mic + Accessibility mode, or both — independently opt-in. Both
  feed one dictation coordinator; engines are interchangeable adapters.
- **Many engines, one contract:** Telegram tinyasr (default, `en/ru/uk`
  pack), Sherpa-ONNX packs (Parakeet, Whisper, Moonshine, … — downloaded
  weights only, gated by device RAM), remote services later. Custom
  engines/models plug in as new adapter modules behind one Kotlin
  interface — see [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).
- **Models are never in the APK.** The base app stays small; each model
  pack is downloaded once, checksum-verified, stored separately, and works
  offline afterwards (airplane mode included).
- **Languages are yours to pick:** spoken languages come from the model
  catalog (each pack declares its coverage); UI translations ship bundled
  for the six UN languages (Arabic, Chinese, English, French, Russian,
  Spanish) — translations land with the UI passes, English first.
- **Text post-processing** after recognition: deterministic Kotlin rules
  (personal dictionary, hesitation cleanup, per-language) today; an
  optional small-model stage (local ONNX or a user-configured remote
  endpoint) is planned as switchable later. Raw wording is always kept.

## Module map (separation first, on purpose)

| Module | Role |
|---|---|
| `:app` | Android entry points: IME voice-bar service, Main/Setup/Settings, manual DI graph, manifest |
| `:core` | Pure-Kotlin contracts & brain: `AsrEngine`/`AsrSession`, `Transcript`, coordinator, catalog descriptors, ports (`AudioSource`, `TextSink`, `LanguageDetector`, `TextPostProcessor`) |
| `:audio` | `AudioRecord` capture (16 kHz mono PCM16) behind the `AudioSource` seam |
| `:engine-tinyasr` | Telegram tinyasr adapter (default engine) + prebuilt `libtinyasr.so` |
| `:engine-sherpa` | Sherpa-ONNX adapter — pinned AAR wired (`scripts/fetch-sherpa.ps1` once after cloning; see its README) |
| `:engine-remote` | User-endpoint remote ASR (OpenAI-compatible multipart upload) |
| `:engine-fake` | Deterministic fake engine for tests/previews |
| `:text-rules` | Kotlin text post-processing (dictionary, language-gated rules) |
| `:model-manager` | SHA-256 verification + atomic model installs |
| `:feature-floating` | Floating mic + Accessibility door (bubble, mic-FGS capture host, ranked insertion sinks; on-device spike pending) |

Dependency rule: `:app` → `:core` + engines/features; engines → `:core`;
`:core` depends on nothing Android. Adding an engine, a detector, a
post-processor, or a new door means adding/swapping one adapter — the
doors/core stay untouched.

## Build

Requirements: JDK 21, Android SDK platform 35, build-tools 35, arm64 device
or emulator for the tinyasr native lib.

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"  # or your JDK 21
.\scripts\fetch-sherpa.ps1   # once: pinned Sherpa AAR into engine-sherpa/libs (git-ignored)
.\gradlew.bat :app:assembleDebug
# unit tests for the pure-Kotlin modules:
.\gradlew.bat :text-rules:test :model-manager:test :engine-fake:test
```

On first run Gradle may download the wrapper distribution and dependencies
from Google/Maven Central. `local.properties` (SDK path) is machine-local
and git-ignored.

## Models (tinyasr, default engine)

The APK contains **no model weights**. For tinyasr dictation, place the
Telegram pack + VAD next to the app's external files dir:

- `en-ru-uk.tzf` and `silero_vad.onnx` from
  <https://huggingface.co/TelegramMessenger/TinyASR> (`.tzf.gz` /
  `silero_vad.onnx.gz`, gunzipped)
- Target dir on device: `Android/data/com.murrscribe/files/` (the skeleton
  intentionally matches the previous app's location so existing downloads
  keep working; a storage migration is an explicit future decision)

Until models are present, the keyboard falls back to the clearly-labelled
fake engine so the UI plumbing can be tested end-to-end.

Rebuilding the native tinyasr library (pinned upstream commit, 16 KiB page
size): `scripts/build_tinyasr.ps1` — see its header. Keep the Kotlin class
name `com.murrscribe.asr.TinyAsr`: its JNI symbols are FQCN-bound.

## Licence

GPLv3 — see [`LICENSE`](LICENSE). Murrscribe is a fork/rewrite descended
from Whisper+ (`woheller69/whisperIMEplus`); Telegram's tinyasr is GPLv3.
Third-party runtimes keep their own terms (Sherpa-ONNX/ONNX Runtime:
Apache-2.0; model weights carry their own licences, e.g. NVIDIA Parakeet
CC BY 4.0 — weights are downloaded, never bundled). Per-pack licences are
recorded in the model catalog.

## Acknowledgements

Whisper+ upstream (IME shell), Telegram (tinyasr engine + JNI shim),
k2-fsa (Sherpa-ONNX), NVIDIA (Parakeet), Handy by cjpais (desktop
reference architecture), HumType by murdawkmedia (floating-mic +
Accessibility reference).
