# Murrscribe

**Offline voice dictation for Android.** Two ways to talk to your phone,
both entirely on-device — your voice and words never leave the phone after
the model pack you chose is downloaded:

- 🎙️ **Keyboard voice bar (IME)** — enable Murrscribe as a keyboard and
  dictate into any text field with a hold-to-talk bar.
- 🫧 **Floating mic** — a small bubble beside *your own* keyboard (or over
  any app) that inserts dictated text right at the cursor, no keyboard
  switching needed.

> **Status:** active development, device-tested on a Pixel 7a. The Kotlin
> rewrite in this repo replaced a proven Java prototype (kept untouched in
> the author's other checkout as baseline/reference). Design history and
> evidence live in [`docs/`](docs/) — start with
> [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Everything it does

### Two doors, independently opt-in

Nothing is forced on you. Enable the keyboard, the floating mic, both, or
neither — each is a separate Android opt-in (keyboard selection /
Accessibility service + overlay permission), and both doors share one
dictation brain, one engine-selection rescue chain, and one text pipeline.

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
  appears in the field *as you speak* — provisional hypotheses via composing
  text when the field supports it, delta-commits otherwise — then
  finalizes under the same guard on release. The keyboard bar stays
  offline-final for now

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
| **Sherpa-ONNX · NeMo / Parakeet** | 7 | Parakeet TDT 0.6B v2/v3 + 110M (large, RAM-gated), Fast-Conformer 10-language transducer/CTC, GigaAM v3 Russian + v4 ru/en |
| **Sherpa-ONNX · Streaming (live)** | 2 | Streaming Zipformer EN + RU small — live partial insertion in the floating bubble |
| **Sherpa-ONNX · Canary & Cohere** | 2 | Canary 180M Flash (en/es/de/fr), Cohere Transcribe 2.0 Nano (14 languages, large) |

Engines behind the catalog: **Telegram tinyasr** (default; tiny, fast,
~35 MB packs — its own native runtime, the one deliberate exception),
**Sherpa-ONNX** (the unified ONNX speech runtime — Whisper, Parakeet,
Moonshine, SenseVoice, Paraformer, Dolphin, Zipformer, NeMo, Canary,
Cohere… via one adapter per Sherpa config shape), and an experimental
**remote engine** (OpenAI-compatible endpoint, behind the same contract;
no settings UI yet). A pack that returns nothing on speech falls through a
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

Detection failure always falls back to your picked language. (Telegram's
dedicated TinyLID model needs a newer native library than our pinned one —
backlog spike, documented in [`docs/SETTINGS_INVENTORY.md`](docs/SETTINGS_INVENTORY.md).)

### Settings that matter

- **VAD sensitivity** (Low/Normal/High) — tunes the short-utterance rescue
  (our thresholds; tinyasr packs carry their own baked-in Silero thresholds)
- **Silence rules** — keyboard auto-stop after 0.9/1.5/3 s of quiet (or off);
  floating-mic quiet-stop off/3 s/6 s
- **Floating auto-insert** on/off · **Clean up speech** (English hesitation
  removal, language-gated) · **Theme** system/light/dark
- **UI in 6 languages, bundled**: English, العربية, 中文， Français, Русский,
  Español (Arabic RTL layouts included). The interface follows your system
  (or per-app) language; anything untranslated falls back to English

### Text pipeline

Recognition → deterministic Kotlin rules (personal dictionary +
language-gated hesitation cleanup; raw wording always preserved) →
insertion. A configurable small-model post-processing stage (local ONNX or
your own remote endpoint) is planned as a future, explicitly opt-in step —
see the wishlist.

## Quick start

**Build** (JDK 17+ or Android Studio's bundled JBR; Android SDK 35;
arm64 device/emulator for the native tinyasr library):

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"  # your JDK
.\scripts\fetch-sherpa.ps1        # once: pinned Sherpa-ONNX AAR (git-ignored)
.\gradlew.bat :app:assembleDebug
```

`local.properties` (SDK path) is machine-local and git-ignored. Unit tests:
`.\gradlew.bat :feature-floating:testDebugUnitTest :text-rules:test :model-manager:test`

**Use:**

1. Open Murrscribe → **Model setup**: pick your spoken language, download
   the pack that covers it (verified, resumable; a few dozen MB for
   tinyasr, up to ~1 GB for the largest Sherpa packs).
2. Enable **Murrscribe keyboard** in Android's input-method settings and
   select it (globe key / keyboard switcher).
3. Optional floating mic: enable **Murrscribe floating mic** in
   Accessibility settings and allow the overlay. Tap a text field in any
   app — the bubble appears beside your keyboard.

The only network use is downloading model packs and refreshing the catalog
index. Dictation itself is fully offline.

## Module map (separation first, on purpose)

| Module | Role |
|---|---|
| `:app` | Entry points: IME voice-bar service, Main / Setup / Settings screens, `AppGraph` (manual DI, pack selection + rescue chain, settings), remote-catalog fetch |
| `:core` | Pure-Kotlin contracts & brain: `AsrEngine`/`AsrSession`, `Transcript`, `DictationCoordinator`, catalog descriptors, ports (`AudioSource`, `TextSink`, `LanguageDetector`, `TextPostProcessor`) |
| `:audio` | `AudioRecord` capture (16 kHz mono PCM16, pre-warmed recorder) |
| `:engine-tinyasr` | Telegram tinyasr adapter (default engine) + prebuilt `libtinyasr.so` (JNI names are FQCN-bound — keep `com.murrscribe.asr.TinyAsr`) |
| `:engine-sherpa` | Sherpa-ONNX adapter (pinned AAR v1.13.8) + Whisper-LID detector |
| `:engine-remote` | User-endpoint remote ASR (OpenAI-compatible multipart) |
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

## Acknowledgements — borrowed, ported, referenced

This app stands on other people's work, gratefully:

- **[Whisper+](https://github.com/woheller69/whisperIMEplus)** (woheller69, GPLv3) —
  the original voice-bar IME this project forked from; its bar behaviour,
  recorder parameters and settings shaped ours.
- **[HumType](https://github.com/murdawkmedia/HumType)** (murdawkmedia, MIT) —
  the floating-mic + Accessibility door (bubble, gestures, destination
  guard, fake-IME ranked insertion) is ported from it.
- **[Telegram TinyASR](https://huggingface.co/TelegramMessenger/TinyASR)**
  (Telegram; engine source at
  [dkaraush/tinyasr](https://github.com/dkaraush/tinyasr)) — the default
  ASR engine, its 38 language packs, and the Silero VAD inside them.
  Integration reference: [Telegram-Android](https://github.com/TelegramMessenger/Telegram-Android).
- **[Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx)** (k2-fsa, Apache-2.0) —
  the unified ONNX speech runtime (incl. ONNX Runtime) and its published
  model packages; never ship a second `onnxruntime-android`.
- **[Handy](https://github.com/cjpais/Handy)** (cjpais) — desktop reference
  architecture (shared runtimes shipped, weights downloaded); pattern
  borrowed, no code ported.
- **[Silero VAD](https://github.com/snakers4/silero-vad)** (MIT) — the VAD
  model inside tinyasr packs.
- Model publishers behind the catalog packs: OpenAI (Whisper), NVIDIA
  (Parakeet, Canary, NeMo), UsefulSensors (Moonshine), FunAudioLLM/FunASR
  (SenseVoice, Paraformer, Fun-ASR Nano), DataoceanAI (Dolphin), k2-fsa
  icefall (Zipformer), Sber (GigaAM), Cohere (Transcribe), Alphacep (Vosk
  RU export) — each pack's licence is recorded in its catalog entry.
