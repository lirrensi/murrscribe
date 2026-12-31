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
import com.murrscribe.core.CompositeTextPostProcessor
import com.murrscribe.core.DictationCoordinator
import com.murrscribe.core.LanguageSelection
import com.murrscribe.core.TextPostProcessor
import com.murrscribe.core.Transcript
import com.murrscribe.engine.fake.FakeAsrEngine
import com.murrscribe.engine.remote.RemoteAsrConfig
import com.murrscribe.engine.remote.RemoteAsrEngine
import com.murrscribe.engine.remote.RemoteProviders
import com.murrscribe.engine.remote.RemoteTextFixer
import com.murrscribe.engine.remote.TextFixConfig
import com.murrscribe.engine.sherpa.SherpaLanguageDetector
import com.murrscribe.engine.sherpa.SherpaOnnxEngine
import com.murrscribe.engine.tinyasr.TinyAsrEngine
import com.murrscribe.feature.floating.FloatingHost
import com.murrscribe.feature.floating.FloatingStreamingOpener
import com.murrscribe.feature.floating.FloatingStreamingSession
import com.murrscribe.feature.floating.FloatingTranscriber
import com.murrscribe.setup.RemoteCatalog
import com.murrscribe.textrules.KotlinTextPostProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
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
     * Languages dictation may use, in priority order (first = primary),
     * picked in Settings / the IME bar / Model setup. A SET (0.1.3+): the
     * user checks e.g. English+Russian and Ukrainian is simply never
     * offered to any engine, so it cannot win multi-pass auto-switch.
     * Stored comma-joined. An explicitly empty stored value is Auto:
     * no restriction, so every pack may use all of its own languages —
     * including packs installed later. Key absent -> migrates the legacy
     * single `selected_language` pref, else English.
     */
    var selectedLanguages: List<String>
        get() {
            if (prefs.contains("selected_languages")) {
                return LanguageSelection.parse(prefs.getString("selected_languages", null))
            }
            return LanguageSelection.parse(prefs.getString("selected_language", null))
                .ifEmpty { listOf("en") }
        }
        set(value) {
            val editor = prefs.edit()
                .putString("selected_languages", LanguageSelection.serialize(value))
            if (LanguageSelection.primary(value, fallback = "").isNotEmpty()) {
                editor.putString("selected_language", LanguageSelection.primary(value))
            } else {
                editor.remove("selected_language")
            }
            editor.apply()
        }

    /** True in Auto mode (empty selection): no language restriction. */
    val autoLanguageSelection: Boolean
        get() = selectedLanguages.isEmpty()

    /** Primary (first checked) language — legacy single-value view of the set. */
    var selectedLanguage: String
        get() = LanguageSelection.primary(selectedLanguages)
        set(value) {
            selectedLanguages = listOf(value)
        }

    /** True when [code] is among the checked languages. */
    fun isLanguageAllowed(code: String?): Boolean =
        LanguageSelection.isAllowed(code, selectedLanguages)

    /**
     * Guarantees the selection covers a pack being activated: when none of
     * the checked languages fits, the pack's first language is prepended
     * (becomes primary) without dropping the user's other picks.
     */
    fun ensureSelectedCoveredBy(packLanguages: List<String>) {
        val selected = selectedLanguages
        if (selected.isEmpty()) return // Auto covers every pack as-is.
        if (LanguageSelection.intersect(selected, packLanguages).isNotEmpty()) return
        val preferred = packLanguages.mapNotNull { LanguageSelection.base(it) }
            .firstOrNull() ?: "en"
        selectedLanguages = listOf(preferred) + selected
    }

    // --- Settings (SettingsActivity; donor inventories in docs/SETTINGS_INVENTORY.md) ---
    private val settingsPrefs: SharedPreferences =
        context.getSharedPreferences("murrscribe_settings", Context.MODE_PRIVATE)

    /** Sherpa-ONNX SLID detector (reuses an installed multilingual Whisper pack). */
    val sherpaLid = SherpaLanguageDetector()

    /** Language detection master switch (default off = manual language, as before). */
    var lidEnabled: Boolean
        get() = settingsPrefs.getBoolean("lid_enabled", false)
        set(value) = settingsPrefs.edit().putBoolean("lid_enabled", value).apply().let { }

    /** "telegram" (engine multi-language auto-switch, default) or "sherpa" (SLID). */
    var lidMode: String
        get() = settingsPrefs.getString("lid_mode", "telegram") ?: "telegram"
        set(value) = settingsPrefs.edit().putString("lid_mode", value).apply().let { }

    /** "low" | "normal" (default, pre-settings behavior) | "high". */
    var vadSensitivity: String
        get() = settingsPrefs.getString("vad_sensitivity", "normal") ?: "normal"
        set(value) = settingsPrefs.edit().putString("vad_sensitivity", value).apply().let { }

    /** Short-utterance rescue thresholds per sensitivity (see FAIL_CASES 001). */
    data class VadProfile(
        val speechRms: Double,
        val trimPeak: Int,
        val gainTarget: Float,
        val gainCap: Float,
    )

    fun vadProfile(): VadProfile = when (vadSensitivity) {
        "low" -> VadProfile(speechRms = 0.012, trimPeak = 1600, gainTarget = 0.70f, gainCap = 6f)
        "high" -> VadProfile(speechRms = 0.004, trimPeak = 300, gainTarget = 0.90f, gainCap = 16f)
        else -> VadProfile(speechRms = 0.008, trimPeak = 800, gainTarget = 0.85f, gainCap = 12f)
    }

    /** IME auto-mode silence endpoint, ms (0 = off). Default 900 = prior behavior. */
    var silenceAutoStopMs: Int
        get() = settingsPrefs.getInt("silence_auto_stop_ms", 900)
        set(value) = settingsPrefs.edit().putInt("silence_auto_stop_ms", value).apply().let { }

    /** Floating-mic quiet stop, ms (0 = off, HumType default). */
    var floatingQuietStopMs: Int
        get() = settingsPrefs.getInt("floating_quiet_stop_ms", 0)
        set(value) = settingsPrefs.edit().putInt("floating_quiet_stop_ms", value).apply().let { }

    /** Floating door default: auto-insert at cursor (off = offer Insert/Copy). */
    var floatingAutoInsert: Boolean
        get() = settingsPrefs.getBoolean("floating_auto_insert", true)
        set(value) = settingsPrefs.edit().putBoolean("floating_auto_insert", value).apply().let { }

    /** Floating live insertion while streaming (off = final insert only). */
    var floatingLiveInsert: Boolean
        get() = settingsPrefs.getBoolean("floating_live_insert", true)
        set(value) = settingsPrefs.edit().putBoolean("floating_live_insert", value).apply().let { }

    /** Kotlin text-rules cleanup (hesitations/dictionary). Off = raw wording. */
    var cleanupEnabled: Boolean
        get() = settingsPrefs.getBoolean("cleanup_enabled", true)
        set(value) = settingsPrefs.edit().putBoolean("cleanup_enabled", value).apply().let { }

    /** "system" (default) | "light" | "dark". */
    var themeMode: String
        get() = settingsPrefs.getString("theme_mode", "system") ?: "system"
        set(value) = settingsPrefs.edit().putString("theme_mode", value).apply().let { }

    // --- remote transcription (opt-in; off = fully offline) ------------------
    // Explicit owner choice only: when on, each finished dictation is sent
    // to the provider below. The API key lives in this device's preference
    // store only — never synced, never in backups of the models dir.

    var remoteEnabled: Boolean
        get() = settingsPrefs.getBoolean("remote_enabled", false)
        set(value) = settingsPrefs.edit().putBoolean("remote_enabled", value).apply().let { }

    var remoteProviderId: String
        get() = settingsPrefs.getString("remote_provider_id", "openai") ?: "openai"
        set(value) = settingsPrefs.edit().putString("remote_provider_id", value).apply().let { }

    var remoteApiKey: String
        get() = settingsPrefs.getString("remote_api_key", "") ?: ""
        set(value) = settingsPrefs.edit().putString("remote_api_key", value).apply().let { }

    /** Blank = the selected provider preset's default model. */
    var remoteModel: String
        get() = settingsPrefs.getString("remote_model", "") ?: ""
        set(value) = settingsPrefs.edit().putString("remote_model", value).apply().let { }

    /** Blank = the selected provider preset's endpoint. */
    var remoteEndpoint: String
        get() = settingsPrefs.getString("remote_endpoint", "") ?: ""
        set(value) = settingsPrefs.edit().putString("remote_endpoint", value).apply().let { }

    fun remoteConfig(): RemoteAsrConfig = RemoteAsrConfig(
        endpointUrl = remoteEndpoint,
        apiKey = remoteApiKey,
        model = remoteModel,
        providerId = remoteProviderId,
    )

    /** True when remote dictation can actually be attempted right now. */
    fun remoteReady(): Boolean {
        val cfg = remoteConfig()
        if (cfg.resolvedEndpointUrl() == null) return false
        val preset = RemoteProviders.byId(remoteProviderId)
        if (preset?.requiresApiKey == true && remoteApiKey.isBlank()) return false
        return true
    }

    // --- AI text fixing (opt-in; off = words untouched) -----------------------
    // One unified OpenAI-compatible endpoint (base URL + optional key +
    // model id) used for a single chat request per dictation, after the
    // deterministic cleanup rules. Separate key from remote ASR so the
    // fixer can be a different provider (or a LAN server needing none).
    // Any failure keeps the raw/cleaned wording — see RemoteTextFixer.

    var textFixEnabled: Boolean
        get() = settingsPrefs.getBoolean("fix_enabled", false)
        set(value) = settingsPrefs.edit().putBoolean("fix_enabled", value).apply().let { }

    var textFixBaseUrl: String
        get() = settingsPrefs.getString("fix_base_url", "") ?: ""
        set(value) = settingsPrefs.edit().putString("fix_base_url", value).apply().let { }

    var textFixApiKey: String
        get() = settingsPrefs.getString("fix_api_key", "") ?: ""
        set(value) = settingsPrefs.edit().putString("fix_api_key", value).apply().let { }

    var textFixModel: String
        get() = settingsPrefs.getString("fix_model", "") ?: ""
        set(value) = settingsPrefs.edit().putString("fix_model", value).apply().let { }

    /** Blank = the fixer's built-in fixing instructions. */
    var textFixPrompt: String
        get() = settingsPrefs.getString("fix_prompt", "") ?: ""
        set(value) = settingsPrefs.edit().putString("fix_prompt", value).apply().let { }

    /**
     * Default ON: text fixing never needs chain-of-thought — on
     * OpenRouter reasoning models this is the difference between
     * ~1 s and up to ~16 s per dictation (live-probed 2026-12-31).
     */
    var textFixDisableReasoning: Boolean
        get() = settingsPrefs.getBoolean("fix_disable_reasoning", true)
        set(value) = settingsPrefs.edit().putBoolean("fix_disable_reasoning", value).apply().let { }

    fun textFixConfig(): TextFixConfig = TextFixConfig(
        baseUrl = textFixBaseUrl,
        apiKey = textFixApiKey,
        model = textFixModel,
        systemPrompt = textFixPrompt,
        disableReasoning = textFixDisableReasoning,
    )

    /** True when an enabled fixer can actually be attempted right now. */
    fun textFixReady(): Boolean = textFixEnabled && textFixConfig().isReady()

    /** Pushes the floating-door settings across the module bridge. */
    fun syncFloatingSettings() {
        FloatingHost.quietStopMs = floatingQuietStopMs
        FloatingHost.autoInsert = floatingAutoInsert
        FloatingHost.liveInsertEnabled = floatingLiveInsert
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

    /**
     * Coordinator wired with the post-processing chain: deterministic
     * Kotlin rules first (when cleanup is on), then the opt-in AI text
     * fixer (when enabled + configured). Every stage falls back to the
     * previous wording on failure, so dictation is never lost.
     */
    fun coordinatorFor(engine: AsrEngine): DictationCoordinator {
        val stages = mutableListOf<TextPostProcessor>()
        if (cleanupEnabled) stages += KotlinTextPostProcessor()
        if (textFixReady()) {
            // Logging decorator: the fixer stage otherwise fails
            // silently into the composite fallback (2026-12-31 owner
            // report: "is it even working?" was unanswerable from
            // logs). Lengths/timing/outcome only — never text.
            val fixer = RemoteTextFixer(textFixConfig())
            stages += object : TextPostProcessor {
                override val id: String = fixer.id
                override suspend fun process(
                    transcript: Transcript,
                    language: String?,
                ): Transcript {
                    val started = System.nanoTime()
                    try {
                        val out = fixer.process(transcript, language)
                        val ms = (System.nanoTime() - started) / 1_000_000
                        Log.d(
                            TAG,
                            "textfix ok lang=$language model=$textFixModel " +
                                "inLen=${transcript.text.length} outLen=${out.text.length} " +
                                "changed=${out.text != transcript.text} ms=$ms",
                        )
                        return out
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val ms = (System.nanoTime() - started) / 1_000_000
                        Log.w(TAG, "textfix failed (${e.message}) ms=$ms")
                        throw e
                    }
                }
            }
        }
        val postProcessor: TextPostProcessor? = when (stages.size) {
            0 -> null
            1 -> stages.single()
            else -> CompositeTextPostProcessor(stages)
        }
        return DictationCoordinator(engine, postProcessor)
    }

    /** True when any 64 ms window carries speech-like energy (RMS > ~0.8%). */
    fun hasSpeechEnergy(samples: ShortArray): Boolean {
        var i = 0
        while (i < samples.size) {
            val end = minOf(i + 1024, samples.size)
            var sumSq = 0.0
            for (j in i until end) sumSq += samples[j].toDouble() * samples[j].toDouble()
            val rms = sqrt(sumSq / maxOf(1, end - i)) / 32768.0
            if (rms > vadProfile().speechRms) return true
            i = end
        }
        return false
    }

    private fun languageFor(pack: ModelDescriptor, hint: String?): String =
        LanguageSelection.resolveSingle(hint, selectedLanguages, pack.languages)

    /**
     * Pack languages intersected with the checked set (pack list as
     * fallback when disjoint) — the "languages" the Sherpa engine is told
     * the model has, so unchecked languages report as unsupported.
     */
    private fun allowedPackLanguages(pack: ModelDescriptor): List<String> =
        LanguageSelection.intersect(selectedLanguages, pack.languages)
            .takeIf { it.isNotEmpty() } ?: pack.languages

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
            // Streaming packs are live-only (floating door); the offline
            // rescue chain never selects them.
            val selected = selectedPack()
            if (!selected.streaming) add(selected)
            catalogPacks.filter { !it.streaming && isPackInstalled(it) }.forEach { add(it) }
        }.distinctBy { it.id }

        // Language detection (Settings): Sherpa SLID pre-detects once here;
        // Telegram auto-switch happens per-pack inside the native engine
        // (multi-language pass, surest wins) — see sessionLang below.
        val lidLang: String? = if (lidEnabled && lidMode == "sherpa") {
            detectLanguageSherpa(samples)
        } else {
            null
        }
        // The checked-language set is a whitelist: a detected/requested
        // language outside it (e.g. SLID says "uk" for an en+ru user) is
        // dropped here, so no engine below can ever be steered into it.
        val rawHint: String? = lidLang ?: language
        val hint: String? = rawHint?.takeIf { code ->
            val allowed = isLanguageAllowed(code)
            if (!allowed) {
                Log.d(TAG, "language $code not in selected $selectedLanguages; ignoring")
            }
            allowed
        }

        var lastError: Exception? = null
        var lastBlank: Pair<Transcript, String>? = null

        // Remote first — but only when the user explicitly turned it on in
        // Settings (and it is fully configured). Any failure (network, bad
        // key, blank result) falls through to the local rescue chain below,
        // so dictation stays offline-capable exactly as before.
        if (remoteReady()) {
            val preset = RemoteProviders.byId(remoteProviderId)
            val label = "Remote · ${preset?.displayName ?: remoteProviderId}"
            try {
                val engine = RemoteAsrEngine(remoteConfig())
                // Auto: pass no forced language (provider-side detection
                // where supported) unless a detector hint already won.
                val remoteLang = hint ?: if (autoLanguageSelection) null else selectedLanguage
                val result = withContext(Dispatchers.Default) {
                    coordinatorFor(engine).transcribe(samples, remoteLang)
                }
                if (result.text.isNotBlank()) return result to label
                Log.d(TAG, "empty result from $label; trying local engines")
                lastBlank = result to label
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "$label failed (${e.message}); trying local engines")
                lastError = e
            }
        }

        for (pack in candidates) {
            if (!isPackInstalled(pack)) continue
            val lang = languageFor(pack, hint)
            val sessionLang = if (pack.engineId == "tinyasr") {
                // Multi-pass over exactly the checked languages this pack
                // covers — never the whole pack list unless Auto. (Pre-0.1.3
                // this passed e.g. "en,ru,uk" whenever Telegram detection
                // was on, and Ukrainian kept winning for Russian speech.)
                // Manual set: one checked = single forced pass, several =
                // auto-switch among them. Auto (empty set): the pack's
                // full language list, i.e. detection among all it offers.
                val allowed = if (autoLanguageSelection) {
                    pack.languages.mapNotNull { LanguageSelection.base(it) }
                } else {
                    LanguageSelection.intersect(selectedLanguages, pack.languages)
                }
                allowed.takeIf { it.isNotEmpty() }?.joinToString(",") ?: lang
            } else {
                lang
            }
            if (pack.engineId == "tinyasr") {
                Log.d(TAG, "tinyasr pack=${pack.id} langs=$sessionLang selected=$selectedLanguages")
            }
            try {
                val result = withContext(Dispatchers.Default) {
                    val coordinator = coordinatorForLoaded(pack, lang, translate)
                    var transcript = coordinator.transcribe(samples, sessionLang)
                    if (transcript.text.isBlank() && hasSpeechEnergy) {
                        val trimmed = trimToSpeech(samples)
                        val (boosted, gain) = normalizePeak(trimmed)
                        if (gain > 1.5f || boosted.size != samples.size) {
                            Log.d(
                                TAG,
                                "empty from ${pack.id}: retry trimmed+gain x$gain " +
                                    "samples=${boosted.size}",
                            )
                            val retry = coordinator.transcribe(boosted, sessionLang)
                            if (retry.text.isNotBlank()) transcript = retry
                        }
                    }
                    transcript
                }
                if (result.text.isNotBlank()) {
                    if (lidEnabled) {
                        Log.d(TAG, "detector (${lidMode}) lang=${result.language} pack=${pack.id}")
                    }
                    return result to pack.displayName
                }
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

    /**
     * Opens a live streaming session for the floating door, or null when no
     * installed streaming pack exists (offline path then runs as before).
     * The selected streaming pack wins; otherwise the smallest installed.
     */
    suspend fun openLiveSession(language: String?): FloatingStreamingSession? {
        val packs = catalogPacks.filter { it.streaming && isPackInstalled(it) }
        val pack = packs.firstOrNull { it.id == selectedPackId }
            ?: packs.minByOrNull { it.totalSizeBytes }
            ?: return null
        val dir = packDir(pack)
        val lang = LanguageSelection.resolveSingle(language, selectedLanguages, pack.languages)
        sherpaEngine.load(
            LoadRequest(
                modelPath = dir.absolutePath,
                language = lang,
                packDir = dir.absolutePath,
                family = pack.family,
                extras = mapOf(
                    "languages" to allowedPackLanguages(pack).joinToString(","),
                ),
            ),
        )
        val session = sherpaEngine.newStreamingSession(lang)
        Log.d(TAG, "live session open pack=${pack.id} lang=$lang")
        return object : FloatingStreamingSession {
            override suspend fun push(samples: ShortArray) = session.push(samples)
            override fun partials() = session.partials()
                .map { it.text }
                .filter { it.isNotBlank() }
            override suspend fun finish(): String = session.finish().text
            override fun cancel() = session.cancel()
        }
    }

    /**
     * Sherpa SLID detection via the smallest installed multilingual Whisper
     * pack (its encoder+decoder graphs are the SLID model). Null when no
     * such pack is installed or detection fails — caller falls back to the
     * user's selected language.
     */
    private suspend fun detectLanguageSherpa(samples: ShortArray): String? {
        val pack = catalogPacks
            .filter { it.family == "whisper" && it.languages.size > 1 && isPackInstalled(it) }
            .minByOrNull { it.totalSizeBytes }
            ?: run {
                Log.d(TAG, "SLID: no multilingual Whisper pack installed; skipping detection")
                return null
            }
        val files = packFiles(pack)
        val encoder = files.firstOrNull { it.name.contains("encoder") && it.name.contains("int8") }
            ?: files.firstOrNull { it.name.contains("encoder") }
            ?: return null
        val decoder = files.firstOrNull { it.name.contains("decoder") && it.name.contains("int8") }
            ?: files.firstOrNull { it.name.contains("decoder") }
            ?: return null
        return try {
            sherpaLid.load(encoder.absolutePath, decoder.absolutePath)
            val code = sherpaLid.detect(samples)
            Log.d(TAG, "SLID detected=$code via ${pack.id}")
            code
        } catch (e: Exception) {
            Log.w(TAG, "SLID failed (falling back to selected language): ${e.message}")
            null
        }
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
                        "languages" to allowedPackLanguages(pack).joinToString(","),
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
            if (peak > vadProfile().trimPeak) {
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

    /** Peak-normalizes toward the VAD profile's target, gain capped by profile. */
    private fun normalizePeak(samples: ShortArray): Pair<ShortArray, Float> {
        var peak = 0
        for (s in samples) {
            val a = abs(s.toInt())
            if (a > peak) peak = a
        }
        if (peak == 0) return samples to 1f
        val peakFloat = peak / 32768f
        val profile = vadProfile()
        val gain = (profile.gainTarget / peakFloat).coerceIn(1f, profile.gainCap)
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
        graph.syncFloatingSettings()
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
            when (graph.themeMode) {
                "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            },
        )
        // Floating door (feature module) transcribes through the same graph.
        FloatingHost.transcriber = FloatingTranscriber { samples, language ->
            graph.transcribeBest(
                samples,
                language,
                hasSpeechEnergy = graph.hasSpeechEnergy(samples),
            ).first.text
        }
        FloatingHost.streamingOpener = FloatingStreamingOpener { language ->
            graph.openLiveSession(language)
        }
    }
}

fun Context.appGraph(): AppGraph = (applicationContext as MurrscribeApplication).graph
