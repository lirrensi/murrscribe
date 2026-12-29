package com.murrscribe.asr

import android.util.Log
import com.murrscribe.core.Word
import org.json.JSONArray

/**
 * Kotlin wrapper around Telegram's tinyasr C API (see cpp/tinyasr_jni.c).
 *
 * The native library is `libtinyasr.so`: tinyasr's Rust staticlib (pinned
 * commit 5144cc9dc6251fc6f451d59f3431e1664ab07fc3, Telegram 13.4.4 / TZF7)
 * linked with the JNI shim in this module; rebuild via
 * `scripts/build_tinyasr.ps1`.
 *
 * IMPORTANT — JNI symbol names are FQCN-bound:
 * `Java_com_murrscribe_asr_TinyAsr_*`. Keep this exact class name/package,
 * or edit the C shim and relink the .so. Native methods are therefore
 * declared on the class (not the companion object).
 *
 * Threading: tinyasr objects are not thread-safe; every native call here is
 * synchronized on this instance. One instance = one loaded model set.
 * The C shim also pins the calling thread to big cores, so confine calls
 * to a dedicated thread (the adapter/coordinator does this).
 */
class TinyAsr {

    data class Result(
        val text: String,
        val language: String,
        val words: List<Word> = emptyList(),
    )

    private var models: Long = 0

    @Synchronized
    fun loadModel(asrPath: String, vadPath: String): Boolean {
        if (models != 0L) return true
        if (!ensureLibraryLoaded()) return false
        models = nativeLoad(asrPath, vadPath)
        if (models == 0L) {
            Log.e(TAG, "tinyasr_load failed for $asrPath + $vadPath")
            return false
        }
        Log.d(TAG, "tinyasr models loaded, languages=${getLanguages().toList()}, version=${version()}")
        return true
    }

    @Synchronized
    fun isLoaded(): Boolean = models != 0L

    @Synchronized
    fun getLanguages(): Array<String> {
        val langs = if (models == 0L || !ensureLibraryLoaded()) null else nativeLangs(models)
        return if (langs.isNullOrEmpty()) LANGUAGES.copyOf() else langs
    }

    /**
     * Transcribes a whole recording.
     * @param pcm mono float32 samples at 16 kHz in [-1, 1] (unnormalized
     *   PCM16/32768 — tinyasr runs its own Silero VAD over the file)
     * @param lang one language code from the pack ("en"), or several
     *   comma-separated ("en,ru,uk") for Telegram auto-switch: the native
     *   engine runs a full pass per language, the surest wins, and
     *   [Result.language] reports the winner (tinyasr_file_lang).
     */
    @Synchronized
    fun transcribe(pcm: FloatArray, lang: String?): Result {
        val safeLang = sanitizeLanguages(lang, getLanguages())
        if (models == 0L || pcm.isEmpty()) return Result("", safeLang)
        ensureLibraryLoaded()

        val file = nativeFileNew(models, pcm, safeLang, 0)
        if (file == 0L) {
            Log.e(TAG, "tinyasr_file_new returned null")
            return Result("", safeLang)
        }
        try {
            val detected = nativeFileLang(file)?.takeIf { it.isNotEmpty() } ?: safeLang
            val words = mutableListOf<Word>()
            val text = StringBuilder()
            var piece: String?
            while (nativeFileNext(file).also { piece = it } != null) {
                try {
                    val arr = JSONArray(piece)
                    for (i in 0 until arr.length()) {
                        val word = arr.optJSONObject(i) ?: continue
                        val w = word.optString("text", "").trim()
                        if (w.isEmpty()) continue
                        val start = word.optLong("start", -1L).takeIf { it >= 0 }
                        val end = word.optLong("end", -1L).takeIf { it >= 0 }
                        words += Word(w, start, end)
                        if (text.isNotEmpty()) text.append(' ')
                        text.append(w)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Unparseable tinyasr piece: $piece", e)
                }
            }
            // Re-read after the passes: with several languages the winner is
            // only known once the file was consumed (the pre-loop read can
            // still name the starting language).
            val detectedFinal = nativeFileLang(file)?.takeIf { it.isNotEmpty() } ?: detected
            return Result(text.toString().trim(), detectedFinal, words)
        } finally {
            nativeFileFree(file)
        }
    }

    @Synchronized
    fun close() {
        if (models != 0L && ensureLibraryLoaded()) nativeFree(models)
        models = 0
    }

    // --- JNI (cpp/tinyasr_jni.c); names must stay Java_com_murrscribe_asr_TinyAsr_* ---
    external fun nativeVersion(): Int
    external fun nativeLoad(asrPath: String, vadPath: String): Long
    external fun nativeFree(models: Long)
    external fun nativeLangs(models: Long): Array<String>?
    external fun nativeFileNew(models: Long, pcm: FloatArray, langs: String, beam: Int): Long
    external fun nativeFileNext(file: Long): String?
    external fun nativeFileLang(file: Long): String?
    external fun nativeFileFree(file: Long)

    companion object {
        private const val TAG = "TinyAsr"

        /** Model pack files, downloaded into the app files dir (separate from the APK). */
        const val MODEL_FILE: String = "en-ru-uk.tzf"
        const val VAD_FILE: String = "silero_vad.onnx"

        /** Languages named by the en-ru-uk pack (fallback before loading). */
        val LANGUAGES: Array<String> = arrayOf("en", "ru", "uk")

        @Volatile private var libraryTried = false
        @Volatile private var libraryLoaded = false
        private val probe = TinyAsr()

        fun ensureLibraryLoaded(): Boolean {
            if (!libraryTried) {
                synchronized(this) {
                    if (!libraryTried) {
                        libraryLoaded = try {
                            System.loadLibrary("tinyasr")
                            true
                        } catch (e: UnsatisfiedLinkError) {
                            Log.e(TAG, "libtinyasr.so not available (wrong ABI/emulator?)", e)
                            false
                        }
                        libraryTried = true
                    }
                }
            }
            return libraryLoaded
        }

        /** tinyasr library/API version (7 for the pinned commit), -1 if unavailable. */
        @JvmStatic
        fun version(): Int = if (ensureLibraryLoaded()) probe.nativeVersion() else -1

        /**
         * Maps any stored/preference language code onto one the loaded pack
         * actually has ("auto", legacy codes, null -> "en" when present).
         * Catalog spikes replace the hardcoded pack list over time; this
         * guard stays as the pack-level safety net.
         */
        /**
         * Passes a comma-separated language list through (filtered to codes
         * the loaded pack actually has, order preserved) for multi-language
         * auto-switch; a single/unknown code still sanitizes to one code.
         */
        @JvmStatic
        fun sanitizeLanguages(lang: String?, available: Array<String>?): String {
            val avail = if (available.isNullOrEmpty()) LANGUAGES else available
            if (!lang.isNullOrBlank() && lang.contains(",")) {
                val kept = lang.split(",").map { it.trim().lowercase() }
                    .filter { wanted -> avail.any { it.equals(wanted, ignoreCase = true) } }
                    .distinct()
                if (kept.isNotEmpty()) return kept.joinToString(",")
            }
            return sanitizeLanguage(lang, avail)
        }

        @JvmStatic
        fun sanitizeLanguage(lang: String?, available: Array<String>?): String {
            val avail = if (available.isNullOrEmpty()) LANGUAGES else available
            if (lang != null) {
                val wanted = lang.trim().lowercase()
                for (code in avail) if (code.equals(wanted, ignoreCase = true)) return code
            }
            for (code in avail) if (code.equals("en", ignoreCase = true)) return code
            return avail[0]
        }
    }
}
