package com.murrscribe.core

/**
 * Bundled v1 model catalog. Every entry is opt-in: the user picks a
 * language/engine pack here, the app downloads exactly that pack's files
 * (size + SHA-256 verified), and nothing else. Weights never ship in the
 * APK. Sizes/hashes are the publishers' exact LFS values (Telegram TinyASR
 * HF repo; k2-fsa Sherpa-ONNX HF repos) — update deliberately, per file.
 *
 * Languages listed are what each pack *declares*; the Setup UI groups by
 * them so the user can specify their languages and download what's needed.
 */
object DefaultCatalog {

    const val DEFAULT_PACK_ID: String = "tinyasr-en-ru-uk"

    private const val TINY_BASE =
        "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models"
    private const val SILERO_GZ = "silero_vad.onnx.gz"
    private const val SILERO_GZ_SHA =
        "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13"

    private fun tinyPack(
        id: String,
        displayName: String,
        languages: List<String>,
        packFile: String,
        packSize: Long,
        packSha: String,
    ) = ModelDescriptor(
        id = id,
        engineId = "tinyasr",
        family = "tinyasr-pack",
        displayName = displayName,
        languages = languages,
        files = listOf(
            ModelFile(packFile, packSize, packSha, "$TINY_BASE/$packFile", gunzip = true),
            ModelFile(SILERO_GZ, 1_936_861L, SILERO_GZ_SHA, "$TINY_BASE/$SILERO_GZ", gunzip = true),
        ),
        minRamMb = 1024,
        license = "tinyasr engine GPL-3.0; pack per Telegram terms",
    )

    val packs: List<ModelDescriptor> = listOf(
        // ---- Telegram tinyasr packs (default engine family) ----
        tinyPack(
            id = "tinyasr-en-ru-uk",
            displayName = "Telegram tinyasr — English / Russian / Ukrainian",
            languages = listOf("en", "ru", "uk"),
            packFile = "en-ru-uk.tzf.gz",
            packSize = 33_400_935L,
            packSha = "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
        ),
        tinyPack(
            id = "tinyasr-en-es-it-pt",
            displayName = "Telegram tinyasr — English / Spanish / Italian / Portuguese",
            languages = listOf("en", "es", "it", "pt"),
            packFile = "en-es-it-pt.tzf.gz",
            packSize = 32_201_841L,
            packSha = "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20",
        ),

        // ---- Sherpa-ONNX: Whisper (phone-safe int8) ----
        ModelDescriptor(
            id = "sherpa-whisper-tiny-en",
            engineId = "sherpa-onnx",
            family = "whisper",
            displayName = "Whisper tiny.en (Sherpa-ONNX, English)",
            languages = listOf("en"),
            files = listOf(
                ModelFile(
                    "tiny.en-encoder.int8.onnx", 12_937_772L,
                    "0ce578b827c94a961aacb8fa14b02f096504b337e5c94be37c36238cbe3e8bc6",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/resolve/main/tiny.en-encoder.int8.onnx",
                ),
                ModelFile(
                    "tiny.en-decoder.int8.onnx", 89_853_865L,
                    "06c0e6ff6348d427e51839219d1c886c18cfdf411e629e33f5e1679bff9c1527",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/resolve/main/tiny.en-decoder.int8.onnx",
                ),
                ModelFile(
                    "tiny.en-tokens.txt", 835_554L,
                    "306cd27f03c1a714eca7108e03d66b7dc042abe8c258b44c199a7ed9838dd930",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/resolve/main/tiny.en-tokens.txt",
                ),
            ),
            minRamMb = 2048,
            license = "Whisper (MIT model)",
        ),
        ModelDescriptor(
            id = "sherpa-whisper-tiny",
            engineId = "sherpa-onnx",
            family = "whisper",
            displayName = "Whisper tiny (Sherpa-ONNX, multilingual)",
            languages = listOf("en", "ru", "uk", "de", "fr", "es", "zh", "ja"),
            files = listOf(
                ModelFile(
                    "tiny-encoder.int8.onnx", 12_937_772L,
                    "d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-encoder.int8.onnx",
                ),
                ModelFile(
                    "tiny-decoder.int8.onnx", 89_855_401L,
                    "d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-decoder.int8.onnx",
                ),
                ModelFile(
                    "tiny-tokens.txt", 816_730L,
                    "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-tokens.txt",
                ),
            ),
            minRamMb = 2048,
            license = "Whisper (MIT model)",
        ),

        // ---- Sherpa-ONNX: Parakeet (gated: ~671 MB, high RAM) ----
        ModelDescriptor(
            id = "sherpa-parakeet-tdt-0.6b-v3",
            engineId = "sherpa-onnx",
            family = "transducer",
            displayName = "Parakeet TDT 0.6B v3 (Sherpa-ONNX, English, large)",
            languages = listOf("en"),
            files = listOf(
                ModelFile(
                    "encoder.int8.onnx", 653_312_901L,
                    "75746d7d8c3c386eb12e4a853f97bc821c577f2635aba078777ed3466c5dfd2f",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/encoder.int8.onnx",
                ),
                ModelFile(
                    "decoder.int8.onnx", 11_845_274L,
                    "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/decoder.int8.onnx",
                ),
                ModelFile(
                    "joiner.int8.onnx", 6_355_277L,
                    "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/joiner.int8.onnx",
                ),
                ModelFile(
                    "tokens.txt", 93_939L,
                    "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/tokens.txt",
                ),
            ),
            minRamMb = 4096,
            license = "NVIDIA Parakeet weights (CC BY 4.0)",
        ),
    )

    fun byId(id: String?): ModelDescriptor? = packs.firstOrNull { it.id == id }

    /** All languages any pack declares (excluding the "auto" sentinel). */
    fun allLanguages(): List<String> =
        packs.flatMap { it.languages }.distinct().sorted()
}
