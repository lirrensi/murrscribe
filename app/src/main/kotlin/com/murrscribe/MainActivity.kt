package com.murrscribe

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import com.murrscribe.asr.TinyAsr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Skeleton home: engine/model status, permissions, fake-engine smoke test. */
class MainActivity : androidx.appcompat.app.AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status)

        findViewById<Button>(R.id.btnKeyboardSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<Button>(R.id.btnSetup).setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        findViewById<Button>(R.id.btnA11ySettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnOverlaySettings).setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName"),
                ),
            )
        }
        findViewById<Button>(R.id.btnMicPermission).setOnClickListener {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
        }
        findViewById<Button>(R.id.btnFakeTest).setOnClickListener {
            scope.launch {
                val graph = appGraph()
                val transcript = withContext(Dispatchers.Default) {
                    graph.coordinatorFor(graph.fakeEngine)
                        .transcribe(shortArrayOf(1, 2, 3), "en")
                }
                status.text = "Fake engine: ${transcript.text}"
            }
        }
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) refreshStatus()
    }

    private fun refreshStatus() {
        val graph = appGraph()
        val mic = if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) "granted" else "NOT granted"
        val tiny = if (graph.tinyModelsPresent()) {
            "present (${TinyAsr.MODEL_FILE})"
        } else {
            "missing — download Setup/models not built yet in skeleton"
        }
        status.text = """
            Murrscribe skeleton (Kotlin rewrite in progress)
            Microphone: $mic
            tinyasr native version: ${TinyAsr.version()} (7 expected, -1 = unavailable)
            tinyasr models: $tiny
            Models dir: ${graph.modelsDir().absolutePath}
            Sherpa: ${graph.sherpaEngine.displayName} [${if (graph.sherpaEngine.isAvailable) "ready" else "unavailable"}]
            Selected pack: ${graph.selectedPack().displayName} (language: ${graph.selectedLanguage})
        """.trimIndent()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_MIC = 1
    }
}
