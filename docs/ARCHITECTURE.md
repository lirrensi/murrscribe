# Murrscribe architecture

Status: **skeleton as built 2026-12-29** — module organization is real and
compiling; several adapters are honest stubs pending spikes (Sherpa AAR,
floating-mic FGS). Owner decisions and swarm evidence:
[`EXPANSION_WISHLIST.md`](EXPANSION_WISHLIST.md).

## Shape

Two front doors, one brain, one pipeline, interchangeable sinks:

```
┌─ IME voice-bar service ──────┐
├─ Floating mic + A11y ────────┤→ DictationCoordinator → AudioSource
└─ Main/Setup/Settings ────────┘            │
                                engine adapters: tinyasr (default),
                                sherpa-onnx, remote, fake
                                            │ Transcript (app-owned type)
                                TextPipeline (Kotlin rules → future small model)
                                            │
                        IME commitText  |  Accessibility commit/paste/copy
```

## Modules

- `:core` — pure Kotlin contracts (`AsrEngine`, `AsrSession`, `Transcript`,
  `LoadRequest`, `ModelDescriptor`), ports (`AudioSource`, `TextSink`,
  `LanguageDetector`, `TextPostProcessor`), and `DictationCoordinator`
  (one active session, raw-transcript fallback if post-processing fails).
- `:audio` — Android `AudioRecord` implementation of `AudioSource`
  (16 kHz mono PCM16, `VOICE_RECOGNITION`; no VAD in v1 — endpointing sits
  behind the seam).
- `:engine-tinyasr` — default engine. Kotlin `TinyAsr`
  (`com.murrscribe.asr.TinyAsr`, FQCN-bound JNI) + `TinyAsrEngine` adapter;
  prebuilt arm64 `libtinyasr.so`, rebuilt by `scripts/build_tinyasr.ps1`.
- `:engine-sherpa` — stub pending pinned-AAR spike (see its README).
  Invariants when built: vendored checksum-pinned AAR only; **never** add
  regular `onnxruntime-android` (Sherpa ships `libonnxruntime.so`).
- `:engine-remote` — placeholder for cloud engines behind the same contract.
- `:engine-fake` — deterministic engine for tests/previews.
- `:text-rules` — Kotlin post-processing: personal dictionary (longest
  whole-phrase, case-insensitive) + language-gated hesitation removal.
  Rules are language-scoped steps; English rules never apply to other
  languages.
- `:model-manager` — SHA-256 verify + atomic (tmp+rename) installs.
  Download scheduling (WorkManager, resumable HTTPS) joins in `:app` later.
- `:feature-floating` — placeholder for the floating-mic/Accessibility door
  (see its README; gated on the mic-FGS spike).
- `:app` — entry points and wiring: `MurrscribeApplication`/`AppGraph`
  (manual DI), `MainActivity`, `MurrscribeInputMethodService` (hold-to-talk
  voice bar). Models dir intentionally matches the previous app
  (`getExternalFilesDir`) so existing downloads survive an update.

## Adding a custom engine (the expandability goal)

1. Create `:engine-<name>` (Android library if it ships native code/AARs,
   pure-Kotlin module if it doesn't).
2. Implement `AsrEngine` from `:core`: `id`, `displayName`, `isAvailable`,
   `supportsLanguage`, `load(LoadRequest)`, `newSession(language)`.
   Buffer audio as 16 kHz mono PCM16 in `push()`; return an app-owned
   `Transcript` from `finish()`; confine native calls to one owned thread.
3. Register the adapter in `AppGraph`; add its packs to the catalog as
   `ModelDescriptor`s (family/shape, files with size+SHA-256+URL,
   languages, `minRamMb`, licence). Models are downloaded to model storage,
   never added to the APK.
4. Doors, coordinator, text pipeline, and sinks need no changes.

Same pattern for a custom `LanguageDetector` (pluggable LID pre-stage) or
`TextPostProcessor` (local small model on the shared ONNX stack, or a
user-configured remote endpoint with prompt/model/parameters): implement
the `:core` port, register it in `AppGraph`, keep raw-transcript fallback.

## Invariants

- Exactly one active dictation session; the mic has one owner.
- Native code ships in the APK; only model *weights/data* download
  (Android 10+ W^X forbids loading downloaded `.so`s).
- Raw transcript is always preserved; post-processing can only improve
  wording, never lose it. Microphone closes before recognition where the
  engine allows it.
- Model files are verified (size + SHA-256) before any recognizer is
  constructed from them; installs are atomic.
