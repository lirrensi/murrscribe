package com.murrscribe

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.murrscribe.asr.TinyAsr
import com.murrscribe.audio.AndroidAudioSource
import com.murrscribe.core.AsrEngine
import com.murrscribe.core.AsrUnavailableException
import com.murrscribe.core.DefaultCatalog
import com.murrscribe.core.LoadRequest
import com.murrscribe.core.ModelDescriptor
import com.murrscribe.core.DictationCoordinator
import com.murrscribe.core.Transcript
import com.murrscribe.engine.fake.FakeAsrEngine
import com.murrscribe.engine.remote.RemoteAsrEngine
import com.murrscribe.engine.sherpa.SherpaOnnxEngine
import com.murrscribe.engine.tinyasr.TinyAsrEngine
import com.murrscribe.feature.floating.FloatingHost
import com.murrscribe.feature.floating.FloatingTranscriber
import com.murrscribe.setup.RemoteCatalog
import com.murrscribe.textrules.KotlinTextPostProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/** Manual DI container (solo-dev simple, no framework magic). */
class AppGraph(private val context: Context) {

    val audioSource = AndroidAudioSource()
    val fakeEngine = FakeAsrEngine()
    val tinyAsrEngine = TinyAsrEngine()
    val sherpaEngine = SherpaOnnxEngine()
    val remoteEngine = RemoteAsrEngine()

    private val prefs: SharedPreferences =
        context.getSharedPreferences("murrscribe_setup", Context.MODE_PRIVATE)

    var selectedPackId: String
        get() = prefs.getString("selected_pack_id", null) ?: DefaultCatalog.DEFAULT_PACK_ID
        set(value) {
            prefs.edit().putString("selected_pack_id", value).apply()
        }

    /**
     * Live model catalog: the last validated remote index fetched from Git
     * (cached), else the bundled DefaultCatalog. Setup refreshes it via
     * [RemoteCatalog.fetch]; everything else just reads this list.
     */
    var catalogPacks: List<ModelDescriptor> =
        RemoteCatalog.loadCached(context) ?: DefaultCatalog.packs
        private set

    fun catalogById(id: String?): ModelDescriptor? =
        catalogPacks.firstOrNull { it.id == id } ?: DefaultCatalog.byId(id)

    fun allCatalogLanguages(): List<String> =
        catalogPacks.flatMap { it.languages }
            .map { it.substringBefore("-").substringBefore("_").lowercase() }
            .distinct().sorted()

    /** Swaps in a freshly fetched index. True when anything actually changed. */
    fun applyRemoteCatalog(packs: List<ModelDescriptor>): Boolean {
        if (packs.isEmpty()) return false
        val changed = packs != catalogPacks
        if (changed) catalogPacks = packs
        return changed
    }

    // --- IME voice-bar state (ported Whisper+ behaviour) ---
    private val imePrefs: SharedPreferences =
        context.getSharedPreferences("murrscribe_ime", Context.MODE_PRIVATE)

    var imeAutoMode: Boolean
        get() = imePrefs.getBoolean("ime_mode_auto", false)
        set(value) {
            imePrefs.edit().putBoolean("ime_mode_auto", value).apply()
        }

    /**
     * The language dictation uses, as picked by the IME bar's language
     * picker (or the Setup spinner — same preference). The old 1/2 preset
     * slots were retired in favour of that single picker (owner call).
     */
    var selectedLanguage: String
        get() = prefs.getString("selected_language", null) ?: "en"
        set(value) {
            prefs.edit().putString("selected_language", value.lowercase()).apply()
        }

    /**
     * Model storage lives OUTSIDE the APK (owner decision). We deliberately
     * keep the current app's external files dir so an in-place update on a
     * phone that already downloaded en-ru-uk.tzf keeps working; a future
     * migration to internal no-backup storage is an explicit decision.
     */
    fun modelsDir(): File =
        context.getExternalFilesDir(null) ?: File(context.filesDir, "models")

    /** Pack layout: tinyasr packs under tinyasr/<id>/, sherpa under sherpa/<id>/. */
    fun packDir(descriptor: ModelDescriptor): File = when (descriptor.engineId) {
        "tinyasr" -> File(modelsDir(), "tinyasr/${descriptor.id}")
        "sherpa-onnx" -> File(modelsDir(), "sherpa/${descriptor.id}")
        else -> File(modelsDir(), descriptor.id)
    }

    fun packFiles(descriptor: ModelDescriptor): List<File> =
        descriptor.files.map { File(packDir(descriptor), it.finalName) }

    /** Legacy root location of the original Java app's tinyasr pack. */
    fun tinyModelFiles(): Pair<File, File> =
        File(modelsDir(), TinyAsr.MODEL_FILE) to File(modelsDir(), TinyAsr.VAD_FILE)

    fun tinyModelsPresent(): Boolean {
        val (pack, vad) = tinyModelFiles()
        return pack.length() > 0 && vad.length() > 0
    }

    fun isPackInstalled(descriptor: ModelDescriptor): Boolean {
        // Backward compat: the original app's root-level default pack counts.
        if (descriptor.id == DefaultCatalog.DEFAULT_PACK_ID && tinyModelsPresent()) return true
        val dir = packDir(descriptor)
        if (!File(dir, ".ready").exists()) return false
        return packFiles(descriptor).all { it.length() > 0 }
    }

    fun selectedPack(): ModelDescriptor =
        catalogById(selectedPackId)
            ?: catalogById(DefaultCatalog.DEFAULT_PACK_ID)
            ?: catalogPacks.firstOrNull()
            ?: DefaultCatalog.packs.first()

    /** Coordinator wired with Kotlin text rules (raw fallback built in). */
    fun coordinatorFor(engine: AsrEngine): DictationCoordinator =
        DictationCoordinator(engine, KotlinTextPostProcessor())

    /** True when any 64 ms window carries speech-like energy (RMS > ~0.8%). */
    fun hasSpeechEnergy(samples: ShortArray): Boolean {
        var i = 0
        while (i < samples.size) {
            val end = minOf(i + 1024, samples.size)
            var sumSq = 0.0
            for (j in i until end) sumSq += samples[j].toDouble() * samples[j].toDouble()
            val rms = sqrt(sumSq / maxOf(1, end - i)) / 32768.0
            if (rms > 0.008) return true
            i = end
        }
        return false
    }

    private fun languageFor(pack: ModelDescriptor, hint: String?): String {
        fun inPack(code: String?): Boolean {
            if (code.isNullOrBlank() || code.equals("auto", ignoreCase = true)) return false
            val base = code.substringBefore("-").substringBefore("_").lowercase()
            return pack.languages.any {
                it.equals(base, ignoreCase = true) || it.equals("auto", ignoreCase = true)
            }
        }
        return when {
            inPack(hint) -> hint!!
            inPack(selectedLanguage) -> selectedLanguage
            pack.languages.firstOrNull { !it.equals("auto", true) } != null ->
                pack.languages.first { !it.equals("auto", true) }
            else -> "en"
        }
    }

    /**
     * The one engine-selection helper both doors share. Order: selected
     * pack, then any other installed pack. A pack that returns *blank*
     * text despite speech energy in the audio is not the end: retry it
     * once on speech-trimmed, peak-normalized audio (short utterances at
     * device capture levels can fall under tinyasr's baked-in Silero
     * thresholds — see docs/FAIL_CASES.md case 001),
     * then fall through to the next installed engine (e.g. Sherpa Whisper,
     * which has no VAD gate). The fake engine is only ever reached when
     * no usable pack is installed at all.
     */
    suspend fun transcribeBest(
        samples: ShortArray,
        language: String? = null,
        translate: Boolean = false,
        hasSpeechEnergy: Boolean = false,
    ): Pair<Transcript, String> {
        val candidates = buildList {
            add(selectedPack())
            catalogPacks.filter { isPackInstalled(it) }.forEach { add(it) }
        }.distinctBy { it.id }

        var lastError: Exception? = null
        var lastBlank: Pair<Transcript, String>? = null
        for (pack in candidates) {
            if (!isPackInstalled(pack)) continue
            val lang = languageFor(pack, language)
            try {
                val result = withContext(Dispatchers.Default) {
                    val coordinator = coordinatorForLoaded(pack, lang, translate)
                    var transcript = coordinator.transcribe(samples, lang)
                    if (transcript.text.isBlank() && hasSpeechEnergy) {
                        val trimmed = trimToSpeech(samples)
                        val (boosted, gain) = normalizePeak(trimmed)
                        if (gain > 1.5f || boosted.size != samples.size) {
                            Log.d(
                                TAG,
                                "empty from ${pack.id}: retry trimmed+gain x$gain " +
                                    "samples=${boosted.size}",
                            )
                            val retry = coordinator.transcribe(boosted, lang)
                            if (retry.text.isNotBlank()) transcript = retry
                        }
                    }
                    transcript
                }
                if (result.text.isNotBlank()) return result to pack.displayName
                Log.d(TAG, "empty result from ${pack.id} (lang=$lang); trying next engine")
                lastBlank = result to pack.displayName
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                continue
            }
        }
        lastBlank?.let { return it }
        val fake = withContext(Dispatchers.Default) {
            coordinatorFor(fakeEngine).transcribe(samples, language ?: selectedLanguage)
        }
        val suffix = lastError?.message?.let { " (last error: $it)" } ?: ""
        return fake to "fake (no usable model pack installed$suffix)"
    }

    private suspend fun coordinatorForLoaded(
        pack: ModelDescriptor,
        lang: String,
        translate: Boolean,
    ): DictationCoordinator = when (pack.engineId) {
        "tinyasr" -> {
            val (packFile, vadFile) = tinyPathsFor(pack)
            tinyAsrEngine.load(LoadRequest(packFile.absolutePath, vadFile.absolutePath, lang))
            coordinatorFor(tinyAsrEngine)
        }
        "sherpa-onnx" -> {
            val dir = packDir(pack)
            sherpaEngine.load(
                LoadRequest(
                    modelPath = dir.absolutePath,
                    language = lang,
                    packDir = dir.absolutePath,
                    family = pack.family,
                    extras = mapOf(
                        "languages" to pack.languages.joinToString(","),
                        "task" to if (translate) "translate" else "transcribe",
                    ),
                ),
            )
            coordinatorFor(sherpaEngine)
        }
        else -> throw AsrUnavailableException("unsupported pack engine ${pack.engineId}")
    }

    /** Slices to first..last speech-energy window (±300 ms pad). */
    private fun trimToSpeech(samples: ShortArray): ShortArray {
        val window = 160
        var first = -1
        var last = -1
        var i = 0
        while (i < samples.size) {
            var peak = 0
            val end = minOf(i + window, samples.size)
            for (j in i until end) {
                val a = abs(samples[j].toInt())
                if (a > peak) peak = a
            }
            if (peak > 800) {
                if (first < 0) first = i
                last = end
            }
            i = end
        }
        if (first < 0) return samples
        val pad = 4_800
        val from = maxOf(0, first - pad)
        val to = minOf(samples.size, last + pad)
        return if (from == 0 && to == samples.size) samples else samples.copyOfRange(from, to)
    }

    /** Peak-normalizes to ~0.85 full scale, gain capped at 12x. */
    private fun normalizePeak(samples: ShortArray): Pair<ShortArray, Float> {
        var peak = 0
        for (s in samples) {
            val a = abs(s.toInt())
            if (a > peak) peak = a
        }
        if (peak == 0) return samples to 1f
        val peakFloat = peak / 32768f
        val gain = (0.85f / peakFloat).coerceIn(1f, 12f)
        if (gain <= 1.01f) return samples to gain
        val boosted = ShortArray(samples.size) { i ->
            (samples[i] * gain).toInt().coerceIn(-32767, 32767).toShort()
        }
        return boosted to gain
    }

    private fun tinyPathsFor(pack: ModelDescriptor): Pair<File, File> {
        val dir = packDir(pack)
        val packFile = pack.files.firstOrNull { it.finalName.endsWith(".tzf") }
            ?.let { File(dir, it.finalName) }
        val vadFile = pack.files.firstOrNull { it.finalName == TinyAsr.VAD_FILE }
            ?.let { File(dir, it.finalName) }
        if (packFile != null && vadFile != null && packFile.length() > 0 && vadFile.length() > 0) {
            return packFile to vadFile
        }
        // Legacy root pack (pre-rewrite downloads).
        return tinyModelFiles()
    }

    private companion object {
        const val TAG = "MurrGraph"
    }
}

class MurrscribeApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        // Floating door (feature module) transcribes through the same graph.
        FloatingHost.transcriber = FloatingTranscriber { samples, language ->
            graph.transcribeBest(
                samples,
                language,
                hasSpeechEnergy = graph.hasSpeechEnergy(samples),
            ).first.text
        }
    }
}

fun Context.appGraph(): AppGraph = (applicationContext as MurrscribeApplication).graph
