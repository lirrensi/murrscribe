<p align="center">
  <img src="assets/splash.jpg" alt="Murrscribe splash art — red-haired, cat-eared mascot on a balcony at dusk" width="100%">
</p>

<h1 align="center">
  <img src="assets/murrscribe-icon.svg" alt="Murrscribe icon" width="56" height="56">
  Murrscribe
</h1>

<p align="center">
  <strong>Talk to your phone — it types for you. Completely offline.</strong><br>
  An Android dictation app: hold a mic button, speak normally, and your words
  appear right where your cursor is, in any app. No cloud, no account,
  no internet needed after the one-time model download.
</p>

<p align="center">
  <a href="https://github.com/lirrensi/murrscribe/releases/latest"><strong>⬇ Download the latest APK</strong></a>
  <br>Android (arm64) · install, open, download a model pack for your language, then just talk.
</p>

## Try it (Android)

You need: an Android phone (arm64 — no iPhone/desktop build), a few
minutes, and internet for the first step only.

1. **Install Murrscribe** — grab the APK from
   [Downloads](https://github.com/lirrensi/murrscribe/releases/latest)
   (CI builds one for every release tag), or build it yourself below
   ([Build from source](#build-from-source)). Open the app afterwards.
2. **Pick your language and download a model** (Model setup). The app
   marks packs that cover your language; a few dozen MB is typical.
   This download is the *only* network step dictation ever needs.
3. **Choose your door** (both optional, independent):
   enable the **Murrscribe keyboard** in Android's keyboard settings, and/or
   enable the **floating mic** in Accessibility settings (+ overlay
   permission). Each must be switched on by you — nothing self-enables.
4. **Talk.** Open any text field, hold the mic, speak, release — the text
   lands at your cursor (insertion is verified; Insert/Copy is offered
   only if an app drops it).

Tip: after step 2 you can switch on airplane mode and dictate happily.

## Which model should I pick?

- **Not sure?** Start with the default Telegram tinyasr pack for your
  language (e.g. `en-ru-uk`, ~38 MB) — tiny, fast, proven on-device.
- **Want live words while speaking?** Pick a pack from the
  *Streaming (live)* section and use the floating bubble.
- **Want maximum accuracy?** Setup lists bigger packs too — check the
  size/RAM notes; a phone-friendly pack you enjoy beats a giant one
  that loads slowly.
- **Changed your mind?** Download another pack any time.

## Everything it does (the details)

### Two doors, independently opt-in

**Voice-bar keyboard** (layout is deliberately reversed):
top row — keyboard-switch (top-left) · **big mic, always there** (centre) ·
backspace (far-right, press-and-hold repeats); second row — **A** auto/manual
mode (bottom-left) · language picker directly below the mic · enter
(bottom-right). Hold the mic and talk, release to insert; in auto mode it
stops itself after a configurable silence. The language button lists every
language your *installed* packs cover.

**Floating mic** (behaviour ported 1-to-1 from HumType, then owner-tuned):
- **Tap** the bubble to toggle recording on/off hands-free
- **Hold** for push-to-talk — rebuilt *stubborn* on owner feedback: finger
  drift up to ~80dp is forgiven (it never cancels, never drags the bubble),
  releasing means "done", and cancelling requires a deliberate far pull —
  the disc turns red with a ✗ while cancel is armed, slide back to disarm
- Drag the bubble to move it (edge pin + snap); it hides in password fields
  and sensitive apps
- Finished text is **auto-inserted at the cursor** by default (verified by
  content polling; clipboard-paste fallback only for fields whose input
  connection silently drops commits). Turn auto-insert off in Settings and
  the bubble offers Insert/Copy instead
- With a **streaming pack** selected and live insertion on (Settings), text
  appears in the field *as you speak* — provisional hypotheses inserted as
  guarded deltas (the Accessibility input connection has no composing-text
  API) — then finalizes under the same guard on release. The keyboard bar
  stays offline-final for now

### Many engines, one small APK

The APK contains **no model weights** (~50 MB incl. runtimes). Every model
is an opt-in, checksum-verified download stored outside the APK, usable
offline afterwards (airplane mode included). The bundled catalog has
**77 packs**, grouped in Setup → Model setup by family section:

| Section | Packs | Notes |
|---|---|---|
| **Telegram tinyasr** | 38 | The full publisher shelf (`en-ru-uk` default, plus 37 more: European, Indic, East/Southeast Asian, Middle-Eastern bundles…) |
| **Sherpa-ONNX · Whisper** | 9 | tiny/base/small/distil-medium English + multilingual ladder + turbo |
| **Sherpa-ONNX · Moonshine** | 2 | tiny/base English, fast |
| **Sherpa-ONNX · SenseVoice** | 2 | zh/en/ja/ko/yue + FunASR Nano |
| **Sherpa-ONNX · Paraformer** | 3 | zh, zh/en bilingual, en |
| **Sherpa-ONNX · Dolphin** | 2 | base zh/en; small = 40 Eastern languages |
| **Sherpa-ONNX · Zipformer** | 10 | en, ru, zh-CTC + per-language TinyASR-Zipformer |
| **Sherpa-ONNX · NeMo / Parakeet** | 5 | Parakeet TDT 0.6B v2/v3 + 110M (large, RAM-gated), Fast-Conformer 10-language transducer/CTC |
| **Sherpa-ONNX · GigaAM (Sber)** | 2 | v3 Russian + v4 punct ru/en — Zipformer-encoder RNN-T models (Sherpa exports them under a `nemo-transducer` repo name; they are not NeMo/Parakeet) |
| **Sherpa-ONNX · Streaming (live)** | 2 | Streaming Zipformer EN + RU small — live partial insertion in the floating bubble |
| **Sherpa-ONNX · Canary & Cohere** | 2 | Canary 180M Flash (en/es/de/fr), Cohere Transcribe 2.0 Nano (14 languages, large) |

Engines behind the catalog: **Telegram tinyasr** (default; tiny, fast,
~35 MB packs — its own native runtime, the one deliberate exception),
**Sherpa-ONNX** (the unified ONNX speech runtime — Whisper, Parakeet,
Moonshine, SenseVoice, Paraformer, Dolphin, Zipformer, NeMo, Canary,
Cohere… via one adapter per Sherpa config shape), and an opt-in
**remote engine** (Settings → Remote transcription: OpenAI, Groq, Mistral,
DeepInfra, ElevenLabs, Deepgram, Azure, Google, Hugging Face, AssemblyAI,
or your own OpenAI-compatible server — off by default, local engines remain
the fallback; see [`docs/REMOTE_PROVIDERS.md`](docs/REMOTE_PROVIDERS.md)).
A pack that returns nothing on speech falls through a
rescue chain: gain-normalized retry → next installed pack → clearly
labelled fake engine only if nothing usable is installed.

The catalog itself is a **Git-hosted index**: Setup fetches `catalog.json`
from this repo (validated in full, then cached; the bundled catalog is the
offline fallback), so `git push` can add packs without an app update — see
[`docs/CATALOG_INDEX.md`](docs/CATALOG_INDEX.md).

### Language detection (optional, your choice)

Settings → **Detect spoken language** (default off), then pick the detector:

- **Telegram auto-switch (default)** — tinyasr runs every language in the
  pack and keeps the surest match, per dictation
- **Sherpa Whisper LID** — Sherpa-ONNX language identification reusing an
  installed multilingual Whisper pack (no extra download)

Detection failure always falls back to your picked language.

### Settings that matter

- **VAD sensitivity** (Low/Normal/High) — tunes the short-utterance rescue
  (our thresholds; tinyasr packs carry their own baked-in Silero thresholds)
- **Silence rules** — keyboard auto-stop after 0.9/1.5/3 s of quiet (or off);
  floating-mic quiet-stop off/3 s/6 s
- **Floating auto-insert** on/off · **Clean up speech** (English hesitation
  removal, language-gated) · **Theme** system/light/dark · **Live insertion**
  while streaming on/off
- **UI in 6 languages, bundled**: English, العربية, 中文， Français, Русский,
  Español (Arabic RTL layouts included). The interface follows your system
  (or per-app) language; anything untranslated falls back to English

### Text pipeline

Recognition → deterministic Kotlin rules (personal dictionary +
language-gated hesitation cleanup; raw wording always preserved) →
insertion.

## Build from source

**You need:** JDK 17+ (or Android Studio's bundled JBR), Android SDK 35,
and an arm64 device/emulator for the native tinyasr library.

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"  # your JDK
.\scripts\fetch-sherpa.ps1        # once: pinned Sherpa-ONNX AAR (git-ignored)
.\gradlew.bat :app:assembleDebug
```

`local.properties` (SDK path) is machine-local and git-ignored. Unit tests:

```powershell
.\gradlew.bat :feature-floating:testDebugUnitTest :text-rules:test :model-manager:test
```

**Releases (maintainers):** pushing a tag like `v0.1.1` runs
[`.github/workflows/release.yml`](.github/workflows/release.yml), which
builds a signed APK (stable signer, via the `RELEASE_KEYSTORE_BASE64` /
`RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`
repo secrets) and attaches it to a GitHub Release.

Then install `app/build/outputs/apk/debug/app-debug.apk` (e.g.
`adb install -r app\build\outputs\apk\debug\app-debug.apk`) and follow
[Try it](#try-it-android) above.

## Module map (separation first, on purpose)

| Module | Role |
|---|---|
| `:app` | Entry points: IME voice-bar service, Main / Setup / Settings screens, `AppGraph` (manual DI, pack selection + rescue chain, settings), remote-catalog fetch |
| `:core` | Pure-Kotlin contracts & brain: `AsrEngine`/`AsrSession`, `Transcript`, `DictationCoordinator`, catalog descriptors, ports (`AudioSource`, `TextSink`, `LanguageDetector`, `TextPostProcessor`) |
| `:audio` | `AudioRecord` capture (16 kHz mono PCM16, pre-warmed recorder) |
| `:engine-tinyasr` | Telegram tinyasr adapter (default engine) + prebuilt `libtinyasr.so` (JNI names are FQCN-bound — keep `com.murrscribe.asr.TinyAsr`) |
| `:engine-sherpa` | Sherpa-ONNX adapter (pinned AAR v1.13.8) + Whisper-LID detector |
| `:engine-remote` | Provider-preset remote ASR (OpenAI-compatible multipart + Deepgram/Azure/Google/ElevenLabs/HF/AssemblyAI wire shapes; keyless syntax tests) |
| `:engine-fake` | Deterministic fake engine for tests/previews |
| `:text-rules` | Kotlin text post-processing (dictionary, language-gated hesitation cleanup) |
| `:model-manager` | SHA-256 verification, resumable downloads, atomic installs |
| `:feature-floating` | Floating mic + Accessibility door: bubble, gestures, destination guard, verified insertion sinks, mic-FGS capture service |

Dependency rule: `:app` → `:core` + engines/features; engines → `:core`;
`:core` depends on nothing Android. Adding an engine, detector,
post-processor, or door means adding/swapping one adapter — see
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Docs

- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — shape, modules, invariants, how to add an engine
- [`docs/EXPANSION_WISHLIST.md`](docs/EXPANSION_WISHLIST.md) — owner decisions, rejected ideas, remaining backlog
- [`docs/SETTINGS_INVENTORY.md`](docs/SETTINGS_INVENTORY.md) — audit of Whisper+/HumType settings (adopted/deferred/rejected)
- [`docs/CATALOG_INDEX.md`](docs/CATALOG_INDEX.md) — the Git-hosted model index: format + update workflow
- [`docs/FAIL_CASES.md`](docs/FAIL_CASES.md) — on-device failures, evidence, fixes

## Licence

GPLv3 — see [`LICENSE`](LICENSE). Murrscribe descends from Whisper+
(GPLv3) and uses Telegram's tinyasr (GPLv3), so the app as a whole is
GPLv3. Ported HumType code is MIT (notice kept in
`feature-floating/HUMTYPE-LICENSE.txt`). Runtimes and model weights keep
their own terms (Sherpa-ONNX/ONNX Runtime: Apache-2.0; weights vary —
Whisper MIT, NVIDIA Parakeet/Canary CC BY 4.0, Moonshine MIT, Dolphin
Apache-2.0, … per-pack licences are recorded in the catalog). Weights are
downloaded, never bundled.

## Acknowledgements

- **[Whisper+](https://github.com/woheller69/whisperIMEplus)** (GPLv3) — the
  voice-bar IME this project forked from.
- **[HumType](https://github.com/murdawkmedia/HumType)** (MIT) — the
  floating-mic + Accessibility door is ported from it.
- **[Telegram TinyASR](https://huggingface.co/TelegramMessenger/TinyASR)**
  (source: [dkaraush/tinyasr](https://github.com/dkaraush/tinyasr)) — the
  default engine and its 38 language packs (incl. Silero VAD)
- **[Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx)** (Apache-2.0) —
  the unified ONNX speech runtime and its model packages.
- **[Handy](https://github.com/cjpais/Handy)** — desktop reference
  architecture (runtimes shipped, weights downloaded); pattern only.
- **[Silero VAD](https://github.com/snakers4/silero-vad)** (MIT) — the VAD
  model inside tinyasr packs.
- Catalog model publishers: OpenAI, NVIDIA, UsefulSensors, FunAudioLLM,
  DataoceanAI, k2-fsa icefall, Sber, Cohere, Alphacep — per-pack licences
  are recorded in the catalog.
