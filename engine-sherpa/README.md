# :engine-sherpa — Sherpa-ONNX adapter (AAR wired, packs downloaded)

The single unified ONNX speech runtime for Parakeet, Whisper, Moonshine,
SenseVoice, Zipformer, Canary and other Sherpa model packs. One adapter
per Sherpa config shape; model weights are downloaded per pack — only the
shared runtime (~19 MB native per ABI) ships in the APK.

## Build prerequisite

Run the pinned fetch once after cloning (the AAR itself is git-ignored):

```powershell
.\scripts\fetch-sherpa.ps1
```

This downloads `sherpa-onnx-1.13.8.aar` (50,129,134 bytes, SHA-256
`633c2432…13bd96` — the exact pin HumType ships) into `libs/`, verifying
size+hash and installing atomically. `:engine-sherpa`'s `preBuild` fails
loudly with this instruction if the file is missing — never silently.

**Never** add regular `onnxruntime-android`: Sherpa's AAR already ships
`libonnxruntime.so` per ABI (built on ORT 1.32.0); a second copy collides.

## Adapter shape (`SherpaOnnxEngine`)

- `load(...)` takes a pack directory (`LoadRequest.packDir`, or the parent
  of `modelPath`) plus `family` (`transducer|whisper|moonshine|sensevoice|
  paraformer|nemo|zipformerctc|canary|cohere|firered|dolphin`, inferred
  from the directory name when the catalog doesn't say) and optional
  `extras` (explicit file roles, `tokens`, `modelType`, `language`,
  `tgtLang`, `numThreads`, `featureDim`, `languages`).
- All pack files are validated (exist + non-empty) **before** any native
  recognizer is constructed; the catalog layer adds SHA-256 verification.
- Offline families map onto the shared contract: buffer PCM16 →
  float `/32768` → one stream → `acceptWaveform(16000)` → `decode` →
  `getResult`. Words are derived from tokens+timestamps when present
  (tolerates absence; Whisper token timestamps are opt-in via extras).
- All native calls are confined to `Dispatchers.Default`; the previous
  recognizer is `release()`d on reload/close. No streaming recognizers in
  v1 — online families are a separate later adapter shape.

## Model packs (not in the APK, gated by RAM)

Sizes are int8 download totals; the catalog records per-pack `minRamMb`.
Parakeet TDT 0.6B ≈ 661–672 MB on disk (likely ~1 GB resident) is a
**high-end opt-in**, not the default phone pack. Phone-safe launch
candidates: Whisper tiny.en ≈ 104 MB, base.en ≈ 161 MB, Moonshine-tiny
≈ 124 MB, streaming Zipformer ≈ 73 MB. Downloading/validating packs is the
Setup/ModelManager pass in `:app` (catalog descriptors in `:core`).
