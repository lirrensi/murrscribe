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
import com.murrscribe.textrules.KotlinTextPostProcessor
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
}

class MurrscribeApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

fun Context.appGraph(): AppGraph = (applicationContext as MurrscribeApplication).graph
