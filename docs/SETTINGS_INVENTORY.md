# Settings inventory — what the donor apps have, what we adopted

Owner ask (2026-12-29): a real Settings page; language-detector enable +
choice (Telegram default, other HF options checked); VAD sensitivity;
and a settings audit of the two apps Murrscribe is built from
(Whisper+ `whisperIMEplus` and HumType).

## Whisper+ (`SettingsActivity.java` + prefs)

| Setting | Key / range | Verdict |
| --- | --- | --- |
| Language preset slots 1/2 + selected | `language1/2`, `langSelected` | **Rejected** — owner retired 1/2 slots for the single EN picker (kept) |
| Recognition-service language | `recognitionServiceLanguage` | **Rejected** — legacy ASR-service door, not ours |
| Simplified Chinese conversion | `simpleChinese` (+ service twin) | **Deferred** — only relevant with zh packs; revisit with zh text rules |
| Bluetooth microphone | `bluetooth` (Recorder SCO routing) | **Deferred** — needs `AudioManager` communication-device routing + device test with real BT kit; backlog |
| Minimum silence slider | `silenceDurationMs` 0–3000, default 800 | **Adopted** — Settings → Keyboard silence auto-stop (0.9s default = our prior hardcoded value) |
| Auto/manual IME mode | `imeModeAuto` (bar A toggle) | Already in bar; not duplicated in Settings |

## HumType (`MainActivity` settings cards + `VoiceController` prefs)

| Setting | Where | Verdict |
| --- | --- | --- |
| Dictation style Auto/Formal/Casual/Raw | Writing card | **Rejected** — owner rejected per-app styles |
| Clean up speech (fillers, amounts, dates, lists) | Writing toggle → `cleanupLevel` | **Adopted (part)** — our hesitation cleanup toggle; amounts/dates/lists are text-rules roadmap |
| Undo spoken corrections (backtrack) | Writing toggle | **Deferred** — needs backtrack rules in text-rules (tested separately) |
| Spoken punctuation ("comma" → ",") | Writing toggle | **Rejected** — owner rejected spoken punctuation |
| Personal + shared dictionary | Dictionary card | **Rejected** — owner rejected shared dictionary months ago |
| Floating button size (S/M/L/XL) | Floating button card | **Deferred** — our bubble is a HumType-exact 60dp port; scaling touches gesture math, needs its own careful pass |
| Floating button opacity 60/80/100% | Floating button card | **Deferred** — same pass as size |
| Stop when you go quiet (Off/3s/6s) | Easier card → `stopAfterQuiet` | **Adopted** — Settings → Floating mic quiet stop (watchdog in capture service) |
| Ignore shaky taps ("steady") | Easier toggle | **Deferred** — gesture-classifier change; port when bubble work next touched |
| Start without button (a11y shortcut) | Easier row | **Deferred** — needs a shortcut service declaration; backlog |
| Problem log toggle + view/share | Log card | **Adopted (lite)** — logcat tags (`MurrCap`, `MurrBubble`, …) already serve this; in-app log viewer is backlog |
| Auto-insert vs offer | (HumType default behavior) | **Adopted as setting** — Settings → Auto-insert at cursor (default on, owner requirement) |

## Language detection (owner requirements, implemented v1)

Settings → **Detect spoken language** (master switch, default off) +
choice, Telegram first:

1. **Telegram auto-switch (default)** — tinyasr's native multi-language
   mode: every language in the pack runs a full pass, the surest wins,
   `tinyasr_file_lang` reports it. Wired through `TinyAsr.transcribe`
   (comma list pass-through) — works today with our pinned lib v7.
   *Not* the same as Telegram's `TinyLID` (`models/tinylid.bin.gz`,
   78 languages, 4-bit Whisper-tiny encoder, ~4 MiB): upstream tinyasr
   ships it with its own `include/tinylid.h` C API, but our pinned
   `.so` (v7, commit `5144cc9`) contains no TinyLID symbols. Using the
   dedicated model means rebuilding the native lib from newer upstream
   — separate spike, backlog.
2. **Sherpa Whisper LID** — Sherpa-ONNX `SpokenLanguageIdentification`
   reuses an installed multilingual Whisper pack's encoder+decoder
   (published pattern; tiny/base/small/medium all qualify, smallest
   installed wins). No extra download. Implemented in
   `SherpaLanguageDetector`.
3. Other HF options checked and **not** adopted now: pruned 10-language
   `whisper-tiny-lid` ONNX exports (third-party, sherpa-packaged —
   viable future pack), MMS-LID (gated, non-ONNX adapters), SpeechBrain
   ECAPA (community ONNX exports vary). Sherpa's own docs confirm the
   Whisper-reuse path above is the supported one.

Detection failure (no pack, no signal) always falls back to the user's
selected language — never blocks dictation.

## VAD sensitivity

Settings → Low/Normal/High tunes the **short-utterance rescue**
(speech-energy threshold, trim peak, gain target/cap — the FAIL_CASES
001 machinery). It cannot tune tinyasr's per-pack baked-in Silero
thresholds (`vad_on`/`vad_off` live in each `.tzf`); the UI copy says so.
