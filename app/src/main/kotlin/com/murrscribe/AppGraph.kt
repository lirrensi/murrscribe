package com.murrscribe

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.murrscribe.asr.TinyAsr
import com.murrscribe.audio.AndroidAudioSource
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
import com.murrscribe.textrules.KotlinTextPostProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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

    // --- IME voice-bar state (ported Whisper+ behaviour) ---
    private val imePrefs: SharedPreferences =
        context.getSharedPreferences("murrscribe_ime", Context.MODE_PRIVATE)

    var imeAutoMode: Boolean
        get() = imePrefs.getBoolean("ime_mode_auto", false)
        set(value) {
            imePrefs.edit().putBoolean("ime_mode_auto", value).apply()
        }

    var imeActiveSlot: Int
        get() = imePrefs.getInt("ime_active_slot", 1)
        set(value) {
            imePrefs.edit().putInt("ime_active_slot", if (value == 2) 2 else 1).apply()
        }

    fun imeSlotLanguage(slot: Int): String {
        val key = if (slot == 2) "ime_slot2_language" else "ime_slot1_language"
        imePrefs.getString(key, null)?.let { return it }
        // Legacy setup-spinner preference seeds slot 1 on first run.
        if (slot == 1) prefs.getString("selected_language", null)?.let { return it }
        return if (slot == 2) "ru" else "en"
    }

    fun setImeSlotLanguage(slot: Int, language: String) {
        val key = if (slot == 2) "ime_slot2_language" else "ime_slot1_language"
        imePrefs.edit().putString(key, language.lowercase()).apply()
    }

    /** The language dictation uses: the active IME slot's language. */
    var selectedLanguage: String
        get() = imeSlotLanguage(imeActiveSlot)
        set(value) {
            setImeSlotLanguage(imeActiveSlot, value.lowercase())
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
        DefaultCatalog.byId(selectedPackId) ?: DefaultCatalog.byId(DefaultCatalog.DEFAULT_PACK_ID)!!

    /** Coordinator wired with Kotlin text rules (raw fallback built in). */
    fun coordinatorFor(engine: com.murrscribe.core.AsrEngine): DictationCoordinator =
        DictationCoordinator(engine, KotlinTextPostProcessor())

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
     * The one engine-selection helper both doors share:
     * selected pack first, then any installed pack (tinyasr default first),
     * finally the labelled fake. [language] hint wins when the pack covers
     * it; otherwise the user's selected language is used.
     */
    suspend fun transcribeBest(
        samples: ShortArray,
        language: String? = null,
        translate: Boolean = false,
    ): Pair<Transcript, String> {
        val candidates = buildList {
            add(selectedPack())
            DefaultCatalog.packs.filter { isPackInstalled(it) }.forEach { add(it) }
        }.distinctBy { it.id }

        var lastError: Exception? = null
        for (pack in candidates) {
            if (!isPackInstalled(pack)) continue
            val lang = languageFor(pack, language)
            try {
                val transcript = withContext(Dispatchers.Default) {
                    when (pack.engineId) {
                        "tinyasr" -> {
                            val (packFile, vadFile) = tinyPathsFor(pack)
                            tinyAsrEngine.load(LoadRequest(packFile.absolutePath, vadFile.absolutePath, lang))
                            coordinatorFor(tinyAsrEngine).transcribe(samples, lang)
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
                            coordinatorFor(sherpaEngine).transcribe(samples, lang)
                        }
                        else -> throw AsrUnavailableException("unsupported pack engine ${pack.engineId}")
                    }
                }
                return transcript to pack.displayName
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                continue
            }
        }
        val fake = withContext(Dispatchers.Default) {
            coordinatorFor(fakeEngine).transcribe(samples, language ?: selectedLanguage)
        }
        val suffix = lastError?.message?.let { " (last error: $it)" } ?: ""
        return fake to "fake (no usable model pack installed$suffix)"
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
}

class MurrscribeApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        // Floating door (feature module) transcribes through the same graph.
        FloatingHost.transcriber = FloatingTranscriber { samples, language ->
            graph.transcribeBest(samples, language).first.text
        }
    }
}

fun Context.appGraph(): AppGraph = (applicationContext as MurrscribeApplication).graph
