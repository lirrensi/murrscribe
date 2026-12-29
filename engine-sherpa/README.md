# :engine-sherpa — spike pending

This module will hold the Sherpa-ONNX adapter: the single unified ONNX
speech runtime for Parakeet, Whisper, Moonshine, SenseVoice, Zipformer,
Canary and other Sherpa model packs. Model weights are downloaded per pack;
only the shared runtime ships in the APK.

## Why this is a stub right now

The AAR must be **pinned deliberately and spiked on a real phone** before
wiring (load time/RAM for Parakeet 0.6B int8 ≈ 661 MB on disk, likely
~1 GB resident — gated opt-in; phone-safe packs first: Whisper
tiny/base.en, Moonshine-tiny, streaming Zipformer).

## Spike plan (HumType pattern)

1. Choose one release AAR version deliberately (HumType pins
   `sherpa-onnx-1.13.8.aar`, 50,129,134 bytes, SHA-256 verified; newer
   releases exist — pick, pin, verify).
2. Add `scripts/fetch-sherpa.ps1`: explicit HTTPS download to `libs/`,
   exact size + SHA-256 verification, atomic activation, **no weights**.
3. Add `implementation(files("libs/sherpa-onnx-…aar"))` in `build.gradle.kts`.
4. **Never** add `onnxruntime-android`: Sherpa's AAR already ships
   `libonnxruntime.so` per ABI (built on ORT 1.32.0); a second copy collides.
5. Implement one adapter per Sherpa config shape (transducer 3-file,
   Whisper 2-file, Moonshine, single-file, Canary 2-file), all native calls
   confined to one owned worker thread, explicit `release()`, validate all
   pack files + hashes before constructing any recognizer.
6. Words are derived from Sherpa tokens+timestamps (tolerate absence).

Until then, `SherpaOnnxEngine` honestly reports `isAvailable = false`.
