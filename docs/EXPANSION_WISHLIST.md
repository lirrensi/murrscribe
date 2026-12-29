# Murrscribe expansion wishlist & architecture decisions

Recorded: 2026-12-29
Status: **Wishlist capture / planning only. No implementation started for the
items below.** The owner may add more wishlist items; amend this file as they
are dictated.

Current shipped baseline (already done, for context):

- Fork of Whisper+ (`woheller69/whisperIMEplus`, GPLv3) with the ONNX Whisper
  engine replaced by Telegram's tinyasr (pinned engine revision
  `5144cc9dc6251fc6f451d59f3431e1664ab07fc3`), arm64-v8a only, fully offline.
- Rebranded: applicationId **and** namespace `com.murrscribe`, display name
  **Murrscribe**, IME picker label `Murrscribe Voice Input`
  (commits `afb1c1b` tinyasr swap, `38a39ff` rebrand, local only, not pushed).
- tinyasr model pack `en-ru-uk.tzf` (38 MB) + `silero_vad.onnx`, languages
  `en`, `ru`, `uk`; English dictation confirmed working on Pixel 7a.

---

## 0. Rewrite everything in Kotlin

- Full rewrite in Kotlin.
- Today's code is Java: the Kotlin Android plugin is declared in
  `app/build.gradle`, but there are 0 `.kt` files and ~15 `.java` files.
  So this is a migration/rewrite decision, not a status quo.

## 1. One unified app, two parallel modes of operation

Both modes live in the same app, **in parallel**, each independently opt-in.
The app forces nothing; the user enables what they want.

### 1a. Voice-bar keyboard (IME mode) — current Murrscribe

- Always present as an Android input method; the user enables/selects it in
  Android settings themselves. The app "just does nothing" special here.
- "You want the keyboard only?" → enable it as a keyboard.

### 1b. Floating mic button + Accessibility service (HumType mode)

- Take this functionality from **HumType** (`murdawkmedia/HumType`, the
  owner's own app, formerly LocalVoice): a small floating mic beside the
  user's existing keyboard, plus an Accessibility service so the button
  works in other apps and can offer start/stop shortcuts.
- **Explicit opt-in only**, because it requires enabling the Accessibility
  service, overlay permission, etc. — separate from keyboard enablement.
- "You want the floating button?" → enable that, and don't use our keyboard
  at all; your own keyboard stays.

### Still to be dictated

- The full list of "many modes of operation" beyond 1a/1b.
- Which additional HumType behaviours are in scope to port (floating-button
  behaviour, auto-stop on silence, volume-key shortcut, text cleanup rules,
  personal dictionary, etc.) — HumType scope to be confirmed item by item.

## 2. Many engines — ambitious, app for everyone

- Not only the three launch engines, but **a lot of them added**:
  - **Whisper stays** (original Whisper engine, via ONNX/Sherpa — see §4)
  - **Telegram tinyasr stays** (current engine)
  - **Parakeet stays** (NVIDIA Parakeet, as used by HumType)
  - plus many more engines/models over time
- Ambition stated plainly: cram in as much as possible so the user can use
  whatever they want.
- **Hard constraint: no gigabyte-bloated app.** Download per-engine/per-model
  payloads only when the user actually needs them.
- **Explicit non-goal: do not build our own in-house unified ML runtime, and
  do not hand-port/tweak every new model ourselves.** Reuse work somebody
  already did (upstream runtimes, published model packages). Thin adapters
  only.

### Reference: Handy (desktop)

- <https://github.com/cjpais/Handy> — desktop app that does what we want,
  for desktop. Pattern to copy, not code to port wholesale.
- Handy ships shared runtimes in the app (Rust backend, `transcribe-cpp`
  GGUF/GGML family, ONNX engines for e.g. Moonshine/SenseVoice/Cohere),
  and downloads **model weights only** (`.bin`/`.gguf`), with a
  `ModelManager` (catalog, resumable downloads, HF-Hub, verification) and
  a `TranscriptionManager`/`EngineSupervisor` wrapping each engine.
  GGUF-family models are auto-detected from the file; other families get
  thin adapters. Even Handy has several engine types — there is no magic
  single runtime, there are **runtime families + thin adapters + downloaded
  weights**.

### Android constraint that shapes everything

- Android 10+ (W^X) will not let an app `dlopen` a `.so` downloaded into app
  storage. Desktop-style "download the runtime later" is therefore not
  available on Android.
- Legal shapes for native code: shipped in the APK, or delivered as an
  installed component (separate engine-pack APK / Play dynamic feature —
  Android itself installs it).
- Consequence agreed below: **ship each shared runtime family once; download
  only model weights.**

## 3. Cutie's proposal — reference, partially adopted

Proposed earlier ("one `AsrEngine` contract; engines as installable modules;
never in base APK; model registry JSON; remote adapters; shared plumbing;
per-module licensing"). Status after discussion:

- **Adopted:** one engine contract, model registry + verified downloads,
  shared plumbing outside engines (audio capture, VAD, permissions, host),
  remote engines behind the same contract, per-module licensing.
- **Not adopted as the default:** engine-pack APKs for everything, and
  "download the runtime on demand." Packs are a last resort only (see §4).
  The owner said this part is "not like that."

## 4. Agreed architecture direction (2026-12-29)

### One unified ONNX engine: Sherpa-ONNX

- **Sherpa-ONNX is THE unified ONNX speech engine.** It is built on top of
  ONNX Runtime (it ships its own), so we do **not** ship regular
  `onnxruntime-android` separately unless a later spike proves a must-have
  model needs it. Shipping both would duplicate the runtime.
- Regular ONNX Runtime alone is just a tensor-graph executor
  (tensors in → tensors out, no speech knowledge). Using it directly forces
  hand-written per-family glue (features, tokenizers, decoders) — exactly
  the porting treadmill being rejected. Sherpa-ONNX implements each family
  once (transducer, CTC, Paraformer, Whisper, Moonshine, SenseVoice,
  Parakeet TDT, Canary, NeMo CTC, FireRed, Qwen3-ASR, GigaAM, Cohere, …,
  62+ published models), plus Silero VAD, punctuation, etc.
- **Rule:** anything published as a Sherpa/ONNX model package whose family
  Sherpa implements works by **downloading files only — zero new native
  code.** The owner never converts models personally; k2-fsa/community
  publish the packages (`encoder.onnx` + `decoder.onnx` + `joiner.onnx` +
  `tokens.txt`, etc. — files must come from the same package version).
  Adding a model in a known family = a registry entry + config.

### The lone exception: tinyasr

- Telegram tinyasr stays, as its own small exception: our prebuilt
  `libtinyasr.so` (6.05 MB, Rust, custom kernels) + downloadable TZF packs.
  It is not ONNX and converting it would be a rewrite; it stays because it
  is tiny, fast, and covers `en/ru/uk` in a 38 MB pack.

### Remote engines

- Cloud engines (Groq/OpenAI/etc.) are just adapters behind the same
  contract: no runtime, no model; the session buffers/uploads audio. Cheap
  to add, no bloat.

### Engine-pack APKs — last resort only

- Only for a proven must-have engine that fits **no** existing runtime
  (not Sherpa/ONNX, not tinyasr, not remote). Do not build a pack system
  upfront for engines nobody has picked yet.

### Resulting stack

```
Murrscribe (Kotlin)
 ├─ IME voice-bar mode ─┐
 └─ Floating mic mode ──┴→ EngineHost (audio, VAD, permissions,
                                     model registry, downloads)
        ├─ SherpaOnnxEngine ── ONNX Runtime inside ──▶ Parakeet, Whisper,
        │              Moonshine, SenseVoice, Zipformer, Canary, … (downloaded)
        ├─ TinyAsrEngine ──────▶ Telegram en/ru/uk pack (the exception)
        └─ RemoteEngine ───────▶ Groq/cloud (no runtime at all)
```

- Base app stays small (tens of MB: Kotlin app + Sherpa-ONNX runtime +
  6 MB tinyasr). Every model is opt-in, downloaded, verifiable, deletable.
  The gigabytes live in models the user chose, never in the APK.
- One Kotlin engine contract (final API to be designed during the rewrite),
  conceptually:

  ```kotlin
  interface AsrEngine {
      val id: String               // "sherpa-onnx", "tinyasr", "remote-groq", …
      suspend fun installModels(models: List<ModelSpec>)  // registry-driven, verified
      fun load(modelPath: String, lang: String): Session  // heavy init off main thread
  }
  interface Session {
      fun push(pcm: FloatArray)    // 16 kHz mono
      suspend fun finish(): Transcript  // app-owned type: text + words + lang
      fun cancel()
  }
  ```

  Streaming-capable engines may emit partials; offline engines buffer until
  `finish()`. Engines never leak their internal formats.
- **Model registry** (JSON, or equivalent): `{id, engine/family, langs,
  size, sha256, urls, files}`. Download on first use, verify SHA-256,
  delete with the model. Reuse the patterns from HumType and Handy
  (`ModelManager`-style resumable/verifiable downloads).
- Shared plumbing stays in the base app, outside engines: audio capture,
  VAD/endpointing, permission flows, and an `EngineHost` doing
  discover → check models → load → session, with timeout + crash isolation
  (a dead engine returns "failed"; the app stays alive).
- Model packages must be checked per model for: Sherpa family support,
  online (streaming) vs offline recognizer, opset/operator support on
  mobile CPU, RAM/size sanity on phones (large models like Qwen3-ASR need
  device gates in the catalog). "Converted to ONNX" alone is not enough —
  the decoder/tokenizer glue is the product, and Sherpa provides it per
  family.

### Licensing (per module, clean boundaries)

- tinyasr pack is GPLv3 → isolated in its own `.so`/adapter.
- Sherpa-ONNX is Apache-2.0 (notices to ship); model weights keep their own
  terms (e.g. NVIDIA Parakeet weights CC BY 4.0, Whisper weights per their
  terms) — weights are downloaded, never in the APK.
- HumType is MIT (app source; Sherpa-ONNX/ONNX Runtime/Kotlin retain their
  terms; see `docs/MODEL.md` there). Any HumType code ported must keep
  notices.

## 5. Open questions / spikes (planning stage, not started)

1. Owner to finish dictating the wishlist (modes list, model wish list,
   HumType feature scope) — this file is the living record until then.
2. Spike (when approved): Sherpa-ONNX Android AAR size/version and
   Parakeet + Whisper packages on Pixel 7a; confirm Sherpa's Whisper
   packages can replace the original Whisper+ ONNX Runtime glue.
3. Initial model catalog: which Sherpa packages launch (sizes, languages,
   RAM), starting from Parakeet + Whisper + tinyasr `en/ru/uk`.
4. Final Kotlin `AsrEngine` API shape and `EngineHost` design during the
   Kotlin rewrite; how IME mode and floating-mic mode share one host.

## 6. HumType feature decisions & future wants (owner update, 2026-12-29)

Correction to §1/§5 framing: the "must-have / phase 2 / skip" tiering of
HumType features was the **assistant's advice, not owner decisions**, and two
of its assumptions are hereby withdrawn by their author:

- "English-only" was only a description of what HumType's existing
  `local-voice-text` rules do today — never an owner decision for Murrscribe.
- "Telegram `en/ru/uk` pack" is only the currently-working tinyasr pack —
  never the language universe for the future app.

The assistant's proposed must-haves (floating-button polish,
insert-at-cursor behaviour, safety hiding in sensitive fields/apps, saved
recording rescue, show-original-wording, personal dictionary,
`local-voice-text` cleanup, HumType accessibility extras, setup discipline)
are **proposed, awaiting owner confirmation item by item**. The decisions
below are the owner's.

### Rejected / not wanted (owner decision)

- **Shared dictionary** (private-HTTPS synced dictionary): **No** — not
  wanted (owner: unsure, rejected for now; revisit only if owner raises it).
- **Curated app lists / per-app Casual/Formal/Raw auto-style** for chat/code
  apps: **No.**
- **Spoken punctuation commands** ("comma" / "period" spoken aloud to insert
  punctuation): **No.**
- **Meetings** (meeting recording/transcription features): **No** — out of
  scope.

### Future want 1 — user picks languages; app downloads what's needed

- **Languages are user-specified.** The user picks their languages; the app
  downloads the necessary parts for exactly those languages from the model
  registry (engine/model packs covering the chosen languages, plus any
  language files/tokens and, where they exist for that language,
  language-specific text-processing parts).
- Design principle: the registry is indexed/filterable by language; every
  model/package declares the languages it covers. The current tinyasr
  `en/ru/uk` pack is one catalog exemplar, already working — not a
  hard-coded limit.
- Text cleanup follows the same principle: language-specific, selected by
  the user's chosen language(s). Where no rules exist for a language yet,
  that language gets raw/dictionary behaviour — English rules must never be
  applied blindly to other languages.

### Future want 2 — small-model text post-processing (after the base works)

- **Explicitly future: after the base is working** (Kotlin rewrite, both
  modes, launch engines). Not base scope unless the owner promotes it.
- Post-process the finished transcript text with a **very small model**, as
  a one-off operation per dictation (not streaming).
- Either form is acceptable to the owner: a **local model run on the same
  ONNX Runtime / Sherpa-ONNX stack** already in the app, or a **remote
  service at any endpoint the user wants**.
- **User-configurable:** prompt, model, endpoint (remote), and parameters —
  because it is a one-off operation, the user can just set prompt + model +
  parameters.
- Implication: text post-processing is its own configurable stage/adapter
  after ASR and before insertion, with the original wording kept accessible.
  This supersedes the assistant's earlier "skip LLM correction" advice as a
  *future desire*; its default on/off behaviour is for the owner to decide
  later. A remote endpoint is only ever used at the user's explicit choice.

### Future want 3 (owner items 5–6) — UI translations: the 6 UN languages

- Owner item 5: **translations for 6 popular languages included in app** —
  confirmed by the owner: **this is for the UI**, bundled inside the app
  (not downloaded), covering all UI (setup, settings, IME, floating button),
  with English as fallback for anything untranslated.
- Owner item 6 specifies which six: **the UN languages** — the six official
  UN languages: Arabic, Chinese, English, French, Russian, Spanish.
- **Implemented (2026-12-29):** all user-facing strings extracted to
  resources (`values/strings.xml` + `values-ar/-zh/-fr/-ru/-es`, plus
  feature-module strings for floating notes), format/plural-aware,
  language names now display in the UI locale, Arabic RTL spot-checked.
  Developer diagnostics remain English-labelled templates.

### Future want 4 — spoken languages: whatever the model catalog supports

- For actual spoken/dictated languages the owner wants **all of them that
  models support** — there is no fixed short list in the app. Navigation
  principle (owner's words, paraphrased): the user specifies the language
  they want, and the **models index/catalog shows which languages each
  model supports**; the app downloads accordingly.
- Example given by the owner: Parakeet exists as an **English-only version**
  and as a **unified version**, and which one applies depends on the
  language the user picked — so model *variants* must be catalog entries
  with their own language coverage, not one name per engine.
- Open design point (owner: "need to think about it"): how the catalog
  presents engine × variant × language choices without overwhelming the
  user. No decision recorded yet beyond the principle above.

### Future want 5 — independent language detector before the ASR model

- Possibly (owner wording: "possibly one would want"): a **small,
  independent language-detection model** that runs **before** handing audio
  to the ASR model, so the app does not rely on the ASR model's own
  language recognition.
- Motivating failure (owner's example): Whisper mis-detects the owner's
  English spoken with a Ukrainian accent as Ukrainian and produces garbled
  Ukrainian words. An independent detector (with the detected language then
  forced/selected for the ASR model) avoids that failure mode.
- Design TBD: detector model choice (Sherpa-ONNX also ships spoken-language
  identification models — reuse upstream, per §2 non-goal), behaviour when
  detection disagrees with the user's picked language, and user override.

## 7. Proposed architecture — awaiting swarm validation & owner approval

> Status: **proposal by the assistant (2026-12-29), not an owner decision.**
> A four-agent read-only swarm (current-codebase audit, HumType architecture,
> Sherpa-ONNX Android research, independent critique) was launched to
> validate/challenge it. Amend this section with swarm findings, then owner
> approval, before any implementation.

One-sentence shape: **two front doors, one brain, one pipeline,
interchangeable sinks.**

```
┌─ IME voice-bar service ──────┐
├─ Floating button + A11y svc ─┤→ DictationController → Audio/VAD/LID
└─ Main/Setup/Settings (UI) ───┘            │
                                            ├→ SherpaOnnxEngine (Parakeet, Whisper, …)
                                            ├→ TinyAsrEngine    (en/ru/uk pack)
                                            └→ RemoteEngine     (cloud, later)
                                                     │ Transcript
                                            TextPipeline (cleanup → future small-model post-process)
                                                     │
                              ┌──────────────────────┴──────────────────────┐
                              ↓ IME sink                                    ↓ Accessibility sink
                        commitText()                                insert / copy at cursor
```

- **Front doors (thin, no ASR logic):** `MurrscribeInputMethodService`
  (voice bar; user enables/selects it in Android settings); floating mode =
  overlay-button service (draws mic, tap/drag) cooperating with an
  Accessibility service (focused field, insertion, volume-key shortcuts,
  hiding in sensitive fields/apps); Main/Setup/Settings UI (Compose for app
  screens; IME bar and overlay button stay lightweight traditional Views so
  they remain fast inside other apps' windows).
- **One brain (`:core`, pure Kotlin, no Android deps):**
  `DictationController` state machine (Idle → Listening → Processing →
  Inserting, one-active-session mutex so the mic can never record twice),
  `EngineHost` (discover → check models → load → session, timeout/crash
  isolation), `AudioPipeline` (recorder, Silero VAD/endpointing),
  `LanguageRouter` (user-picked languages + optional independent LID →
  forced language/model variant), `ModelManager` (language-indexed
  registry: download, SHA-verify, store, delete), `TextPipeline`
  (per-language cleanup/dictionary → future configurable small-model
  post-processor → insertion formatting: spacing, single-line handling,
  never Send). Core depends only on interfaces (`AsrEngine`, `TextSink`,
  `LanguageDetector`, `TextPostProcessor`) and is JVM-unit-testable with
  fakes.
- **Engines as adapters by runtime family:** `:engine-sherpa` (Sherpa-ONNX:
  Parakeet, Whisper, … — new model in a known family = catalog config),
  `:engine-tinyasr` (existing JNI `.so`, GPL-isolated), `:engine-remote`
  (cloud ASR; later the remote text post-processor endpoint), `:text-rules`
  (Rust `local-voice-text` JNI bridge, language-scoped), `:app` (entry
  points, Compose UI, manual DI `AppContainer`, UN-language resources).
  Dependency rule: `:app` → `:core` + engines; engines → `:core`;
  `:core` → nothing Android.
- **Parallel-mode niceties:** both modes may be enabled at once; the
  floating button hides itself while Murrscribe's own IME voice-bar is on
  screen (no duplicate mics); both doors call the controller with a source
  tag and observe the same state.
- **Build order in the rewrite:** (1) skeleton modules + contract + fake
  engine, IME bar end-to-end with fake text; (2) tinyasr adapter (reuse the
  proven native build) → real dictation; (3) floating mic + Accessibility
  through the same controller/sinks; (4) Sherpa adapter with Parakeet +
  Whisper catalog downloads; (5) language picker + LID + per-language text
  rules; (6) future small-model post-processing stage.

### Swarm validation outcome (2026-12-29) — revised proposal v2

Four read-only scouts reported: (1) architecture critique, (2) HumType
architecture map (`murdawkmedia/HumType@c520d143`), (3) current-codebase
audit, (4) Sherpa-ONNX Android research. Consensus: keep *two thin doors,
one pipeline, swappable engines/sinks*; the hard problems are **process
topology, microphone foreground-service rules, and native-crash isolation**,
not module boundaries. Revisions to the proposal above:

**Process & session topology (decide by spike, not assumption)**

- Single process for v1 (IME, AccessibilityService, floating UI, and app UI
  share it, as both HumType and current Murrscribe already do). In-process
  "crash isolation" is illusory — a native segfault kills the keyboard too.
  Accept that honestly for v1, spike the crash impact, and design for a
  separate engine process later only if crash data demands it.
- Doors are asymmetric: the **IME door hosts its session in-process** (no
  FGS ceremony); the **floating door gets a CaptureService-like microphone
  FGS host** (HumType-proven shape). Whether an FGS can be started
  acceptably from an overlay tap on API 34–36 (Pixel + Samsung) is spike #1.
  Both doors share one process-scoped coordinator (owned by the app graph,
  **not** static globals à la HumType's `VoiceController`), one active
  session, one model owner — otherwise a 640 MiB model double-loads and the
  mic contends. (Current-codebase proof this matters: today's static
  `RecordBuffer` clobbers across doors already.)
- Sessions bind to a **target fingerprint** (package + window/editor info +
  generation), cancel on target change, revalidate immediately before
  insert, and spend exactly one insertion attempt (HumType's
  `DestinationGuard` semantics — copy these semantics, not its monoliths).
  Ranked insertion sinks with an explicit result: IME `commitText` →
  AccessibilityInputConnection `commitText` (HumType's fake-IME trick) →
  paste → copyable panel. Refuse/warn in password/PIN/sensitive fields.
- Mic ownership is single and fail-fast ("mic busy"), no audio-focus gain
  (don't duck the user's music to record).

**Modules: 6 → 3**

```
:app      manifest, manual DI (AppGraph), Compose Main/Setup/Settings,
          doors/ (IME service, floating+a11y), sinks/, downloads/
:core     pure Kotlin, JVM-tested: contracts (AsrEngine, AudioSource,
          TextSink, LanguageDetector, TextPostProcessor), coordinator +
          state machine, audio/text pipelines, catalog descriptor types
:engines  Android library: sherpa/, tinyasr/, remote/ adapters; AAR + jniLibs
```

Package boundaries inside `:app`/`:core`, not just Gradle modules, carry
the discipline. Gradle hygiene is not legal isolation: tinyasr GPL posture
is a spike/legal decision (the fork is GPLv3 already — module or not, get
it documented), not a module-boundary consequence.

**Text rules: Kotlin-first recommendation (owner to confirm)**

- HumType's Rust `local-voice-text` JNI shape is proven (UTF-8 bytes in/out,
  null-on-failure, panic hook, fallback to original), but it is
  English-only with **no language parameter anywhere**, and its build
  assumes a sibling clone + Linux NDK path. Since Murrscribe needs
  per-language rules anyway (owner's correction, §6), the swarm-recommended
  v1 is: **port the needed rules to pure Kotlin in `:core`** (JVM-testable,
  parameterised by language, reusing HumType's test corpus as the spec),
  behind the same `TextPipeline` seam the Rust bridge could later fill if
  benchmarks ever justify it. Owner wrote the Rust library — this
  recommendation is expressly subject to owner override.

**Sherpa-ONNX facts (pin deliberately, spike on Pixel 7a)**

- One vendored, checksum-pinned AAR via an explicit fetch script in
  HumType's style (never a moving JitPack coordinate); the AAR already
  contains `libonnxruntime.so` per ABI. **Never add regular
  `onnxruntime-android`** — same-named `.so` collision/duplicate runtime.
  HumType pins v1.13.8 (50.1 MB); latest research saw v2.0.4 (58.1 MB,
  static-link variant 42.1 MB) — spike chooses and pins one deliberately.
- One adapter **per Sherpa config shape**, not per model name: transducer
  3-file (Parakeet/Zipformer), Whisper 2-file, Moonshine (4-file v1 /
  merged v2), single-file (SenseVoice/Paraformer/CTC), Canary 2-file.
  Catalog descriptors (Handy's lesson) carry: family/shape, file
  roles+SHA-256+size, precision, languages, streaming?, timestamps?,
  self-language-detect?, minRam/device tier, licence, role
  (`asr|langid|vad`). Validate all files+hashes *before* ever constructing
  a recognizer (native failure is a generic throw).
- Sizes/RAM gate the catalog: Parakeet 0.6B int8 ≈ 661–672 MB on disk,
  plausibly ~1 GB resident → **high-end opt-in pack, not the default phone
  pack** (owner wants Parakeet present — present, gated). Phone-safe launch
  candidates are far smaller: Whisper tiny.en ≈ 104 MB, base.en ≈ 161 MB,
  Moonshine-tiny ≈ 124 MB, streaming Zipformer ≈ 73 MB, tinyasr pack 38 MB.
- Offline families (Parakeet/Whisper/Moonshine/SenseVoice/Canary) map to
  the contract as: buffer PCM16 → float `/32768` → one stream →
  `acceptWaveform(16000)` → `decode` → `getResult`. `Transcript` words are
  *derived* from tokens+timestamps (Sherpa emits tokens, not words;
  Whisper timestamps are opt-in) and must tolerate absence. All native calls
  confined to one owned worker thread per engine; explicit `release()`.
  One resident model (LRU=1), preload on IME-first-show/foreground, with a
  persisted engine-health record (repeated native crashes → quarantine +
  offer fallback engine).
- VAD: no neural VAD in v1 by default. Start from audio-source endpointing
  (HumType's `StopTail` peak heuristic is proven; current code's dual
  WebRTC+tinyasr-Silero setup is evidence against accidental duplication).
  Sherpa's Silero `Vad` (0.64 MB model, raise its 5 s `maxSpeechDuration`
  default) sits behind the `AudioSource` seam if measurements demand it;
  tinyasr keeps its internal Silero inside its own engine.

**Language detection: future/experimental, evidence-gated (owner's #5 stands)**

- Sherpa LID exists but is Whisper-encoder-based only (~104 MB int8 pair
  standalone; free only if a multilingual Whisper pack is already
  downloaded, and even then a second native instance in RAM), returns a
  bare language string — **no confidence**. Critic: LID on 1–2 s utterances
  is unreliable. v1 therefore uses the owner's user-specified
  language→engine/model mapping; the independent-detector stage stays a
  future item to be proven by a spike on real samples (starting with the
  owner's Ukrainian-accented-English Whisper failure case) before it may
  override the user's pick.

**Current-codebase reuse/discard (audit)**

- Reuse: tinyasr native stack verbatim (`tinyasr_jni.c`, prebuilt `.so`,
  build script — warning: JNI symbols are FQCN-bound; keep
  `com.murrscribe.asr.TinyAsr` name or edit shim + relink), `TinyAsr`
  logic (`sanitizeLanguage`, word-JSON, thread-confinement contract),
  Recorder parameters, `SetupActivity` tmp-then-rename install pattern
  (add HumType-grade SHA/resume/staging), IME lifecycle lessons (lazy init,
  `TYPE_NULL` teardown, idempotent owner-managed init/unload — today's
  unload-during-transcribe is unguarded).
- Discard: duplicated per-door wiring and timers, static `RecordBuffer`,
  never-stopped threads, `Recorder.stop()` hang path, latched
  `modelLoadFailed`, dead OpenCC/`zh` code, unused Guava, fake translate,
  hand-synced dual-language prefs (needs a DataStore migration covering
  the legacy keys incl. their inconsistent casing).
- Storage decision needed: today models live in **external** files dir;
  HumType uses internal `noBackupFilesDir`. Rewriting in place under the
  same `com.murrscribe` id implies a migration (or a fresh 38 MB+ download
  per user) — decide explicitly; exclude models/recordings/history from
  Auto Backup either way.

**Catalog & persistence**

- Bundled catalog JSON v1 with immutable pinned URLs/revisions + per-file
  SHA-256 (HumType `ModelManifest` style); remote catalog refresh only
  later, Ed25519-signed with monotonic versions. Downloads via WorkManager
  into versioned dirs (`modelId@version`, tmp+rename, `.ready` marker
  last), quota checks, eviction of unused models — a multilingual catalog
  becomes gigabytes if nothing is ever deleted.
- DataStore for settings/setup progress/per-language engine choice/engine
  health. Sessions never auto-resume after process death into a new field;
  at most a completed-but-uninserted transcript persists briefly with its
  target fingerprint + TTL. Saved recordings: opt-in, internal storage,
  TTL auto-delete (HumType's newest-5 + per-append-header `recovery.wav`
  contract is the copyable shape).
- Testing seams are architectural, not afterthoughts: injectable
  `AudioSource` (WAV loopback) so the whole pipeline runs without a mic;
  JVM tests for `:core`; fake-engine instrumentation for IME/a11y doors
  (flaky — budget a small curated device matrix); TalkBack pass including
  the overlay bubble. UN-6 UI translations incl. **Arabic RTL layout
  checks for IME bar/overlay early**.

**Revised build order (spike-led)**

0. Spikes: FGS-mic start from overlay tap (API 34–36); native-crash effect
   on the IME; Sherpa load time/RAM on Pixel 7a (one phone-safe pack +
   Parakeet); a11y insertion across ~5–10 real apps; GPL posture decision;
   (later, evidence-gated) LID on the owner's accent case.
1. Skeleton: 3 modules, fake engine + WAV audio source, IME door with
   guarded `commitText`, DataStore settings, JVM tests.
2. tinyasr adapter in `:engines` (reuse proven stack), word timings
   preserved, engine-health fallback.
3. Floating door: capture FGS host, bubble hosted by the Accessibility
   service (HumType shape), permission wizard, DestinationGuard, ranked
   sinks, sensitive-field hiding.
4. Sherpa adapter per config shape + ModelManager/WorkManager for one
   phone-safe model; Parakeet catalogued as gated opt-in; manual
   language→model mapping.
5. TextPipeline (Kotlin rules per language), personal dictionary,
   show-original, saved recordings; UN-6 translations.
6. Future, gated on evidence: independent LID, small-model text
   post-processing (local ONNX or user remote endpoint), remote ASR,
   signed catalog refresh, separate engine process if crash data demands.

## 8. Owner decisions on the swarm call-points (2026-12-29) — BUILD GO

1. **More modules — yes.** Owner overrules the critic's 6→3 simplification:
   the better the separation, the easier expansion is. Goal: provide more
   for people; if a user/developer wants a custom agent, custom model, or
   custom anything later, adding it should be easy. A second research pass
   over features/functionality is planned later. → Scaffold with *more*,
   small, well-separated modules from day one.
2. **Kotlin-first text rules — yes.** Correction recorded: the owner did
   **not** write the Rust `local-voice-text` library (assistant's earlier
   "you wrote it / you own it" claim withdrawn). Text rules start in Kotlin;
   the tinyasr native code is imported into its own custom-engine module.
3. **Models separate from the app; default engine = Telegram tinyasr**
   (owner assumption confirmed as the working default). All model weights
   live outside the APK in model storage; tinyasr is the default, other
   engines (incl. gated Parakeet) are opt-in downloads.
4. **Language detector: keep as a pluggable option** - enable/disable at
   will; the owner wants the *best* detector available, choice TBD by spike
   evidence, not locked to Sherpa's Whisper-based LID.
   **Implemented v1 (2026-12-29):** Settings → Detect spoken language
   (default off) + choice: Telegram auto-switch (native multi-lang pass,
   default) or Sherpa Whisper LID (reuses an installed multilingual Whisper
   pack). Dedicated Telegram TinyLID needs a native-lib rebuild (upstream
   `tinylid.h`, not in pinned v7) — backlog spike. Full donor-settings
   audit: `docs/SETTINGS_INVENTORY.md`.

**Build instruction (owner, 2026-12-29):** "lets go building … start
organizing straight away." Constraints from the owner:

- Build in a **separate new folder/package** — do not modify the current
  working Java/tmp app in place; it stays as the proven baseline/reference.
- **Publish-ready**: structure, licence, and README clean enough to publish
  to GitHub later (after the owner tests everything). No remote/push until
  the owner says so.
- Start with the module organization (this is the "organizing straight
  away" step), then build order per §7 revised proposal, spike items first
  where they gate design.

**Remote catalog index (owner, 2026-12-29):** "I'm able to update the index
on Git and the app would be able to read from that." **Implemented:** the
Setup screen fetches `catalog.json` from this repo (raw GitHub URL in
`RemoteCatalog.INDEX_URL`), validates it fully, caches it, and rebuilds the
model list in place — new/changed packs reach installed phones with a plain
`git push`, no app update. Bundled `DefaultCatalog` remains the offline
fallback; any fetch/parse failure keeps the cached/bundled index untouched.
Edit workflow + format: `docs/CATALOG_INDEX.md`; regenerate the index with
`scripts/gen_catalog_index.py` after editing `DefaultCatalog.kt`.

**Family-section model select (owner, 2026-12-29):** model list grouped by
family sections (Telegram tinyasr, then one Sherpa-ONNX section per family)
with a rich catalog (74 packs: Telegram's full 38-pack .tzf shelf plus
36 Sherpa packs — Whisper ladder, Moonshine, SenseVoice,
Paraformer, Dolphin, Zipformer/TinyASR-Zipformer, NeMo/Parakeet, GigaAM,
Canary, Cohere) — "as rich as Handy". Streaming-only Sherpa repos excluded
(adapter is offline-only); FireRed awaits an official Sherpa pack.

## References

- HumType: <https://github.com/murdawkmedia/HumType> (Android, floating mic +
  Accessibility, Parakeet via Sherpa-ONNX, `local-voice-text` Rust cleanup)
- Handy: <https://github.com/cjpais/Handy> (desktop reference pattern:
  shared runtimes shipped, weights downloaded, engine supervisor)
- Sherpa-ONNX: <https://github.com/k2-fsa/sherpa-onnx> (speech runtime on
  ONNX Runtime; Android/iOS/desktop; ASR/VAD/TTS model zoo)
- ONNX Runtime: <https://onnxruntime.ai> (generic graph executor underneath
  Sherpa — not shipped separately)
- tinyasr: Telegram's engine, pinned revision
  `5144cc9dc6251fc6f451d59f3431e1664ab07fc3` (see
  `scripts/build_tinyasr.ps1`)

---

## Remaining / backlog (snapshot 2026-12-29, end of day)

**Device verification still owed (owner thumbs):**
- Floating bubble in Telegram after the async-landing poll fix (expect a
  single insertion, no clipboard toast; Settings SearchView paste fallback
  is expected there)
- Russian/Ukrainian dictation explicitly; airplane-mode dictation
- Sherpa pack on device (download e.g. Whisper tiny.en or Moonshine tiny
  in Setup, dictate; INTERNET permission bug fixed 2026-12-29 unblocks this)
- Detector tests: Telegram auto-switch (RU phrase with EN picked) ·
  Sherpa LID (needs a multilingual Whisper pack installed)
- Floating quiet-stop + auto-insert-off physical tests; hold-gesture feel
  test with a real finger (80dp cancel pull may want tuning)

**Engineering backlog:**
- Telegram TinyLID native spike: rebuild `libtinyasr` from newer upstream
  (`include/tinylid.h`, 78 languages) — bigger task, version-check first
- FAIL_CASES 001 follow-ups: always-on vs retry-only normalization decision;
  peak-amplitude logging beside RMS
- Settings UI for existing engine-side prefs: bubble size/opacity (service
  already reads them), steady-taps, volume-key shortcut service,
  Bluetooth-mic routing, zh simplified conversion, backtrack rules
- Remote-engine settings UI (endpoint/key/model); small-model text
  post-processing stage (future want 2, §6) — local ONNX or user endpoint
- Signed/monotonic catalog index (current: unsigned HTTPS raw + validation);
  WorkManager downloads; quota/eviction for downloaded packs
- Separate engine process spike (single-process v1 accepted; crash data decides)
- FireRed pack when an official Sherpa-ONNX package appears
- Storage decision: models in external files dir (legacy-compatible) vs
  internal no-backup — explicit migration if ever changed
- Second research pass for extra functionality (owner-planned, §8.1)
- **GitHub publication**: both repos still have no remote; user publishes
  after device tests — then set real `RemoteCatalog.INDEX_URL` owner/repo
- Logo/mascot (owner figuring it out)
