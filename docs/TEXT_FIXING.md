# AI text fixing (post-transcription)

Opt-in stage that runs **after** ASR and after the deterministic
Kotlin cleanup rules (`:text-rules`): the finished transcript is sent
to a chat model that fixes punctuation, casing, spacing, filler
repetitions and obvious recognition errors — same language, meaning
preserved. **Off by default.** The untouched engine output always
remains in `Transcript.rawText`; any failure keeps the previous
wording, so dictation is never lost because fixing failed.

This is the remote lane of the long-planned small-model
post-processing stage (see `docs/EXPANSION_WISHLIST.md` §6 future
want 2 and the 2026-12-30 text-polish research). It sits behind the
same `TextPostProcessor` seam, so a future on-device llama.cpp lane
(# deferred, ≤1 GB RAM law) plugs in beside it without pipeline
changes. A LAN server (Ollama, llama.cpp server, …) already works
today through the same settings — that is the "Local / LAN server"
quick-fill preset.

## Settings (Settings → AI TEXT FIXING)

One unified OpenAI-compatible endpoint, three fields:

| Field | Meaning |
|---|---|
| **Base URL** | API root, e.g. `https://openrouter.ai/api/v1`. Trailing slashes and pasted full endpoints (`…/chat/completions`, `…/audio/transcriptions`, `…/models`) are normalised. |
| **API key** | Bearer key, stored only in this app's on-device prefs. Blank = no auth header (local/LAN servers). |
| **Model ID** | Any model id the endpoint offers. Type it, or use **Fetch model list**. |
| **Fixing instructions (prompt)** | Multi-line editor. Blank = the built-in default prompt (shown greyed in the field). Typed text replaces it wholesale as the system prompt. |
| **Disable model reasoning** (default on) | OpenRouter only: sends `reasoning: {effort: "none", exclude: true}`. Live-probed 2026-12-31 on `nvidia/nemotron-3.5-lightning`: **0 reasoning tokens, ~1 s, ~$0.00001** per sentence vs 956–3,566 reasoning tokens, 2–16 s, ~$0.0002–0.0004 with reasoning on (`effort: "low"` and `reasoning.max_tokens` caps were measured and *ignored* by that provider/model — only `none` worked). Trade-off: no-think outputs are lazier (occasionally drop a filler-adjacent word). Non-OpenRouter endpoints never see the field. |

Plus three one-tap helpers:

- **Quick-fill base URL** — pick OpenRouter / OpenAI / Groq / Local
  (LAN) server; fills base URL + a starter model. The key is never
  filled for you.
- **Fetch model list** — `GET {base}/models` (Bearer if a key is
  set), then pick from the returned ids in a dialog (current model
  pre-checked). Custom ids typed into the Model field always work.
- **Try it on a sample** — sends one sample sentence through the
  fixer and shows before/after. Works while fixing is off; nothing
  is dictated.

Requests: `POST {base}/chat/completions` with a minimal body
(`model` + system/user messages only — no temperature etc., for
maximum provider compatibility), 30 s timeout, text-only. Only the
finished transcript text leaves the phone, only when fixing is on.

## Guardrails (decline-to-fix cases)

Output is inserted only if it passes `RemoteTextFixer` checks;
otherwise the pre-fix wording is used:

- blank output → keep input
- markdown fences / wrapping quotes stripped first
- for inputs ≥ 40 chars, output/input length ratio must stay within
  0.5–1.8 (no summarising, no explosions)
- the digit sequence of the input must survive verbatim (no lost or
  invented numbers)
- HTTP/network errors throw inside the stage; the coordinator's
  per-stage fallback keeps the previous wording

Pipeline order in `AppGraph.coordinatorFor`:
Kotlin cleanup rules (if enabled) → AI fixer (if enabled +
configured) → insertion sinks. The fixer stage is wrapped in a
logging decorator (`MurrGraph`: `textfix ok/failed … inLen/outLen/
changed/ms`, never text content) so its behaviour is diagnosable
from logcat — added 2026-12-31 after the owner asked "is it even
working?" and the silent composite fallback made that unanswerable.

## Code map

| File | Role |
|---|---|
| `engine-remote/…/RemoteTextFixer.kt` | `TextFixConfig` (base normalisation/ready check), `TextFixPresets`, `RemoteTextFixer : TextPostProcessor` (request build, response parse, sanitize, guardrails, `fetchModels`) |
| `core/…/Ports.kt` | `CompositeTextPostProcessor` (ordered chain, per-stage fallback) |
| `app/…/AppGraph.kt` | `fix_*` prefs, `textFixConfig()/textFixReady()`, chain wiring in `coordinatorFor` |
| `app/…/SettingsActivity.kt` | AI TEXT FIXING section (switch, quick-fill dialog, base/key/model fields, prompt editor, fetch-models dialog, sample test) |

## Verification

- Unit/mock: `RemoteTextFixerTest` (13) — base normalisation, prompt
  default/override, request shape, string/array content parsing,
  model-list parsing, fence/quote sanitising, digit+length
  guardrails, end-to-end fix + `fetchModels` against localhost
  mocks, 401-without-key-leak.
  `CompositeTextPostProcessorTest` (2) — ordering + per-stage
  fallback. Suite: `:core:test :engine-remote:test` green.
- Live (2026-12-31, maintainer's OpenRouter key in gitignored
  `.env`): preset-suggested model `openai/gpt-4o-mini` returned
  HTTP 200 for the fixer's exact request shape.
- On-device (Pixel 7a, 2026-12-31): Settings section renders with
  toggle/prompt editor; **Fetch model list** returned the live
  OpenRouter catalog into the picker (current model checked);
  **Quick-fill** filled base+starter model; **Try it on a sample**
  fixed `"um hello uh this is teh test and the the model shoud fix
  this"` → `"Hello, this is the test, and the model should fix
  this."` on-device.
