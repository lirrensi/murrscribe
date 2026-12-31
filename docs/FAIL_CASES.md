# Fail cases — documented bugs, evidence, and status

Living record of real failures seen on device, with log evidence. Entries
are appended, not rewritten; a case's "root cause" section reflects the
best current understanding and is corrected when evidence changes.

---

## Case 001 — Intermittent "No speech heard" on ~1 s utterances

- **Date:** 2026-12-29
- **Device:** Pixel 7a (`lynx`), arm64-v8a
- **Status:** **Mitigated** — user-confirmed working after fixes
  (`9f6a545`, `6ce50d1`). Sensitivity tuning remains an open follow-up.
- **Severity:** high — core function (dictate a short phrase) failed
  intermittently with no user-visible difference in how it was spoken.

### Symptom

Press-and-hold the mic, speak a short phrase (~1 s) at normal volume,
release → status shows **"No speech heard"**, nothing inserted.
Longer utterances (a full sentence over several seconds) worked reliably.
The owner confirms: **he was not speaking quietly** — the same volume he
always uses, which works in the old Whisper+ app and on long utterances
in this app. This case must not be recorded as a user-volume problem.

### Evidence (on-device `MurrIME` logs, same session, same voice)

| Duration | Peak window RMS | Speech seen (app gate) | tinyasr result |
|---|---|---|---|
| 960 ms | 0.028 | yes | **0 chars** |
| 1216 ms | 0.029 | yes | **0 chars** (trimmed retry also 0) |
| 1664 ms | 0.016 | no (below app's 0.02 gate) | **0 chars** |
| 1024 ms | 0.027 | yes | 18 chars ✅ |
| 19,968 ms | 0.041 | yes | 62 chars ✅ |

Capture itself was healthy in every attempt: recorder pre-prepared
(`prePrepared=true`, start latency ~10 ms after the fix), sample counts
match durations, speech energy present in the failing attempts.

### Root cause

Two app bugs (fixed in `9f6a545`) plus one engine-sensitivity mismatch:

1. **Mic-open latency clipped utterance starts.** `AudioRecord` was
   created after the press; on short utterances most of the word could
   be gone before capture began.
2. **Release race clipped utterance tails.** The buffer was sliced
   immediately after cancelling capture, dropping in-flight chunks.
3. **Sensitivity mismatch (the persistent part).** PCM levels produced
   by this device/source at normal speaking volume (peak window RMS
   ≈ 0.016–0.041 normalized) sit low relative to the Silero VAD
   thresholds baked into the tinyasr pack (`vad_on`/`vad_off` are
   per-model; the C API exposes **no** VAD knob). Sustained speech
   crosses the threshold long enough to form segments; ~1 s bursts
   frequently produce **zero** segments → empty transcript. Verified
   the old Java path used the identical source
   (`VOICE_RECOGNITION`) and identical PCM16/32768 conversion with no
   gain staging — so this is an engine-sensitivity vs device-level
   mismatch, **not** a user-volume or conversion error.

### Fixes applied

- `9f6a545`: pre-create the recorder when the IME shows
  (`AndroidAudioSource.prepare()`), join the capture job before slicing
  on release, loud capture-failure errors, per-attempt logging
  (`MurrIME`/`MurrAudio`: samples, duration, peak RMS, result), too-short
  guard, speech-trimmed retry.
- `6ce50d1`: rescue chain in `AppGraph.transcribeBest` — on an empty
  result with speech energy present, retry once on speech-trimmed,
  peak-normalized audio (target 0.85 FS, gain ≤ 12×), then fall through
  to the next installed engine (Sherpa Whisper has no VAD gate). Fake
  engine only when no pack is usable. Retry gate: RMS > 0.008.

### Verification

- 20 s demo utterance: 319,488 samples, peakRms=0.041, 62 chars
  transcribed and committed via tinyasr.
- After `6ce50d1`, owner re-tested short (~1 s) utterances: **works**.

### Open follow-ups

- Decide always-on peak normalization in `TinyAsrEngine` vs retry-only
  (retry adds latency only on failure; always-on changes the successful
  path and risks hallucinating on boosted silence).
- Log peak *amplitude* alongside RMS in future attempts to sharpen the
  sensitivity picture.
- If a short utterance still fails with all installed engines, attach
  the `MurrIME` + `MurrGraph` lines for that attempt to this case.

### Lesson recorded

Normalized RMS ≈ 0.02–0.04 is **normal speaking level from this
device/source** for this app. Never attribute "no speech" failures to
the user speaking too quietly without cross-checking level-independent
evidence (long-utterance success at the same volume, app history).
Sensitivity is a capture-chain/engine property to fix in code.

---

## Case 002 — "Nice one, Kiji" dictated as "kitchen/kitty"; fixer called useless

- **Date:** 2026-12-31
- **Device:** Pixel 7a (`lynx`), arm64-v8a
- **Status:** **Explained; mitigations shipped** (see below). Proper-name
  recovery remains a known limitation.
- **Severity:** medium — trust in the new AI text-fixing stage.

### Symptom

Owner dictated (owner's reconstruction) "Nice one, Kiji" — Kiji being
a name the float mic should have reproduced. What landed was a
kitchen/kitty-like word instead. Owner's verdict on the fixer after
two dictations: first "completely wrong", second right but paraphrased
into something "stupid". "Is it even working? Kind of useless."

### Evidence (on-device logs, Telegram floating-door dictations)

| Time | Audio | Coordinator time | Landed length |
|---|---|---|---|
| 18:38:57 | tap (58 ms press) | ~1.5 s | 28 chars |
| 18:40:50 | 2.8 s | 4.2 s | 18 chars |
| 18:41:04 | 2.4 s | 5.8 s | 31 chars |

- `tinyasr pack=tinyasr-en-ru-uk langs=en,ru selected=[en, ru]`,
  detector `lang=en` both logged dictations; inserts verified landed.
- On-phone fixer config at the time: enabled, OpenRouter base,
  model `nvidia/nemotron-3.5-lightning` (owner-picked from Fetch
  model list; the build had injected `openai/gpt-4o-mini`).
- Key daily usage rose ~$0.0008 above all PC-side testing — consistent
  with the two phone dictations having made paid fixer calls.

### Root cause (two separate things)

1. **Case 002a — proper name destroyed by ASR, polished faithfully.**
   "Kiji" was never in the transcript the fixer received: tinyasr
   heard a kitchen/kitty-like word, cleanup kept it, and the fixer
   (correctly, per its minimal-edit contract) only polished
   punctuation/casing around the wrong word. No post-processor can
   resurrect a name the recogniser never captured — that needs the
   personal dictionary (spoken→written, exists in `:text-rules` but
   has no settings UI yet) or a better ASR pass, not a smarter fixer.
2. **Case 002b — reasoning model paraphrases and stalls.**
   `nvidia/nemotron-3.5-lightning` is a reasoning model: live probes
   (2026-12-31, same prompt) showed 956–3,566 reasoning tokens and
   2–16 s latency per short sentence, with rewording/simplification
   ("right but stupid"). `effort: "low"` and `reasoning.max_tokens`
   caps were measured and ignored by that provider/model;
   `effort: "none"` gave 0 reasoning tokens, ~1 s, ~$0.00001 — at the
   cost of slightly lazier minimal edits.

### Fixes applied (2026-12-31, follow-up build)

- New **Disable model reasoning** setting (default on, OpenRouter
  bases only): sends `reasoning: {effort: "none", exclude: true}`.
- Default fixer prompt tightened to smallest-possible-edits
  ("Do NOT rephrase, simplify, shorten, or change word order").
- Fixer stage wrapped in a logging decorator (`MurrGraph`:
  `textfix ok/failed`, lengths, `changed=`, ms — never text) so the
  stage's behaviour is diagnosable from logcat instead of silent.

### Open follow-ups

- Personal-dictionary settings UI (spoken→written entries applied by
  the Kotlin rules *before* the fixer) — the correct tool for
  Kiji-style names the owner dictates often.
- Owner to re-test the two dictation shapes with reasoning disabled;
  attach `MurrGraph` textfix lines if either still misbehaves.
