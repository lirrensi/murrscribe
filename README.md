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

> **Status:** active development, device-tested on a Pixel 7a. This Kotlin
> rewrite replaced a proven Java prototype (kept untouched in the author's
> other checkout as baseline/reference). Design history and evidence live
> in [`docs/`](docs/) — start with
> [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

<p align="center">
  <a href="https://github.com/lirrensi/murrscribe/releases/latest"><strong>⬇ Download the latest APK</strong></a>
  <br>Android (arm64) · install, open, download a model pack for your language, then just talk.
</p>

## Start here — the whole idea in 10 seconds

- 🎙️ **Hold the mic and talk.** Release, and the text lands at your cursor —
  in messages, notes, email, search, anywhere you type.
- 🔒 **Private by design.** Speech recognition runs *on your phone*. Your
  voice and words are never uploaded.
- 🌍 **Your language, your size.** The app itself is small (~50 MB). You
  download only the voice-model pack for the language you speak
  (77 to choose from), then it works even in airplane mode.
- 🫧 **Two ways to dictate — pick either or both.** A voice-bar keyboard,
  or a little floating mic bubble that sits beside your own keyboard.
  Nothing is forced on you; each is a separate, opt-in Android setting.

## How it works — in 20 seconds

```
  You speak  →  Mic button  →  Model on your phone  →  Clean-up rules  →  Text at cursor
                                  (offline)               (optional)
```

1. **You press and hold** the mic (keyboard bar or floating bubble) and talk.
2. **The app records** a few seconds of audio on the device.
3. **An on-device model turns speech into text** — the model you downloaded
   in step 1 of setup. Nothing leaves the phone.
4. **Text is inserted right where you were typing**, verified to actually
   land; only if a stubborn app drops it does Murrscribe fall back to
   offering Insert/Copy instead.

That's it. Everything below is detail: which models, which settings, and
how the app is put together.

## Why Murrscribe?

- **Your voice stays yours.** Dictation is fully offline — usable in
  airplane mode, on a train, anywhere. The only network use ever is
  downloading a model pack you chose (and refreshing the pack catalog).
- **No keyboard switching.** The floating bubble works *beside* whatever
  keyboard you already use, so you don't have to change keyboards to talk.
- **Speak at normal volume, even short phrases.** A rescue chain retries
  quiet/short utterances with level normalisation, then falls through to
  your next installed model — instead of silently returning nothing.
- **Small app, honest sizes.** No model weights are bundled. Download a
  ~35 MB pack for everyday use, or a larger, more accurate one if your
  phone can handle it — Setup shows sizes and coverage before you commit.
- **Live text while you speak** (floating bubble + a streaming pack):
  provisional words appear as you talk and settle into the final text
  when you release.

## Try it (Android)

You need: an Android phone (arm64), a few minutes, and internet for the
first step only.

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
4. **Talk.** Open any text field, hold the mic, speak, release.

Tip: after step 2 you can switch on airplane mode and dictate happily.

## Which model should I pick?

- **Not sure?** Start with the default Telegram tinyasr pack for your
  language (e.g. `en-ru-uk`, ~38 MB) — tiny, fast, proven on-device.
- **Want live words while speaking?** Pick a pack from the
  *Streaming (live)* section and use the floating bubble.
- **Want maximum accuracy?** Setup lists bigger packs too — check the
  size/RAM notes; a phone-friendly pack you enjoy beats a giant one
  that loads slowly.
- **Changed your mind?** Download another pack any time. The app tries
  your selected model first, then other installed models, and tells you
  clearly if nothing usable is installed yet.

## Questions people ask

**Is my voice uploaded anywhere?**
No. The built-in engines run entirely on-device; dictation works in
airplane mode. Network is used only to download model packs and to
refresh the (optional) remote pack catalog.

**Why does it ask for Accessibility / overlay permission?**
Only for the *floating bubble* door: Android requires the Accessibility
service + overlay so the bubble can appear over other apps and insert
text at the cursor. The keyboard-bar door needs neither. Both are
off until you turn them on, and the bubble hides itself in password
fields and sensitive apps.

**Which languages can I speak?**
77 downloadable packs cover everything from English-only fast packs to
40-language bundles — Setup groups them by family and shows each pack's
language coverage. The bar's language button always lists the languages
your *installed* packs cover.

**What language is the app itself in?**
Bundled interface translations: English, العربية, 中文， Français,
Русский， Español (Arabic RTL layouts included), following your system
or per-app language, with English fallback.

**iPhone / desktop?**
Android only (arm64) for now.

**What does it cost?**
Free and open source under GPLv3 (see Licence below).

---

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
  removal, language-gated) · **Theme** system/light/dark · **Live insertion**
  while streaming on/off
- **UI in 6 languages, bundled**: English, العربية, 中文， Français, Русский,
  Español (Arabic RTL layouts included). The interface follows your system
  (or per-app) language; anything untranslated falls back to English

### Text pipeline

Recognition → deterministic Kotlin rules (personal dictionary +
language-gated hesitation cleanup; raw wording always preserved) →
insertion. A configurable small-model post-processing stage (local ONNX or
your own remote endpoint) is planned as a future, explicitly opt-in step —
see the wishlist.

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

**Releases (maintainers):** pushing a tag like `v0.1.0` runs
[`.github/workflows/release.yml`](.github/workflows/release.yml), which
builds a signed APK and attaches it to a GitHub Release. Signing uses the
`RELEASE_KEYSTORE_BASE64` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_ALIAS` /
`RELEASE_KEY_PASSWORD` repo secrets when set; without them CI signs with an
ephemeral key (installable, but the signature changes per release).

Then install `app/build/outputs/apk/debug/app-debug.apk` (e.g.
`adb install -r app\build\outputs\apk\debug\app-debug.apk`) and follow
[Try it](#try-it-android) above. The only network use is downloading model
packs and refreshing the catalog index. Dictation itself is fully offline.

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
- App artwork (owner-provided): the wide splash (`assets/splash.jpg`, the
  banner above), the vertical splash source
  (`assets/splash-vertical-source.webp`, compressed to the full-screen
  in-app launch splash by `scripts/generate_splash_image.py`), and the
  app icon (`assets/murrscribe-icon.svg`, traced from owner-provided
  source artwork by `scripts/generate_logo_assets.py`).
