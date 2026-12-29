package com.murrscribe

import android.app.Application
import android.content.Context
import com.murrscribe.asr.TinyAsr
import com.murrscribe.audio.AndroidAudioSource
import com.murrscribe.core.DictationCoordinator
import com.murrscribe.engine.fake.FakeAsrEngine
import com.murrscribe.engine.remote.RemoteAsrEngine
import com.murrscribe.engine.sherpa.SherpaOnnxEngine
import com.murrscribe.engine.tinyasr.TinyAsrEngine
import com.murrscribe.feature.floating.FloatingHost
import com.murrscribe.feature.floating.FloatingTranscriber
import com.murrscribe.textrules.KotlinTextPostProcessor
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

    /**
     * Model storage lives OUTSIDE the APK (owner decision). We deliberately
     * keep the current app's external files dir so an in-place update on a
     * phone that already downloaded en-ru-uk.tzf keeps working; a future
     * migration to internal no-backup storage is an explicit decision.
     */
    fun modelsDir(): File =
        context.getExternalFilesDir(null) ?: File(context.filesDir, "models")

    fun tinyModelFiles(): Pair<File, File> =
        File(modelsDir(), TinyAsr.MODEL_FILE) to File(modelsDir(), TinyAsr.VAD_FILE)

    fun tinyModelsPresent(): Boolean {
        val (pack, vad) = tinyModelFiles()
        return pack.length() > 0 && vad.length() > 0
    }

    /** Coordinator wired with Kotlin text rules (raw fallback built in). */
    fun coordinatorFor(engine: com.murrscribe.core.AsrEngine): DictationCoordinator =
        DictationCoordinator(engine, KotlinTextPostProcessor())

    /**
     * The one engine-selection helper both doors share: Telegram tinyasr
     * when its downloaded pack is present, otherwise the labelled fake.
     * (Sherpa/remote selection by language+catalog joins here later.)
     */
    suspend fun transcribeBest(
        samples: ShortArray,
        language: String = "en",
    ): Pair<com.murrscribe.core.Transcript, String> =
        withContext(Dispatchers.Default) {
            if (tinyModelsPresent()) {
                val (pack, vad) = tinyModelFiles()
                tinyAsrEngine.load(com.murrscribe.core.LoadRequest(
                    pack.absolutePath, vad.absolutePath, language,
                ))
                coordinatorFor(tinyAsrEngine).transcribe(samples, language) to "tinyasr"
            } else {
                coordinatorFor(fakeEngine).transcribe(samples, language) to "fake (no model pack yet)"
            }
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
            graph.transcribeBest(samples, language ?: "en").first.text
        }
    }
}

fun Context.appGraph(): AppGraph = (applicationContext as MurrscribeApplication).graph
