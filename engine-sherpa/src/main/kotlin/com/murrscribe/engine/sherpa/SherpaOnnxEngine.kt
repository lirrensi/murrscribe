package com.murrscribe.engine.sherpa

import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineCanaryModelConfig
import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineDolphinModelConfig
import com.k2fsa.sherpa.onnx.OfflineFireRedAsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineZipformerCtcModelConfig
import com.murrscribe.core.AsrEngine
import com.murrscribe.core.AsrSession
import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.LoadRequest
import com.murrscribe.core.Transcript
import com.murrscribe.core.Word
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One downloaded Sherpa model pack, resolved to concrete files.
 *
 * [family] is the Sherpa config *shape*: transducer, whisper, moonshine,
 * sensevoice, paraformer, nemo (single-graph CTC), zipformerctc, canary,
 * cohere, firered, dolphin. [files] maps config roles (encoder, decoder,
 * joiner, model, preprocessor, uncachedDecoder, cachedDecoder,
 * mergedDecoder) to absolute paths.
 */
data class SherpaPackConfig(
    val family: String,
    val files: Map<String, String>,
    val tokens: String?,
    val modelType: String = "",
    val language: String? = null,
    val numThreads: Int = 2,
    val featureDim: Int = 80,
) {
    fun requiredRoles(): List<String> = when (family) {
        "transducer" -> listOf("encoder", "decoder", "joiner")
        "whisper", "canary", "cohere", "firered" -> listOf("encoder", "decoder")
        "moonshine" ->
            if (files.containsKey("mergedDecoder")) listOf("encoder", "mergedDecoder")
            else listOf("preprocessor", "encoder", "uncachedDecoder", "cachedDecoder")
        else -> listOf("model") // sensevoice, paraformer, nemo, zipformerctc, dolphin
    }

    fun missingFiles(): List<String> {
        val missing = mutableListOf<String>()
        for (role in requiredRoles()) {
            val path = files[role]
            if (path.isNullOrBlank() || !File(path).let { it.exists() && it.length() > 0 }) {
                missing += "$role=${path ?: "<unset>"}"
            }
        }
        if (tokens != null && !File(tokens).let { it.exists() && it.length() > 0 }) {
            missing += "tokens=$tokens"
        }
        return missing
    }

    companion object {
        val ROLE_KEYS = setOf(
            "encoder", "decoder", "joiner", "model",
            "preprocessor", "uncachedDecoder", "cachedDecoder", "mergedDecoder",
        )

        /** Normalized family name (lowercase, no separators). */
        fun normalizeFamily(family: String): String =
            family.lowercase().replace("-", "").replace("_", "").replace(" ", "")

        fun fromDirectory(
            dir: File,
            familyRaw: String,
            language: String? = null,
            modelTypeOverride: String? = null,
            numThreads: Int = 2,
            featureDimOverride: Int? = null,
            overrides: Map<String, String> = emptyMap(),
        ): SherpaPackConfig {
            require(dir.isDirectory) { "sherpa pack dir does not exist: ${dir.absolutePath}" }
            val all = (dir.listFiles()?.toList().orEmpty())
        fun byName(predicate: (String) -> Boolean): File? =
            all.filter { predicate(it.name.lowercase()) }
                .sortedWith(compareBy({ f -> if (f.name.contains("int8")) 0 else 1 }, { it.name }))
                .firstOrNull()

            fun role(name: String, vararg needles: String): String? {
                overrides[name]?.let { return it }
                return byName { n -> needles.any { n.contains(it) } }?.absolutePath
            }

            val family = normalizeFamily(familyRaw)
            val dirName = dir.name.lowercase()
            val files = mutableMapOf<String, String>()
            val tokens = overrides["tokens"]
                ?: byName { it == "tokens.txt" || it.endsWith("-tokens.txt") || it.contains("tokens") }?.absolutePath

            val modelType: String = when (family) {
                "transducer" -> {
                    role("encoder", "encoder")?.let { files["encoder"] = it }
                    role("decoder", "decoder")?.let { files["decoder"] = it }
                    role("joiner", "joiner")?.let { files["joiner"] = it }
                    modelTypeOverride
                        ?: if (listOf("parakeet", "nemo", "giga").any { dirName.contains(it) }) {
                            "nemo_transducer"
                        } else {
                            "transducer"
                        }
                }
                "whisper", "canary", "cohere", "firered" -> {
                    role("encoder", "encoder")?.let { files["encoder"] = it }
                    role("decoder", "decoder")?.let { files["decoder"] = it }
                    when (family) {
                        "whisper" -> "whisper"
                        else -> ""
                    }
                }
                "moonshine" -> {
                    role("preprocessor", "preprocess")?.let { files["preprocessor"] = it }
                    (overrides["encoder"] ?: byName { it.contains("encode") || it.contains("encoder_model") }?.absolutePath)
                        ?.let { files["encoder"] = it }
                    role("uncachedDecoder", "uncached")?.let { files["uncachedDecoder"] = it }
                    role("cachedDecoder", "cached")?.let { files["cachedDecoder"] = it }
                    role("mergedDecoder", "merged")?.let { files["mergedDecoder"] = it }
                    ""
                }
                else -> { // single-graph families
                    (overrides["model"] ?: byName { it == "model.int8.onnx" || it == "model.onnx" || it.startsWith("model.") }?.absolutePath)
                        ?.let { files["model"] = it }
                    when (family) {
                        "paraformer" -> "paraformer"
                        else -> ""
                    }
                }
            }

            val featureDim = featureDimOverride
                ?: if (modelType == "nemo_transducer" && dirName.contains("parakeet")) 128 else 80

            return SherpaPackConfig(
                family = family,
                files = files,
                tokens = tokens,
                modelType = modelTypeOverride ?: modelType,
                language = language,
                numThreads = numThreads,
                featureDim = featureDim,
            )
        }

        /** Guesses the family from a pack directory name when the catalog didn't say. */
        fun inferFamily(dir: File): String {
            val n = dir.name.lowercase()
            return when {
                n.contains("moonshine") -> "moonshine"
                n.contains("whisper") -> "whisper"
                n.contains("sense") -> "sensevoice"
                n.contains("paraformer") -> "paraformer"
                n.contains("canary") -> "canary"
                n.contains("cohere") -> "cohere"
                n.contains("dolphin") -> "dolphin"
                else -> "transducer"
            }
        }
    }
}

/**
 * Sherpa-ONNX adapter — THE unified ONNX speech engine (Parakeet, Whisper,
 * Moonshine, SenseVoice, Zipformer, Canary, …): one adapter per Sherpa
 * config shape, model packs downloaded only, all native work confined to
 * one owned worker (Dispatchers.Default), recognizer explicitly released.
 *
 * Pin: runtimes/sherpa-onnx-1.13.8.aar via scripts/fetch-sherpa.ps1.
 * NEVER add regular onnxruntime-android (duplicate libonnxruntime.so).
 */
class SherpaOnnxEngine : AsrEngine {
    override val id: String = "sherpa-onnx"
    override val displayName: String = "Sherpa-ONNX (Parakeet/Whisper/…)"

    override val isAvailable: Boolean
        get() = try {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
            true
        } catch (e: Throwable) {
            false
        }

    @Volatile private var recognizer: OfflineRecognizer? = null
    @Volatile private var onlineRecognizer: OnlineRecognizer? = null
    @Volatile private var onlineKey: String? = null
    @Volatile private var packLanguages: List<String> = emptyList()
    @Volatile private var packFamily: String? = null
    @Volatile private var loadedKey: String? = null

    override fun supportsLanguage(language: String): Boolean =
        packLanguages.isEmpty() ||
            packLanguages.any { it.equals(language, ignoreCase = true) }

    override suspend fun load(request: LoadRequest) {
        val packDir = File(request.packDir ?: request.modelPath)
        val dir = if (packDir.isDirectory) packDir else requireNotNull(packDir.parentFile) {
            "sherpa: pack path has no parent dir: ${packDir.absolutePath}"
        }
        val familyRaw = request.family
            ?: request.extras["family"]
            ?: SherpaPackConfig.inferFamily(dir)
        if (SherpaPackConfig.normalizeFamily(familyRaw).startsWith("streaming")) {
            loadOnline(dir, familyRaw, request)
            return
        }
        val overrides = request.extras.filterKeys {
            it in SherpaPackConfig.ROLE_KEYS || it == "tokens"
        }
        val config = SherpaPackConfig.fromDirectory(
            dir = dir,
            familyRaw = familyRaw,
            language = request.language ?: request.extras["language"],
            modelTypeOverride = request.extras["modelType"],
            numThreads = request.extras["numThreads"]?.toIntOrNull() ?: 2,
            featureDimOverride = request.extras["featureDim"]?.toIntOrNull(),
            overrides = overrides,
        )
        val key = listOf(
            dir.absolutePath, config.family, config.modelType,
            config.language ?: "", config.numThreads, config.featureDim,
        ).joinToString("|")
        if (key == loadedKey && recognizer != null) return // same pack already resident

        val missing = config.missingFiles()
        if (missing.isNotEmpty()) {
            throw AsrUnavailableException(
                "sherpa pack incomplete in ${dir.absolutePath} (family=${config.family}): missing $missing",
            )
        }
        val modelConfig = buildModelConfig(config, request.extras)
        val feat = FeatureConfig(sampleRate = 16_000, featureDim = config.featureDim)
        val created = withContext(Dispatchers.Default) {
            try {
                OfflineRecognizer(
                    null,
                    OfflineRecognizerConfig(
                        featConfig = feat,
                        modelConfig = modelConfig,
                        decodingMethod = "greedy_search",
                    ),
                )
            } catch (e: Throwable) {
                throw AsrUnavailableException("sherpa recognizer creation failed: ${e.message}")
            }
        }
        withContext(Dispatchers.Default) { recognizer?.release() }
        recognizer = created
        loadedKey = key
        packFamily = config.family
        packLanguages = request.extras["languages"]
            ?.split(",")?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }
            ?: listOfNotNull(request.language?.lowercase())
        Log.d(TAG, "sherpa pack loaded: family=${config.family} modelType=${config.modelType} dir=${dir.name}")
    }

    override suspend fun newSession(language: String?): AsrSession {
        val engine = recognizer
            ?: throw AsrUnavailableException("sherpa models not loaded (download a pack in Setup)")
        return object : AsrSession {
            private val chunks = mutableListOf<ShortArray>()
            @Volatile private var cancelled = false

            override suspend fun push(samples: ShortArray) {
                chunks += samples.copyOf()
            }

            override suspend fun finish(): Transcript {
                if (cancelled) throw AsrUnavailableException("sherpa session cancelled")
                val total = chunks.sumOf { it.size }
                val floats = FloatArray(total)
                var off = 0
                for (c in chunks) {
                    for (i in c.indices) floats[off + i] = c[i] / 32768f
                    off += c.size
                }
                chunks.clear()
                return withContext(Dispatchers.Default) {
                    val stream = engine.createStream()
                    try {
                        stream.acceptWaveform(floats, 16_000)
                        engine.decode(stream)
                        val r = engine.getResult(stream)
                        val words = deriveWords(r.tokens, r.timestamps)
                        val lang = r.lang.takeIf { it.isNotBlank() } ?: language
                        Transcript(
                            text = r.text.trim(),
                            language = lang,
                            words = words,
                            rawText = r.text.trim(),
                        )
                    } catch (e: AsrUnavailableException) {
                        throw e
                    } catch (e: Throwable) {
                        throw AsrUnavailableException("sherpa decode failed: ${e.message}")
                    } finally {
                        runCatching { stream.release() }
                    }
                }
            }

            override fun cancel() {
                cancelled = true
                chunks.clear()
            }
        }
    }

    override fun close() {
        recognizer?.release()
        recognizer = null
        loadedKey = null
        onlineRecognizer?.release()
        onlineRecognizer = null
        onlineKey = null
    }

    // --- streaming (online) packs -------------------------------------------

    override val supportsStreaming: Boolean
        get() = onlineRecognizer != null

    override suspend fun newStreamingSession(language: String?): AsrSession {
        val engine = onlineRecognizer
            ?: throw AsrUnavailableException(
                "sherpa online recognizer not loaded (download a streaming pack in Setup)",
            )
        val stream = withContext(Dispatchers.Default) { engine.createStream() }
        return SherpaStreamingSession(engine, stream, language)
    }

    private suspend fun loadOnline(dir: File, familyRaw: String, request: LoadRequest) {
        val fam = SherpaPackConfig.normalizeFamily(familyRaw)
        val modelType = when {
            fam.contains("zipformer2") -> "zipformer2"
            fam.contains("nemo") -> "nemo_transducer"
            else -> throw AsrUnavailableException("sherpa: unsupported streaming family '$familyRaw'")
        }
        fun findFile(vararg needles: String): File? =
            dir.listFiles().orEmpty()
                .filter { f -> needles.any { f.name.lowercase().contains(it) } }
                .sortedWith(
                    compareBy(
                        { f: File -> if (f.name.contains("int8")) 0 else 1 },
                        { it.name },
                    ),
                )
                .firstOrNull()
        val encoder = findFile("encoder") ?: throw AsrUnavailableException("sherpa streaming: no encoder in ${dir.name}")
        val decoder = findFile("decoder") ?: throw AsrUnavailableException("sherpa streaming: no decoder in ${dir.name}")
        val joiner = findFile("joiner") ?: throw AsrUnavailableException("sherpa streaming: no joiner in ${dir.name}")
        val tokens = findFile("tokens") ?: throw AsrUnavailableException("sherpa streaming: no tokens in ${dir.name}")
        val key = listOf(dir.absolutePath, fam, modelType).joinToString("|")
        if (key == onlineKey && onlineRecognizer != null) return
        val created = withContext(Dispatchers.Default) {
            try {
                OnlineRecognizer(
                    null,
                    OnlineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
                        modelConfig = OnlineModelConfig(
                            transducer = OnlineTransducerModelConfig(
                                encoder = encoder.absolutePath,
                                decoder = decoder.absolutePath,
                                joiner = joiner.absolutePath,
                            ),
                            tokens = tokens.absolutePath,
                            numThreads = 2,
                            modelType = modelType,
                        ),
                        enableEndpoint = false,
                        decodingMethod = "greedy_search",
                    ),
                )
            } catch (e: Throwable) {
                throw AsrUnavailableException("sherpa online recognizer creation failed: ${e.message}")
            }
        }
        withContext(Dispatchers.Default) { onlineRecognizer?.release() }
        onlineRecognizer = created
        onlineKey = key
        packFamily = fam
        packLanguages = request.extras["languages"]
            ?.split(",")?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }
            ?: listOfNotNull(request.language?.lowercase())
        Log.d(TAG, "sherpa ONLINE pack loaded: family=$fam modelType=$modelType dir=${dir.name}")
    }

    private fun deriveWords(tokens: Array<String>, timestamps: FloatArray): List<Word> {
        if (tokens.isEmpty() || timestamps.size != tokens.size) return emptyList()
        return tokens.mapIndexedNotNull { i, raw ->
            val t = raw.replace("▁", "").replace("<unk>", "").trim()
            if (t.isEmpty() || t.startsWith("<")) null
            else Word(t, (timestamps[i] * 1000).toLong(), null)
        }
    }

    private fun buildModelConfig(c: SherpaPackConfig, extras: Map<String, String>): OfflineModelConfig {
        fun f(role: String): String = c.files[role].orEmpty()
        val tokens = c.tokens.orEmpty()
        return when (c.family) {
            "transducer" -> OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = f("encoder"), decoder = f("decoder"), joiner = f("joiner"),
                ),
                tokens = tokens, modelType = c.modelType, numThreads = c.numThreads,
            )
            "whisper" -> OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = f("encoder"), decoder = f("decoder"),
                    language = c.language ?: "en",
                    task = extras["task"] ?: "transcribe",
                    enableTokenTimestamps = extras["tokenTimestamps"] == "true",
                ),
                tokens = tokens, modelType = "whisper", numThreads = c.numThreads,
            )
            "moonshine" -> OfflineModelConfig(
                moonshine = OfflineMoonshineModelConfig(
                    preprocessor = f("preprocessor"), encoder = f("encoder"),
                    uncachedDecoder = f("uncachedDecoder"), cachedDecoder = f("cachedDecoder"),
                    mergedDecoder = f("mergedDecoder"),
                ),
                tokens = tokens, numThreads = c.numThreads,
            )
            "sensevoice", "sense-voice" -> OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = f("model"),
                    language = c.language ?: extras["language"] ?: "",
                    useInverseTextNormalization = extras["useItn"] != "false",
                ),
                tokens = tokens, numThreads = c.numThreads,
            )
            "paraformer" -> OfflineModelConfig(
                paraformer = OfflineParaformerModelConfig(model = f("model")),
                tokens = tokens, modelType = "paraformer", numThreads = c.numThreads,
            )
            "nemo" -> OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(model = f("model")),
                tokens = tokens, numThreads = c.numThreads,
            )
            "zipformerctc" -> OfflineModelConfig(
                zipformerCtc = OfflineZipformerCtcModelConfig(model = f("model")),
                tokens = tokens, numThreads = c.numThreads,
            )
            "canary" -> OfflineModelConfig(
                canary = OfflineCanaryModelConfig(
                    encoder = f("encoder"), decoder = f("decoder"),
                    srcLang = c.language ?: "en",
                    tgtLang = extras["tgtLang"] ?: "en",
                    usePnc = extras["usePnc"] != "false",
                ),
                tokens = tokens, numThreads = c.numThreads,
            )
            "cohere" -> OfflineModelConfig(
                cohereTranscribe = OfflineCohereTranscribeModelConfig(
                    encoder = f("encoder"), decoder = f("decoder"),
                    language = c.language ?: extras["language"] ?: "",
                ),
                tokens = tokens, numThreads = c.numThreads,
            )
            "firered", "fireredasr" -> OfflineModelConfig(
                fireRedAsr = OfflineFireRedAsrModelConfig(
                    encoder = f("encoder"), decoder = f("decoder"),
                ),
                tokens = tokens, numThreads = c.numThreads,
            )
            "dolphin" -> OfflineModelConfig(
                dolphin = OfflineDolphinModelConfig(model = f("model")),
                tokens = tokens, numThreads = c.numThreads,
            )
            else -> throw AsrUnavailableException(
                "sherpa: unsupported family '${c.family}' (expected transducer|whisper|moonshine|sensevoice|paraformer|nemo|zipformerctc|canary|cohere|firered|dolphin)",
            )
        }
    }

    private companion object {
        const val TAG = "SherpaEngine"
    }
}
