# Murrscribe architecture

Status: **built and device-tested 2026-12-29** (Pixel 7a) — both doors,
74-pack catalog, Git-index refresh, settings, and detectors are real;
remaining spikes/backlog in [`EXPANSION_WISHLIST.md`](EXPANSION_WISHLIST.md).

## Shape

Two front doors, one brain, one pipeline, interchangeable sinks:

```
┌─ IME voice-bar service ──────┐
├─ Floating mic + A11y ────────┤→ AppGraph.transcribeBest (rescue chain)
└─ Main/Setup/Settings ────────┘     • selected pack → other installed packs
                                     • empty-on-speech → trimmed+gain retry (VAD profile)
                                     • fake engine only if nothing usable
        language pre-stage (Settings):
          off | Telegram multi-lang auto-switch (native, tinyasr packs)
              | Sherpa SLID (installed multilingual Whisper pack)
                                     │
              engine adapters: tinyasr (default), sherpa-onnx, remote, fake
                                     │ Transcript (text + detected language + words)
              DictationCoordinator → TextPostProcessor (Kotlin rules, raw fallback)
                                     │
              IME commitText | Accessibility commit → verified paste → Insert/Copy offer
```

Catalog dataflow: `DefaultCatalog` (bundled Kotlin) ⇄ `catalog.json`
(generated, Git-hosted) → `RemoteCatalog.fetch` (validate-all → cache →
`AppGraph.catalogPacks`) → Setup UI (family sections) → `PackInstaller`
(per-file SHA-256/size verify → gunzip → atomic rename → `.ready` marker).

## Modules

- `:core` — pure Kotlin: `AsrEngine`/`AsrSession`, `Transcript`,
  `LoadRequest`, `ModelDescriptor` (incl. `section`), `DictationCoordinator`
  (one active session; post-processor failure falls back to raw wording;
  engine-detected language wins for language-gated rules), ports
  (`AudioSource`, `TextSink`, `LanguageDetector`, `TextPostProcessor`).
- `:audio` — `AudioRecord` 16 kHz mono PCM16 (`VOICE_RECOGNITION`),
  pre-created recorder for instant starts; cancellation-safe; loud failures.
- `:engine-tinyasr` — default engine. Kotlin `TinyAsr`
  (`com.murrscribe.asr.TinyAsr`, FQCN-bound JNI — rename = relink) +
  adapter. `transcribe()` accepts one language *or* a comma list
  (multi-language auto-switch; winner read back after the passes).
  Prebuilt arm64 `libtinyasr.so` (upstream `5144cc9`, TZF7), rebuilt by
  `scripts/build_tinyasr.ps1`.
- `:engine-sherpa` — real adapter over pinned Sherpa-ONNX AAR v1.13.8
  (`scripts/fetch-sherpa.ps1`; **never** add `onnxruntime-android` — Sherpa
  ships `libonnxruntime.so`). One config per Sherpa family (transducer,
  whisper, moonshine, sensevoice, paraformer, nemo-CTC, zipformerctc,
  canary, cohere, firered-ready, dolphin); pack discovery by filename with
  int8 preference; native work confined to `Dispatchers.Default`; explicit
  `release()`. `SherpaLanguageDetector` adds SLID on the same AAR.
- `:engine-remote` — provider-preset remote ASR behind the same contract
  (Settings → Remote transcription, opt-in/off by default): OpenAI-compatible
  multipart (OpenAI/Groq/Mistral/DeepInfra/custom server) plus Deepgram,
  Azure, Google, ElevenLabs, Hugging Face and AssemblyAI (upload+poll) wire
  shapes; request building is pure/testable without a key
  (`RemoteRequestBuilder`), see `docs/REMOTE_PROVIDERS.md`. `AppGraph`
  tries it first only when enabled+configured, else the local rescue chain.
- `:engine-fake` — deterministic engine for tests/previews.
- `:text-rules` — Kotlin post-processing: personal dictionary (longest
  whole-phrase, case-insensitive) + language-gated English hesitation
  removal. English rules never spray onto other languages.
- `:model-manager` — SHA-256 verify, resumable ranged downloads, gunzip,
  atomic installs.
- `:feature-floating` — HumType-ported door (MIT, notice kept): 60dp bubble
  (`MicView`/`WaveView`), `GestureMachine` (tap-toggle / stubborn hold with
  80dp cancel pull / pre-hold bubble drag), `DestinationGuard`, edge
  pin/snap/clamp, fake-IME `TrackingMethod`, snapshot-bound insertion with
  async landing verification (poll hash → paste fallback → Insert/Copy),
  mic-FGS `FloatingCaptureService`. Door settings (quiet-stop, auto-insert)
  arrive via `FloatingHost` statics synced from `AppGraph`.
- `:app` — wiring & UI: `MurrscribeApplication`/`AppGraph` (manual DI),
  Main (home + live door states), Setup (language-indexed catalog by family
  section, Git-index refresh), Settings (detector, VAD sensitivity, silence
  rules, floating/writing/appearance), IME voice-bar service.
  Settings persist in `murrscribe_settings` SharedPreferences.
  UI strings are resources in en + 5 UN locales (+ feature module strings);
  `supportsRtl=true`.

## Adding a custom engine (the expandability goal)

1. Create `:engine-<name>` (Android library if it ships native code/AARs,
   pure-Kotlin module if it doesn't).
2. Implement `AsrEngine` from `:core`: `id`, `displayName`, `isAvailable`,
   `supportsLanguage`, `load(LoadRequest)`, `newSession(language)`.
   Buffer audio as 16 kHz mono PCM16 in `push()`; return an app-owned
   `Transcript` from `finish()`; confine native calls to one owned thread.
3. Register the adapter in `AppGraph`; add its packs to the catalog as
   `ModelDescriptors` (family/shape, files with size+SHA-256+URL,
   languages, `minRamMb`, licence, `section`). Regenerate the Git index
   (`scripts/gen_catalog_index.py`). Models download to model storage,
   never into the APK.
4. Doors, coordinator, text pipeline, and sinks need no changes.

Same pattern for a custom `LanguageDetector` (pluggable LID pre-stage —
two are already wired: Telegram multi-lang + Sherpa SLID) or
`TextPostProcessor` (local small model on the shared ONNX stack, or a
user-configured remote endpoint with prompt/model/parameters): implement
the `:core` port, register it in `AppGraph`, keep raw-transcript fallback.

## Invariants

- Exactly one active dictation session; the mic has one owner.
- Native code ships in the APK; only model *weights/data* download
  (Android 10+ W^X forbids loading downloaded `.so`s).
- Raw transcript is always preserved; post-processing can only improve
  wording, never lose it. The microphone closes before recognition starts.
- Model files are verified (size + SHA-256) before any recognizer is
  constructed from them; installs are atomic; a pack without `.ready` plus
  all files present does not count as installed.
- The remote catalog index is applied all-or-nothing: one malformed entry
  rejects the whole fetch and the cached/bundled catalog stays in force.
- Insertion is single-spend per target snapshot (DestinationGuard) and
  *verified* — issued ≠ landed (async commits are polled before any
  paste fallback, so text never doubles).
- Detection/settings failures degrade to the user's picked language and
  prior behaviour — never to silence.
