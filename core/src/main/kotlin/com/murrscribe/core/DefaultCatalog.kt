package com.murrscribe.core

/**
 * Bundled model catalog (v2 — family sections, Handy-rich Sherpa list).
 * Every entry is opt-in: the user picks a language, downloads exactly that
 * pack's files (size + SHA-256 verified), and nothing else. Weights never
 * ship in the APK. Sizes/hashes are the publishers' exact values: LFS
 * sha256+size from the HuggingFace `?blobs=true` API for csukuangfj
 * (Sherpa-ONNX) repos, content sha256 computed for git-stored tokens.txt.
 *
 * Catalog order = Setup UI order: packs are grouped under family sections
 * (Telegram tinyasr first — the default engine — then one Sherpa-ONNX
 * section per model family our adapter supports). Streaming-only Sherpa
 * repos are excluded: the adapter drives OfflineRecognizer only.
 *
 * Telegram section = the full .tzf.gz shelf under models/ from the publisher
 * repo (38 packs at time of writing; `tinylid.bin.gz`/`tinypar.tpar.gz`
 * excluded — not ASR packs this adapter can load).
 * Languages: Whisper multilingual packs carry a representative core list
 * (picker + "covers your language" marking), not Whisper's full ~99.
 * Dolphin small and Cohere Nano carry their publishers' full lists.
 * Note: the HF `-int8` repos for NeMo Fast-Conformer/Parakeet-110M are
 * empty placeholders (only .gitattributes), so those packs download the
 * fp32 graphs from the base repos — sizes above reflect that honestly.
 * FireRed is adapter-ready but has no official Sherpa-ONNX pack yet
 * (third-party ONNX exports only), so it is not catalogued.
 */
object DefaultCatalog {

    const val DEFAULT_PACK_ID: String = "tinyasr-en-ru-uk"

    const val SECTION_TELEGRAM = "Telegram tinyasr"
    const val SECTION_WHISPER = "Sherpa-ONNX · Whisper"
    const val SECTION_MOONSHINE = "Sherpa-ONNX · Moonshine"
    const val SECTION_SENSEVOICE = "Sherpa-ONNX · SenseVoice"
    const val SECTION_PARAFORMER = "Sherpa-ONNX · Paraformer"
    const val SECTION_DOLPHIN = "Sherpa-ONNX · Dolphin"
    const val SECTION_ZIPFORMER = "Sherpa-ONNX · Zipformer"
    const val SECTION_NEMO = "Sherpa-ONNX · NeMo / Parakeet"
    const val SECTION_GIGAAM = "Sherpa-ONNX · GigaAM (Sber)"
    const val SECTION_STREAMING = "Sherpa-ONNX · Streaming (live)"
    const val SECTION_CANARY_COHERE = "Sherpa-ONNX · Canary & Cohere"

    private const val TINY_BASE =
        "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models"
    private const val SILERO_GZ = "silero_vad.onnx.gz"
    private const val SILERO_GZ_SHA =
        "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13"
    private const val HF = "https://huggingface.co/csukuangfj"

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
        section = SECTION_TELEGRAM,
    )

    private fun hf(repo: String, name: String, size: Long, sha: String) =
        ModelFile(name, size, sha, "$HF/$repo/resolve/main/$name")

    private fun sherpaPack(
        id: String,
        section: String,
        family: String,
        displayName: String,
        languages: List<String>,
        repo: String,
        files: List<Triple<String, Long, String>>,
        minRamMb: Int,
        license: String,
        streaming: Boolean = false,
    ) = ModelDescriptor(
        id = id,
        engineId = "sherpa-onnx",
        family = family,
        displayName = displayName,
        languages = languages,
        files = files.map { (name, size, sha) -> hf(repo, name, size, sha) },
        minRamMb = minRamMb,
        license = license,
        section = section,
        streaming = streaming,
    )

    private fun whisperPack(
        id: String,
        displayName: String,
        languages: List<String>,
        repo: String,
        prefix: String,
        encSize: Long,
        encSha: String,
        decSize: Long,
        decSha: String,
        tokSize: Long,
        tokSha: String,
        minRamMb: Int,
    ) = sherpaPack(
        id = id,
        section = SECTION_WHISPER,
        family = "whisper",
        displayName = displayName,
        languages = languages,
        repo = repo,
        files = listOf(
            Triple("$prefix-encoder.int8.onnx", encSize, encSha),
            Triple("$prefix-decoder.int8.onnx", decSize, decSha),
            Triple("$prefix-tokens.txt", tokSize, tokSha),
        ),
        minRamMb = minRamMb,
        license = "Whisper (MIT model)",
    )

    private val WHISPER_MULTI = listOf("en", "ru", "uk", "de", "fr", "es", "zh", "ja")
    private val TOK_EN = 835_554L to
        "306cd27f03c1a714eca7108e03d66b7dc042abe8c258b44c199a7ed9838dd930"
    private val TOK_MULTI = 816_730L to
        "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"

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

        tinyPack(
            id = "tinyasr-am",
            displayName = "Telegram tinyasr — Armenian",
            languages = listOf("am"),
            packFile = "am.tzf.gz",
            packSize = 36_730_123L,
            packSha = "51a75b6df8bdc1b1d220015c5a9849499dfe63b8e1c59b7e9d4fa5777f6bb827",
        ),
        tinyPack(
            id = "tinyasr-ar",
            displayName = "Telegram tinyasr — Arabic",
            languages = listOf("ar"),
            packFile = "ar.tzf.gz",
            packSize = 31_288_180L,
            packSha = "ab77dcb6a17fd2b4b0d0ecf1534f6b1147ab28dbabcd6e5a4c4340bdd5eeb4e3",
        ),
        tinyPack(
            id = "tinyasr-be",
            displayName = "Telegram tinyasr — Belarusian",
            languages = listOf("be"),
            packFile = "be.tzf.gz",
            packSize = 36_771_925L,
            packSha = "550c75a2e67f7d9a8f9a294a30d174ea3d4e6823035ce7905581f034c406f744",
        ),
        tinyPack(
            id = "tinyasr-bg-sr-hr-bs-sl-mk",
            displayName = "Telegram tinyasr — Bulgarian / Serbian / Croatian / Bosnian / Slovenian / Macedonian",
            languages = listOf("bg", "sr", "hr", "bs", "sl", "mk"),
            packFile = "bg-sr-hr-bs-sl-mk.tzf.gz",
            packSize = 36_792_910L,
            packSha = "5a0818f88129b4ca15a6e5684901329a056661d9b8b8025d69ac8bb242d9d189",
        ),
        tinyPack(
            id = "tinyasr-bn",
            displayName = "Telegram tinyasr — Bengali",
            languages = listOf("bn"),
            packFile = "bn.tzf.gz",
            packSize = 35_834_382L,
            packSha = "acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791",
        ),
        tinyPack(
            id = "tinyasr-el",
            displayName = "Telegram tinyasr — Greek",
            languages = listOf("el"),
            packFile = "el.tzf.gz",
            packSize = 35_845_004L,
            packSha = "d3f8672c1908d2bcc34c92ee33b32ea89deea0c0e94559b923d5b4a7f3cc2361",
        ),
        tinyPack(
            id = "tinyasr-en-fa",
            displayName = "Telegram tinyasr — English / Persian",
            languages = listOf("en", "fa"),
            packFile = "en-fa.tzf.gz",
            packSize = 30_111_631L,
            packSha = "026ec5da9f9eede7619f2c18e1fe2766a389dd6368f998572d2edc7cb9e36411",
        ),
        tinyPack(
            id = "tinyasr-en-km",
            displayName = "Telegram tinyasr — English / Khmer",
            languages = listOf("en", "km"),
            packFile = "en-km.tzf.gz",
            packSize = 30_127_841L,
            packSha = "3c967ecf85208ef859f8610084df306b844f01a82f072aeda1413f960774d590",
        ),
        tinyPack(
            id = "tinyasr-fa",
            displayName = "Telegram tinyasr — Persian",
            languages = listOf("fa"),
            packFile = "fa.tzf.gz",
            packSize = 35_815_690L,
            packSha = "88dce8f9af55e337f325834222808017fe5764a35e5a8ac52375b4779808e71f",
        ),
        tinyPack(
            id = "tinyasr-fr-de",
            displayName = "Telegram tinyasr — French / German",
            languages = listOf("fr", "de"),
            packFile = "fr-de.tzf.gz",
            packSize = 32_274_593L,
            packSha = "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226",
        ),
        tinyPack(
            id = "tinyasr-gu-bn-pa-si-or-as",
            displayName = "Telegram tinyasr — Gujarati / Bengali / Punjabi / Sinhala / Odia / Assamese",
            languages = listOf("gu", "bn", "pa", "si", "or", "as"),
            packFile = "gu-bn-pa-si-or-as.tzf.gz",
            packSize = 38_290_793L,
            packSha = "5199fb8981ed019731d7baa1b078043607814b9c10ee76f0ef741a4583d9c83d",
        ),
        tinyPack(
            id = "tinyasr-he",
            displayName = "Telegram tinyasr — Hebrew",
            languages = listOf("he"),
            packFile = "he.tzf.gz",
            packSize = 37_799_563L,
            packSha = "dcda824d137c690816796803af6dfccaab82beb3a1d9387e446803b12aa2d365",
        ),
        tinyPack(
            id = "tinyasr-hi-mr-ur",
            displayName = "Telegram tinyasr — Hindi / Marathi / Urdu",
            languages = listOf("hi", "mr", "ur"),
            packFile = "hi-mr-ur.tzf.gz",
            packSize = 31_845_582L,
            packSha = "e3e961db0dfb0fc7508b70015280a1e7aae97d5a458840ca08b7d475e59a94ed",
        ),
        tinyPack(
            id = "tinyasr-hu-fi-et",
            displayName = "Telegram tinyasr — Hungarian / Finnish / Estonian",
            languages = listOf("hu", "fi", "et"),
            packFile = "hu-fi-et.tzf.gz",
            packSize = 37_774_766L,
            packSha = "1a9748a89206e1dd0d34111d36e9c26e6ce81118da9258287601adcaaebca353",
        ),
        tinyPack(
            id = "tinyasr-id-ms",
            displayName = "Telegram tinyasr — Indonesian / Malay",
            languages = listOf("id", "ms"),
            packFile = "id-ms.tzf.gz",
            packSize = 31_307_736L,
            packSha = "5f4dc3a9a59b4ffbac3dfcef3cbd487c1859cb3967f38c1400e7a85230ae7eac",
        ),
        tinyPack(
            id = "tinyasr-ja",
            displayName = "Telegram tinyasr — Japanese",
            languages = listOf("ja"),
            packFile = "ja.tzf.gz",
            packSize = 38_764_152L,
            packSha = "a45ae9ceefd835f445129186d305162ee40a2c7603b2c8bd762e4a51cbb303d7",
        ),
        tinyPack(
            id = "tinyasr-ka-hy",
            displayName = "Telegram tinyasr — Georgian / Armenian",
            languages = listOf("ka", "hy"),
            packFile = "ka-hy.tzf.gz",
            packSize = 36_813_389L,
            packSha = "28977ea8f4dae34968e1bc8f717dc8c34773fdbad97e5991c4fa369e22e5d73b",
        ),
        tinyPack(
            id = "tinyasr-kk-ky",
            displayName = "Telegram tinyasr — Kazakh / Kyrgyz",
            languages = listOf("kk", "ky"),
            packFile = "kk-ky.tzf.gz",
            packSize = 37_766_858L,
            packSha = "9af0bc3bb49824d7c5e02a9f81118b19d5d8984af75479a8ab18e8e0ccc7bd12",
        ),
        tinyPack(
            id = "tinyasr-ko",
            displayName = "Telegram tinyasr — Korean",
            languages = listOf("ko"),
            packFile = "ko.tzf.gz",
            packSize = 37_771_646L,
            packSha = "90628502ceb88b0d06f7d47a0d01f2a2c5be7ff5df940050c8a58837396a24f0",
        ),
        tinyPack(
            id = "tinyasr-ku",
            displayName = "Telegram tinyasr — Kurdish",
            languages = listOf("ku"),
            packFile = "ku.tzf.gz",
            packSize = 36_787_158L,
            packSha = "142e1985f19571e75761fecd7d40d27d67f6c21090e4245cdebbb28205b08ae8",
        ),
        tinyPack(
            id = "tinyasr-lt-lv",
            displayName = "Telegram tinyasr — Lithuanian / Latvian",
            languages = listOf("lt", "lv"),
            packFile = "lt-lv.tzf.gz",
            packSize = 36_807_639L,
            packSha = "908d833e27a77289c20ff114b9567e45836d33eb7b79af037df649906b7d6991",
        ),
        tinyPack(
            id = "tinyasr-mn",
            displayName = "Telegram tinyasr — Mongolian",
            languages = listOf("mn"),
            packFile = "mn.tzf.gz",
            packSize = 36_715_471L,
            packSha = "4ad0c074a4996f2e7de27a96504b5967fb53dc218b1c701c7c7b34d87f50f295",
        ),
        tinyPack(
            id = "tinyasr-my",
            displayName = "Telegram tinyasr — Burmese",
            languages = listOf("my"),
            packFile = "my.tzf.gz",
            packSize = 35_838_550L,
            packSha = "d0deec7b8c745e5f66424c3b98e745d300b0c5f881372a040216dfcbdffda7ce",
        ),
        tinyPack(
            id = "tinyasr-nl-sv-no-da-is-af",
            displayName = "Telegram tinyasr — Dutch / Swedish / Norwegian / Danish / Icelandic / Afrikaans",
            languages = listOf("nl", "sv", "no", "da", "is", "af"),
            packFile = "nl-sv-no-da-is-af.tzf.gz",
            packSize = 38_278_216L,
            packSha = "f3953e13b986071c11fc333ae6d9ca973fc0a67e9364fb5203e4ac7082e8d234",
        ),
        tinyPack(
            id = "tinyasr-pl-cs-sk",
            displayName = "Telegram tinyasr — Polish / Czech / Slovak",
            languages = listOf("pl", "cs", "sk"),
            packFile = "pl-cs-sk.tzf.gz",
            packSize = 31_813_763L,
            packSha = "66ecf9a7b787e9dc77e8b1eb56357e38f309101ea8c531825b34961f8da891fd",
        ),
        tinyPack(
            id = "tinyasr-ro-sq",
            displayName = "Telegram tinyasr — Romanian / Albanian",
            languages = listOf("ro", "sq"),
            packFile = "ro-sq.tzf.gz",
            packSize = 36_809_390L,
            packSha = "3ded1e7a2330cf38ebabbf1521d90f91ab6f3c32fbf01be009910fc190546d91",
        ),
        tinyPack(
            id = "tinyasr-ta-te-kn-ml",
            displayName = "Telegram tinyasr — Tamil / Telugu / Kannada / Malayalam",
            languages = listOf("ta", "te", "kn", "ml"),
            packFile = "ta-te-kn-ml.tzf.gz",
            packSize = 38_749_394L,
            packSha = "650a602c38c3472f0edc7aed79419fa059dc1b8887dc2e49e2333503add04853",
        ),
        tinyPack(
            id = "tinyasr-tg",
            displayName = "Telegram tinyasr — Tajik",
            languages = listOf("tg"),
            packFile = "tg.tzf.gz",
            packSize = 36_742_394L,
            packSha = "362f72d70df36b7c7dfeb78b440165d2c3035468dcb39eed0997aa371ebe2f69",
        ),
        tinyPack(
            id = "tinyasr-th-lo",
            displayName = "Telegram tinyasr — Thai / Lao",
            languages = listOf("th", "lo"),
            packFile = "th-lo.tzf.gz",
            packSize = 36_804_870L,
            packSha = "0293cfe94a3a344c308365e348570427d6436f7bcc737da961d69eedc4c2b7d8",
        ),
        tinyPack(
            id = "tinyasr-tk",
            displayName = "Telegram tinyasr — Turkmen",
            languages = listOf("tk"),
            packFile = "tk.tzf.gz",
            packSize = 36_778_359L,
            packSha = "17c8a03f92f6a80f3d20536fea81b685b8fe801f7b2226c767cf0f27fb27c967",
        ),
        tinyPack(
            id = "tinyasr-tr-az",
            displayName = "Telegram tinyasr — Turkish / Azerbaijani",
            languages = listOf("tr", "az"),
            packFile = "tr-az.tzf.gz",
            packSize = 31_313_496L,
            packSha = "8c24de3262e4615cb0734a32be7ebf9e48eaddf60d9a9bfd4f95d16bb0691a78",
        ),
        tinyPack(
            id = "tinyasr-tt-ba",
            displayName = "Telegram tinyasr — Tatar / Bashkir",
            languages = listOf("tt", "ba"),
            packFile = "tt-ba.tzf.gz",
            packSize = 37_754_681L,
            packSha = "3417ec872ce7cd9fff0935534a01d788d05b66d5c3e1b6c84f2b46d020442052",
        ),
        tinyPack(
            id = "tinyasr-uz",
            displayName = "Telegram tinyasr — Uzbek",
            languages = listOf("uz"),
            packFile = "uz.tzf.gz",
            packSize = 34_192_838L,
            packSha = "28593eb4d94907077162a508c3953913e25ee1ae7e1c49888812e86e4a955546",
        ),
        tinyPack(
            id = "tinyasr-vi",
            displayName = "Telegram tinyasr — Vietnamese",
            languages = listOf("vi"),
            packFile = "vi.tzf.gz",
            packSize = 36_794_068L,
            packSha = "57435cb0ccc03aabd571b15fe550dcb5474f7abc75d4e7f541aaa7d5cf6d25fe",
        ),
        tinyPack(
            id = "tinyasr-yue",
            displayName = "Telegram tinyasr — Cantonese",
            languages = listOf("yue"),
            packFile = "yue.tzf.gz",
            packSize = 39_728_127L,
            packSha = "8e7cce5aed5c546930259bb7f0eb5073b72194c2a403775b5b30e00c32fec29e",
        ),
        tinyPack(
            id = "tinyasr-zh",
            displayName = "Telegram tinyasr — Chinese",
            languages = listOf("zh"),
            packFile = "zh.tzf.gz",
            packSize = 37_248_428L,
            packSha = "533cd1ccf30fc6f4e0308dfa81f80f0323bacc51a927c1850a24e7a8e176bb59",
        ),

        // ---- Sherpa-ONNX · Whisper ----
        whisperPack(
            id = "sherpa-whisper-tiny-en",
            displayName = "Whisper tiny.en (Sherpa-ONNX, English)",
            languages = listOf("en"),
            repo = "sherpa-onnx-whisper-tiny.en",
            prefix = "tiny.en",
            encSize = 12_937_772L, encSha = "0ce578b827c94a961aacb8fa14b02f096504b337e5c94be37c36238cbe3e8bc6",
            decSize = 89_853_865L, decSha = "06c0e6ff6348d427e51839219d1c886c18cfdf411e629e33f5e1679bff9c1527",
            tokSize = TOK_EN.first, tokSha = TOK_EN.second,
            minRamMb = 2048,
        ),
        whisperPack(
            id = "sherpa-whisper-base-en",
            displayName = "Whisper base.en (Sherpa-ONNX, English)",
            languages = listOf("en"),
            repo = "sherpa-onnx-whisper-base.en",
            prefix = "base.en",
            encSize = 29_120_534L, encSha = "ef6b936f4c9b1d90a3b68634b60c4ed8576b26172b33c2535ec0e933c9edb823",
            decSize = 130_669_978L, decSha = "f7162ad6db2dbef16cfaeaa7f945b9d7dd9c1b8d472f6aca82f2273d185e4d41",
            tokSize = TOK_EN.first, tokSha = TOK_EN.second,
            minRamMb = 2048,
        ),
        whisperPack(
            id = "sherpa-whisper-small-en",
            displayName = "Whisper small.en (Sherpa-ONNX, English)",
            languages = listOf("en"),
            repo = "sherpa-onnx-whisper-small.en",
            prefix = "small.en",
            encSize = 112_442_483L, encSha = "8bdac288f369aa94ee2194059238c465ed82ea9d47ee8fa4a8c0a891873e462f",
            decSize = 262_223_042L, decSha = "710ccf890e10f3faa15f51ec346081a2723c9f3adb6e4da81c6573a5a6f877fb",
            tokSize = TOK_EN.first, tokSha = TOK_EN.second,
            minRamMb = 3072,
        ),
        whisperPack(
            id = "sherpa-whisper-distil-medium-en",
            displayName = "Whisper distil-medium.en (Sherpa-ONNX, English)",
            languages = listOf("en"),
            repo = "sherpa-onnx-whisper-distil-medium.en",
            prefix = "distil-medium.en",
            encSize = 327_915_521L, encSha = "8d80f145ebcfb1a34f6bf3d27be0f298eed4305531c8a31cf6b5d8eff266a384",
            decSize = 244_743_630L, decSha = "d2b315f45ee321ef6f21eb08c8c24d0855d8933fbaaa3301219bf5f710ad7df2",
            tokSize = TOK_EN.first, tokSha = TOK_EN.second,
            minRamMb = 3072,
        ),
        whisperPack(
            id = "sherpa-whisper-tiny",
            displayName = "Whisper tiny (Sherpa-ONNX, multilingual)",
            languages = WHISPER_MULTI,
            repo = "sherpa-onnx-whisper-tiny",
            prefix = "tiny",
            encSize = 12_937_772L, encSha = "d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434",
            decSize = 89_855_401L, decSha = "d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925",
            tokSize = TOK_MULTI.first, tokSha = TOK_MULTI.second,
            minRamMb = 2048,
        ),
        whisperPack(
            id = "sherpa-whisper-base",
            displayName = "Whisper base (Sherpa-ONNX, multilingual)",
            languages = WHISPER_MULTI,
            repo = "sherpa-onnx-whisper-base",
            prefix = "base",
            encSize = 29_120_534L, encSha = "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
            decSize = 130_672_026L, decSha = "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
            tokSize = TOK_MULTI.first, tokSha = TOK_MULTI.second,
            minRamMb = 2048,
        ),
        whisperPack(
            id = "sherpa-whisper-small",
            displayName = "Whisper small (Sherpa-ONNX, multilingual)",
            languages = WHISPER_MULTI,
            repo = "sherpa-onnx-whisper-small",
            prefix = "small",
            encSize = 112_442_483L, encSha = "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9",
            decSize = 262_226_114L, decSha = "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee",
            tokSize = TOK_MULTI.first, tokSha = TOK_MULTI.second,
            minRamMb = 3072,
        ),
        whisperPack(
            id = "sherpa-whisper-medium",
            displayName = "Whisper medium (Sherpa-ONNX, multilingual, large)",
            languages = WHISPER_MULTI,
            repo = "sherpa-onnx-whisper-medium",
            prefix = "medium",
            encSize = 374_196_283L, encSha = "1c54582b4d829de0089f6cb63bbbdb3bf7555398bacaf855fbecf1a84dfd193e",
            decSize = 571_059_257L, decSha = "595d00a338a365a7bfa0ca7f296cabc639583bef770ab6130df90f49a6412747",
            tokSize = TOK_MULTI.first, tokSha = TOK_MULTI.second,
            minRamMb = 4096,
        ),
        whisperPack(
            id = "sherpa-whisper-turbo",
            displayName = "Whisper turbo (Sherpa-ONNX, multilingual, large)",
            languages = WHISPER_MULTI,
            repo = "sherpa-onnx-whisper-turbo",
            prefix = "turbo",
            encSize = 674_716_297L, encSha = "b02dcdf54f348741e93fe732b67d933c8dcb6735655f710640143081db38878b",
            decSize = 361_080_764L, decSha = "20accd02388482eb3a46bd615631adfdc85e1eb2c7db9ea3f02a40ffe6b81547",
            tokSize = TOK_MULTI.first, tokSha = TOK_MULTI.second,
            minRamMb = 6144,
        ),

        // ---- Sherpa-ONNX · Moonshine ----
        sherpaPack(
            id = "sherpa-moonshine-tiny-en",
            section = SECTION_MOONSHINE,
            family = "moonshine",
            displayName = "Moonshine tiny (Sherpa-ONNX, English, fast)",
            languages = listOf("en"),
            repo = "sherpa-onnx-moonshine-tiny-en-int8",
            files = listOf(
                Triple("preprocess.onnx", 6_800_738L, "f33addce61a143460fe753b5ee5b7db255e5140b5b779c065b94f6c83ff0bf4e"),
                Triple("encode.int8.onnx", 18_249_187L, "8774dfba578de027ec6595c2c654a0836434489bc963a0db124a7f181f571acb"),
                Triple("uncached_decode.int8.onnx", 53_216_096L, "216737000dd5881a17aa043f6bbd286add33e4c3b0ae257153e2ec15438bdc41"),
                Triple("cached_decode.int8.onnx", 45_264_830L, "2aff28bba6a03d8dcf5c9feac45462629bae37317442299f28115ad09da773f6"),
                Triple("tokens.txt", 436_688L, "1165c2aeb9f72f457a83be2d459a09054f27490acd9b41bd43794dfd25e296ea"),
            ),
            minRamMb = 2048,
            license = "Moonshine (MIT)",
        ),
        sherpaPack(
            id = "sherpa-moonshine-base-en",
            section = SECTION_MOONSHINE,
            family = "moonshine",
            displayName = "Moonshine base (Sherpa-ONNX, English)",
            languages = listOf("en"),
            repo = "sherpa-onnx-moonshine-base-en-int8",
            files = listOf(
                Triple("preprocess.onnx", 14_077_290L, "ffa630d395c5ccf76f5d4954be5b882df76aaf6491519ec01fd82ea7a3819fb2"),
                Triple("encode.int8.onnx", 50_311_494L, "7e38770f776f2e5583a53b052936005df2ba5c833d7e09c2a5fd796b94bf73e2"),
                Triple("uncached_decode.int8.onnx", 122_120_451L, "c01f4b35093bcac20d352d23a75a539e772964579f9d024a90e5e6f09cae9987"),
                Triple("cached_decode.int8.onnx", 99_983_837L, "2db74e51cedf64a8b1be3c8192e0bb5e4923af0e90bd9e87f8e8771873f8ea03"),
                Triple("tokens.txt", 436_688L, "1165c2aeb9f72f457a83be2d459a09054f27490acd9b41bd43794dfd25e296ea"),
            ),
            minRamMb = 2048,
            license = "Moonshine (MIT)",
        ),

        // ---- Sherpa-ONNX · SenseVoice ----
        sherpaPack(
            id = "sherpa-sensevoice-zh-en-ja-ko-yue",
            section = SECTION_SENSEVOICE,
            family = "sensevoice",
            displayName = "SenseVoice (Sherpa-ONNX, zh/en/ja/ko/yue)",
            languages = listOf("zh", "en", "ja", "ko", "yue"),
            repo = "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09",
            files = listOf(
                Triple("model.int8.onnx", 237_115_547L, "12ca1a2ae7ecf3e0019ef2822307ee0b5cadc9196569e379b4c4026f8205276d"),
                Triple("tokens.txt", 315_894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
            ),
            minRamMb = 2048,
            license = "SenseVoice (FunASR model license)",
        ),
        sherpaPack(
            id = "sherpa-funasr-nano",
            section = SECTION_SENSEVOICE,
            family = "sensevoice",
            displayName = "FunASR Nano (Sherpa-ONNX, zh/en/ja/yue)",
            languages = listOf("zh", "en", "ja", "yue"),
            repo = "sherpa-onnx-sense-voice-funasr-nano-int8-2025-12-17",
            files = listOf(
                Triple("model.int8.onnx", 263_531_902L, "9dc6e72aa8bc6f5966cf2857a0ce3a425b1d72e91500e147d66329f407c017a1"),
                Triple("tokens.txt", 939_815L, "2db4bb25d046e8849e336c9465e248e1694914d996c58c71bdeca18cfb722992"),
            ),
            minRamMb = 2048,
            license = "Fun-ASR-Nano (Apache-2.0 upstream)",
        ),

        // ---- Sherpa-ONNX · Paraformer ----
        sherpaPack(
            id = "sherpa-paraformer-zh",
            section = SECTION_PARAFORMER,
            family = "paraformer",
            displayName = "Paraformer zh (Sherpa-ONNX, Chinese)",
            languages = listOf("zh"),
            repo = "sherpa-onnx-paraformer-zh-int8-2025-10-07",
            files = listOf(
                Triple("model.int8.onnx", 238_429_929L, "53813ee1d41722cc6370a571c887e6d0b391d25b8312cf714a31af85ea603812"),
                Triple("tokens.txt", 75_756L, "59aba8873a2ed1e122c25fee421e25f283b63290efbde85c1f01a853d83cb6e6"),
            ),
            minRamMb = 2048,
            license = "Paraformer (FunASR, Apache-2.0)",
        ),
        sherpaPack(
            id = "sherpa-paraformer-zh-en",
            section = SECTION_PARAFORMER,
            family = "paraformer",
            displayName = "Paraformer bilingual (Sherpa-ONNX, zh/en)",
            languages = listOf("zh", "en"),
            repo = "sherpa-onnx-paraformer-bilingual-zh-en",
            files = listOf(
                Triple("model.int8.onnx", 223_385_835L, "9ada9127ca5b82320385ac12340eb8b05dee64fd45cf8cf593ec693826ec2fd7"),
                Triple("tokens.txt", 75_756L, "59aba8873a2ed1e122c25fee421e25f283b63290efbde85c1f01a853d83cb6e6"),
            ),
            minRamMb = 2048,
            license = "Paraformer (FunASR, Apache-2.0)",
        ),
        sherpaPack(
            id = "sherpa-paraformer-en",
            section = SECTION_PARAFORMER,
            family = "paraformer",
            displayName = "Paraformer en (Sherpa-ONNX, English)",
            languages = listOf("en"),
            repo = "sherpa-onnx-paraformer-en-2024-03-09",
            files = listOf(
                Triple("model.int8.onnx", 229_772_488L, "889e95b79b80c62851a091b52fea82eac1fd59ad2b1e28ebee6437838cdd76e3"),
                Triple("tokens.txt", 46_872L, "cbf55cc04b3a789c6a149a446f755069509e029f8514f2b433cb49650ff8b7b5"),
            ),
            minRamMb = 2048,
            license = "Paraformer (FunASR, Apache-2.0)",
        ),

        // ---- Sherpa-ONNX · Dolphin ----
        sherpaPack(
            id = "sherpa-dolphin-base",
            section = SECTION_DOLPHIN,
            family = "dolphin",
            displayName = "Dolphin base CTC (Sherpa-ONNX, zh/en)",
            languages = listOf("zh", "en", "yue"),
            repo = "sherpa-onnx-dolphin-base-ctc-multi-lang-int8-2025-04-02",
            files = listOf(
                Triple("model.int8.onnx", 103_729_802L, "a3aa46c97f3f60f135ff949793cb05fabe7a0b3c484dc2e3cc699d354ee11b76"),
                Triple("tokens.txt", 504_662L, "c3788261a51df1899ea4b210b552cd42139204de72c0ad60f6cebb199078872e"),
            ),
            minRamMb = 2048,
            license = "Dolphin (Apache-2.0)",
        ),
        sherpaPack(
            id = "sherpa-dolphin-small",
            section = SECTION_DOLPHIN,
            family = "dolphin",
            displayName = "Dolphin small CTC (Sherpa-ONNX, 40 Eastern languages)",
            languages = listOf(
                "zh", "ja", "th", "ru", "ko", "id", "vi", "yue", "hi", "ur",
                "ms", "uz", "ar", "fa", "bn", "ta", "te", "ug", "gu", "my",
                "tl", "kk", "or", "ne", "mn", "km", "jv", "lo", "si", "fil",
                "ps", "pa", "kab", "ba", "ks", "tg", "su", "mr", "ky", "az",
            ),
            repo = "sherpa-onnx-dolphin-small-ctc-multi-lang-int8-2025-04-02",
            files = listOf(
                Triple("model.int8.onnx", 249_658_954L, "c1afcb9265de0ebd853eb8f570b371f399a6f9b2b9af9a3cb17c2e509171e697"),
                Triple("tokens.txt", 504_662L, "c3788261a51df1899ea4b210b552cd42139204de72c0ad60f6cebb199078872e"),
            ),
            minRamMb = 2048,
            license = "Dolphin (Apache-2.0)",
        ),

        // ---- Sherpa-ONNX · Zipformer ----
        sherpaPack(
            id = "sherpa-zipformer-en",
            section = SECTION_ZIPFORMER,
            family = "transducer",
            displayName = "Zipformer (Sherpa-ONNX, English)",
            languages = listOf("en"),
            repo = "sherpa-onnx-zipformer-en-2023-06-26",
            files = listOf(
                Triple("encoder-epoch-99-avg-1.int8.onnx", 68_778_564L, "52a48f46c17b19a36fe3927c4d59479bb16eeb2493313ed82c4bf775c2cb8bc8"),
                Triple("decoder-epoch-99-avg-1.int8.onnx", 1_307_236L, "783cd6b23b8db8e14a43804ecf972ae96e71499cce799e334ab95c961800d797"),
                Triple("joiner-epoch-99-avg-1.int8.onnx", 259_335L, "48de5d6467a2ab1e72cb5c4d828330be06524d877bc458118b6a4198ca031357"),
                Triple("tokens.txt", 5_048L, "49e3c2646595fd907228b3c6787069658f67b17377c60aeb8619c4551b2316fb"),
            ),
            minRamMb = 2048,
            license = "Zipformer/icefall (Apache-2.0)",
        ),
        sherpaPack(
            id = "sherpa-zipformer-ru",
            section = SECTION_ZIPFORMER,
            family = "transducer",
            displayName = "Zipformer (Sherpa-ONNX, Russian)",
            languages = listOf("ru"),
            repo = "sherpa-onnx-zipformer-ru-int8-2025-04-20",
            files = listOf(
                Triple("encoder.int8.onnx", 70_876_638L, "eb6c12fbad810d5bc3e427802e604604c69b5943a91feebc43424dd09d9ec407"),
                Triple("decoder.onnx", 2_093_080L, "dcbe1ffa0211e77ca6d3a80164df13fbda3ec00e47d12b9f449f89572df12136"),
                Triple("joiner.int8.onnx", 259_417L, "93f2e1d12b78d53e7802f1606488c14bb3d764b15fadf5ef6c022f6ba1fa40f7"),
                Triple("tokens.txt", 6_388L, "93bbbc0bae6b78c0bbb743d4aa9fded3bb5ff3aac5f0200e3a769a5a05e0fdf6"),
            ),
            minRamMb = 2048,
            license = "Zipformer (Vosk ru export, Apache-2.0)",
        ),
        sherpaPack(
            id = "sherpa-zipformer-ctc-zh",
            section = SECTION_ZIPFORMER,
            family = "zipformerctc",
            displayName = "Zipformer CTC (Sherpa-ONNX, Chinese)",
            languages = listOf("zh"),
            repo = "sherpa-onnx-zipformer-ctc-zh-int8-2025-07-03",
            files = listOf(
                Triple("model.int8.onnx", 367_074_356L, "e291b9c468b651e2697caa09bc684326c3addc6a019e78eb537cfd1a8248ca07"),
                Triple("tokens.txt", 13_366L, "6fed8c6c248516f38e7faa19404b57413e8ce259f1cbc1fa4aebc86eac32fdfd"),
            ),
            minRamMb = 3072,
            license = "Zipformer/icefall (Apache-2.0)",
        ),
        sherpaPack(
            id = "sherpa-tinyasr-zipformer-en",
            section = SECTION_ZIPFORMER,
            family = "transducer",
            displayName = "TinyASR Zipformer (Sherpa-ONNX, English)",
            languages = listOf("en"),
            repo = "sherpa-onnx-tiny-asr-zipformer-en-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 63_834_395L, "b946b825b0f9d5df78d87ce4ffb67707638c268f7ab1934c7f5d8a56d57e6025"),
                Triple("decoder.int8.onnx", 2_132_870L, "38e6f0c5732a846c1063dd127b2357603693d92200f2fc1bc5a94097ae793ef4"),
                Triple("joiner.int8.onnx", 2_693_519L, "a06e5673e0348647afc8b6fdd3e892bdfa5522f6fc9e36f22dbb7c3b4ee56ce9"),
                Triple("tokens.txt", 43_879L, "b3dccad9f3e6f492c76e189dd3d01086126e47ad5d41537ba2c12e6c73243630"),
            ),
            minRamMb = 2048,
            license = "TinyASR checkpoint (GPL-3.0)",
        ),
        sherpaPack(
            id = "sherpa-tinyasr-zipformer-de",
            section = SECTION_ZIPFORMER,
            family = "transducer",
            displayName = "TinyASR Zipformer (Sherpa-ONNX, German)",
            languages = listOf("de"),
            repo = "sherpa-onnx-tiny-asr-zipformer-de-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 63_834_395L, "499d584a054b555b8b69b1b917c9bf6252bccb35834923c2c7bbd09935957e08"),
                Triple("decoder.onnx", 13_733_600L, "0658e7637e2ff649219771ba575fc07f389506fb8d793ce40f145aae1a1a67e9"),
                Triple("joiner.int8.onnx", 1_628_001L, "485f603ce6abd47c24d8d1460cd321df940f8cd19cc9e6fef7e3143970ff5e47"),
                Triple("tokens.txt", 21_572L, "f9cf66a227bd4a2a6fe9bc6618de28fc90da1af2513994dcc9a563db2ff62c2e"),
            ),
            minRamMb = 2048,
            license = "TinyASR checkpoint (GPL-3.0)",
        ),
        sherpaPack(
            id = "sherpa-tinyasr-zipformer-fr",
            section = SECTION_ZIPFORMER,
            family = "transducer",
            displayName = "TinyASR Zipformer (Sherpa-ONNX, French)",
            languages = listOf("fr"),
            repo = "sherpa-onnx-tiny-asr-zipformer-fr-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 63_834_395L, "e859aa829a7cbf8bd45265e93a793b6528ae6980050f5aed3c431a6db7264ae2"),
                Triple("decoder.onnx", 13_733_600L, "0658e7637e2ff649219771ba575fc07f389506fb8d793ce40f145aae1a1a67e9"),
                Triple("joiner.int8.onnx", 1_628_001L, "8e4bd220d89968944b6bc916f4a7180ad0ee4164ed8a795c5f3f032b2c65c152"),
                Triple("tokens.txt", 21_572L, "f9cf66a227bd4a2a6fe9bc6618de28fc90da1af2513994dcc9a563db2ff62c2e"),
            ),
            minRamMb = 2048,
            license = "TinyASR checkpoint (GPL-3.0)",
        ),
        sherpaPack(
            id = "sherpa-tinyasr-zipformer-es",
            section = SECTION_ZIPFORMER,
            family = "transducer",
            displayName = "TinyASR Zipformer (Sherpa-ONNX, Spanish)",
            languages = listOf("es"),
            repo = "sherpa-onnx-tiny-asr-zipformer-es-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 63_834_395L, "c38d9fff88ee22e494d4b228ef7bad869d3838f8ded517f654df4235d96e8a66"),
                Triple("decoder.int8.onnx", 2_132_870L, "38e6f0c5732a846c1063dd127b2357603693d92200f2fc1bc5a94097ae793ef4"),
                Triple("joiner.int8.onnx", 2_693_519L, "85df9d23a5219fed6bd35452353faaa6dd1428b2da1a838affdb23ca20999f51"),
                Triple("tokens.txt", 43_879L, "b3dccad9f3e6f492c76e189dd3d01086126e47ad5d41537ba2c12e6c73243630"),
            ),
            minRamMb = 2048,
            license = "TinyASR checkpoint (GPL-3.0)",
        ),
        sherpaPack(
            id = "sherpa-tinyasr-zipformer-it",
            section = SECTION_ZIPFORMER,
            family = "transducer",
            displayName = "TinyASR Zipformer (Sherpa-ONNX, Italian)",
            languages = listOf("it"),
            repo = "sherpa-onnx-tiny-asr-zipformer-it-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 63_834_395L, "9c33aadfc0471b13d0b5f2481b613ed9a453cf05ed748b64040b46e12a6cea3d"),
                Triple("decoder.int8.onnx", 2_132_870L, "38e6f0c5732a846c1063dd127b2357603693d92200f2fc1bc5a94097ae793ef4"),
                Triple("joiner.int8.onnx", 2_693_519L, "8a49cbe72047d770bff555ba45a4575c86aac0fb187c751d3d76275302bcd1c4"),
                Triple("tokens.txt", 43_879L, "b3dccad9f3e6f492c76e189dd3d01086126e47ad5d41537ba2c12e6c73243630"),
            ),
            minRamMb = 2048,
            license = "TinyASR checkpoint (GPL-3.0)",
        ),
        sherpaPack(
            id = "sherpa-tinyasr-zipformer-pt",
            section = SECTION_ZIPFORMER,
            family = "transducer",
            displayName = "TinyASR Zipformer (Sherpa-ONNX, Portuguese)",
            languages = listOf("pt"),
            repo = "sherpa-onnx-tiny-asr-zipformer-pt-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 63_834_395L, "a12cee498937f4ab8dd21ce7b41171f46c60e4d78ed201b801d2debfa72f613e"),
                Triple("decoder.int8.onnx", 2_132_870L, "38e6f0c5732a846c1063dd127b2357603693d92200f2fc1bc5a94097ae793ef4"),
                Triple("joiner.int8.onnx", 2_693_519L, "2dd7ad126475641cc4cfeadd2ca49b80f3fec6f25abb5032b501180ab31370ea"),
                Triple("tokens.txt", 43_879L, "b3dccad9f3e6f492c76e189dd3d01086126e47ad5d41537ba2c12e6c73243630"),
            ),
            minRamMb = 2048,
            license = "TinyASR checkpoint (GPL-3.0)",
        ),
        sherpaPack(
            id = "sherpa-tinyasr-zipformer-zh",
            section = SECTION_ZIPFORMER,
            family = "transducer",
            displayName = "TinyASR Zipformer (Sherpa-ONNX, Chinese)",
            languages = listOf("zh"),
            repo = "sherpa-onnx-tiny-asr-zipformer-zh-hans-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 63_834_400L, "0e4e6012a77bc08ad0d1e2c3a8c5e2ba34d2390daaa0699651ed6c5f4c444800"),
                Triple("decoder.onnx", 24_221_547L, "728495c780eb6f772aa9c0426dfa194f46c11209f282035e4493df9392d30dd4"),
                Triple("joiner.int8.onnx", 4_300_648L, "67bc4c10e7f8066c061c4d2d2cd65e62565de744b8ccb057b1a234894e2cf68d"),
                Triple("tokens.txt", 64_441L, "8b02feeb1e4f35b11e37cb4b050eafa0a024866c9bccc4de164596fd3636eba4"),
            ),
            minRamMb = 2048,
            license = "TinyASR checkpoint (GPL-3.0)",
        ),

        // ---- Sherpa-ONNX · NeMo / Parakeet ----
        sherpaPack(
            id = "sherpa-parakeet-tdt-0.6b-v3",
            section = SECTION_NEMO,
            family = "transducer",
            displayName = "Parakeet TDT 0.6B v3 (Sherpa-ONNX, English, large)",
            languages = listOf("en"),
            repo = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 653_312_901L, "75746d7d8c3c386eb12e4a853f97bc821c577f2635aba078777ed3466c5dfd2f"),
                Triple("decoder.int8.onnx", 11_845_274L, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
                Triple("joiner.int8.onnx", 6_355_277L, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
                Triple("tokens.txt", 93_939L, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
            ),
            minRamMb = 4096,
            license = "NVIDIA Parakeet weights (CC BY 4.0)",
        ),
        sherpaPack(
            id = "sherpa-parakeet-tdt-0.6b-v2",
            section = SECTION_NEMO,
            family = "transducer",
            displayName = "Parakeet TDT 0.6B v2 (Sherpa-ONNX, English, large)",
            languages = listOf("en"),
            repo = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 652_282_309L, "928beda4b0aeebed5f577a60d7047a798228073fc3d32782ed3e7526f5760353"),
                Triple("decoder.int8.onnx", 7_257_753L, "4d097bae3bac5c96018d5293ba39f1b657296102b142affda40378f38b020f41"),
                Triple("joiner.int8.onnx", 1_739_080L, "77a29f3e5ac7d37074e0af465391b80f314015d5b97f0f90c6c7767f1d56f428"),
                Triple("tokens.txt", 9_384L, "ec182b70dd42113aff6c5372c75cac58c952443eb22322f57bbd7f53977d497d"),
            ),
            minRamMb = 4096,
            license = "NVIDIA Parakeet weights (CC BY 4.0)",
        ),
        sherpaPack(
            id = "sherpa-parakeet-tdt-110m-en",
            section = SECTION_NEMO,
            family = "transducer",
            displayName = "Parakeet TDT 110M (Sherpa-ONNX, English)",
            languages = listOf("en"),
            repo = "sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000",
            files = listOf(
                Triple("encoder.onnx", 456_050_698L, "db260f1073c654c37dd65006885d1ee98ff16c22463b1ef992bbcabc29780a3f"),
                Triple("decoder.onnx", 15_753_086L, "3da156bde41a04c94ef783e0bd92928e9974e08645b976a22d0c3e1063510249"),
                Triple("joiner.onnx", 5_596_854L, "b603765c0724a0768c378a23326dabbeb9cfea932d260e4fcc14384fa5fd5aff"),
                Triple("tokens.txt", 9_953L, "450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10"),
            ),
            minRamMb = 3072,
            license = "NVIDIA Parakeet weights (CC BY 4.0)",
        ),
        sherpaPack(
            id = "sherpa-fc-transducer-multi",
            section = SECTION_NEMO,
            family = "transducer",
            displayName = "Fast-Conformer Transducer (Sherpa-ONNX, 10 European languages)",
            languages = listOf("be", "de", "en", "es", "fr", "hr", "it", "pl", "ru", "uk"),
            repo = "sherpa-onnx-nemo-fast-conformer-transducer-be-de-en-es-fr-hr-it-pl-ru-uk-20k",
            files = listOf(
                Triple("encoder.onnx", 456_051_081L, "9fa2e25289439d2268e0dbfe2ccc9d4b23f61a32d7247bcceed8b897fb9de1c5"),
                Triple("decoder.onnx", 19_685_246L, "a4f9c320939fd01bd0d66cc9616623db3a5a746a31a5b2eaa7fd3491c7bf5c46"),
                Triple("joiner.onnx", 9_522_338L, "b7e6d636781a04bfb26a0bcd74d634f49de4173000a32d81a50da225a1b3413f"),
                Triple("tokens.txt", 24_057L, "bc7068b51c00a995dd9562385768b45a9f8ca41fffa5cb11137bdbcc04e7f6f0"),
            ),
            minRamMb = 3072,
            license = "NVIDIA NeMo models (CC BY 4.0 / NVIDIA terms)",
        ),
        sherpaPack(
            id = "sherpa-fc-ctc-multi",
            section = SECTION_NEMO,
            family = "nemo",
            displayName = "Fast-Conformer CTC (Sherpa-ONNX, 10 European languages)",
            languages = listOf("be", "de", "en", "es", "fr", "hr", "it", "pl", "ru", "uk"),
            repo = "sherpa-onnx-nemo-fast-conformer-ctc-be-de-en-es-fr-hr-it-pl-ru-uk-20k",
            files = listOf(
                Triple("model.onnx", 461_313_276L, "b0e77792202b0113e8439b5cff88e24119016f861425940a45f57568137dec4b"),
                Triple("tokens.txt", 24_057L, "bc7068b51c00a995dd9562385768b45a9f8ca41fffa5cb11137bdbcc04e7f6f0"),
            ),
            minRamMb = 3072,
            license = "NVIDIA NeMo models (CC BY 4.0 / NVIDIA terms)",
        ),
        sherpaPack(
            id = "sherpa-gigaam-v3-ru",
            section = SECTION_GIGAAM,
            family = "transducer",
            displayName = "GigaAM v3 (Sherpa-ONNX, Russian)",
            languages = listOf("ru"),
            repo = "sherpa-onnx-nemo-transducer-giga-am-v3-russian-2025-12-16",
            files = listOf(
                Triple("encoder.int8.onnx", 224_570_814L, "0ec54e5f130a91c0f228d21795ede10b31c992a1f73e45dcd827e843a71a9b50"),
                Triple("decoder.onnx", 3_331_651L, "5d1cfef155d8e07f213bd2f3229b5f6c5c29355c7fa5c1b9eb62cb1925725254"),
                Triple("joiner.onnx", 1_440_448L, "fd1d02f45c2ad3d6b67cc149811ad794ab4b020ed49a0a9e2790a8619d1cddd8"),
                Triple("tokens.txt", 196L, "17cc514451bcceac9c280068c71502f8448f99e9fb1456b8d0761651fd0392f2"),
            ),
            minRamMb = 2048,
            license = "GigaAM (Sber, see upstream LICENSE)",
        ),

        sherpaPack(
            id = "sherpa-gigaam-v4-ru-en",
            section = SECTION_GIGAAM,
            family = "transducer",
            displayName = "GigaAM v4 punct (Sherpa-ONNX, Russian/English)",
            languages = listOf("ru", "en"),
            repo = "sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28",
            files = listOf(
                Triple("encoder.int8.onnx", 240_077_125L, "fb46dc31e87e4984dae9a2505dceb2cb9bf7b45dc12992dd09425dc0a773ce9d"),
                Triple("decoder.onnx", 4_600_143L, "af4b2b18119edd8886f7f1707e425fdf6d33b04fecee10694946c097b75073d2"),
                Triple("joiner.onnx", 2_712_927L, "5dd00da87105cefba92ee239a04d6e1fdb8b22c3e8240223aa435da732828aee"),
                Triple("tokens.txt", 9_982L, "4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923"),
            ),
            minRamMb = 2048,
            license = "GigaAM v4 (MIT)",
        ),

        // ---- Sherpa-ONNX · Streaming (live, floating door) ----
        sherpaPack(
            id = "sherpa-streaming-zipformer-en",
            section = SECTION_STREAMING,
            family = "streaming-zipformer2",
            displayName = "Streaming Zipformer (Sherpa-ONNX, English, live)",
            languages = listOf("en"),
            repo = "sherpa-onnx-streaming-zipformer-en-2023-06-26",
            files = listOf(
                Triple("encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx", 71_083_163L, "563fde436d16cf7607cf408cd6b30909819d03162652ef389c2450ced3f45ac1"),
                Triple("decoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx", 1_307_236L, "98da299f471e38bb4e1a8df579b8cc9122d6039576a77e357b3c60f17dd83b02"),
                Triple("joiner-epoch-99-avg-1-chunk-16-left-128.int8.onnx", 259_335L, "d944208d660d67c8d72cd2acaeac971fa5ceb8c80e76c1968148846fedd6e297"),
                Triple("tokens.txt", 5_048L, "49e3c2646595fd907228b3c6787069658f67b17377c60aeb8619c4551b2316fb"),
            ),
            minRamMb = 2048,
            license = "Zipformer/icefall (Apache-2.0)",
            streaming = true,
        ),
        sherpaPack(
            id = "sherpa-streaming-zipformer-ru",
            section = SECTION_STREAMING,
            family = "streaming-zipformer2",
            displayName = "Streaming Zipformer small (Sherpa-ONNX, Russian, live)",
            languages = listOf("ru"),
            repo = "sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16",
            files = listOf(
                Triple("encoder.int8.onnx", 26_214_060L, "e0db705e94ec35d803b1df4f40cda23d064e1142977c80ab288430b109777a9d"),
                Triple("decoder.onnx", 2_093_080L, "89b3088a9e20e1ef7f2e85ce1a3478afe6a9c4ac57369cabcc4beb8e95328ea0"),
                Triple("joiner.int8.onnx", 259_417L, "b55784b071ab7512eab4c7c44e4f5478284ef33c83562cc6a249b972515a31e5"),
                Triple("tokens.txt", 6_388L, "93bbbc0bae6b78c0bbb743d4aa9fded3bb5ff3aac5f0200e3a769a5a05e0fdf6"),
            ),
            minRamMb = 2048,
            license = "Zipformer (Vosk ru export, Apache-2.0)",
            streaming = true,
        ),

        // ---- Sherpa-ONNX · Canary & Cohere ----
        sherpaPack(
            id = "sherpa-canary-180m-flash",
            section = SECTION_CANARY_COHERE,
            family = "canary",
            displayName = "Canary 180M Flash (Sherpa-ONNX, en/es/de/fr)",
            languages = listOf("en", "es", "de", "fr"),
            repo = "sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8",
            files = listOf(
                Triple("encoder.int8.onnx", 132_678_643L, "7a75b4e2a5857a6dcc0819503bbe3fad66943db4a3ccf21d3f27c633667d303f"),
                Triple("decoder.int8.onnx", 74_437_848L, "e41a2ab9c0c2fe81a1e8ade5a45fb02a74bc4db7d1f91b89a54a25e2cf79cba2"),
                Triple("tokens.txt", 53_555L, "2dae6fc7815f9640645e0c765522b278ee0cef49b482d91f6913e334628d3e77"),
            ),
            minRamMb = 2048,
            license = "NVIDIA Canary (CC BY 4.0)",
        ),
        sherpaPack(
            id = "sherpa-cohere-transcribe-nano",
            section = SECTION_CANARY_COHERE,
            family = "cohere",
            displayName = "Cohere Transcribe 2.0 Nano (Sherpa-ONNX, 14 languages, large)",
            languages = listOf("ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh"),
            repo = "sherpa-onnx-cohere-transcribe-2.0-nano-int8",
            files = listOf(
                Triple("cohere-encoder.int8.onnx", 754_558_826L, "7625f9d004119645e2060e4838ac89eeece62b7908d69b210a4d33af56723104"),
                Triple("cohere-decoder.int8.onnx", 199_935_724L, "2cf352c3c11f894d5bee528a5adbaa66751dd541655996085e3fb0d7a52ed706"),
                Triple("tokens.txt", 207_432L, "21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899"),
            ),
            minRamMb = 6144,
            license = "Cohere Transcribe (Apache-2.0 upstream)",
        ),
    )

    fun byId(id: String?): ModelDescriptor? = packs.firstOrNull { it.id == id }

    /** All languages any pack declares (excluding the "auto" sentinel). */
    fun allLanguages(): List<String> =
        packs.flatMap { it.languages }.distinct().sorted()
}
