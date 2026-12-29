package com.murrscribe

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.murrscribe.asr.TinyAsr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Settings home: live state per door (keyboard / floating mic / model),
 * each row tapping through to the Android screen that owns it. The old
 * skeleton text-dump is demoted to a small diagnostics block at the bottom.
 */
class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var status: TextView
    private lateinit var fakeResult: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<android.view.View>(R.id.root).applySystemBarInsets()
        status = findViewById(R.id.status)
        fakeResult = findViewById(R.id.fakeResult)

        findViewById<android.view.View>(R.id.rowSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<android.view.View>(R.id.rowKeyboard).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<android.view.View>(R.id.modelCard).setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        findViewById<android.view.View>(R.id.rowFloating).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<android.view.View>(R.id.rowOverlay).setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName"),
                ),
            )
        }
        findViewById<android.view.View>(R.id.rowMic).setOnClickListener {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
        }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnFakeTest)
            .setOnClickListener {
                scope.launch {
                    val graph = appGraph()
                    val transcript = withContext(Dispatchers.Default) {
                        graph.coordinatorFor(graph.fakeEngine)
                            .transcribe(shortArrayOf(1, 2, 3), "en")
                    }
                    fakeResult.visibility = android.view.View.VISIBLE
                    fakeResult.text = "Fake engine: ${transcript.text}"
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

        val detection = if (graph.lidEnabled) {
            "Detection: ${if (graph.lidMode == "sherpa") "Sherpa LID" else "Telegram auto"}"
        } else {
            "Detection off"
        }
        findViewById<TextView>(R.id.settingsState).text =
            "$detection • VAD ${graph.vadSensitivity.replaceFirstChar { it.titlecase() }}"

        val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        findViewById<TextView>(R.id.micState).text =
            if (micGranted) "Granted" else "Not granted — tap to allow"

        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val oursEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        ).orEmpty()
        val oursSelected = defaultIme.startsWith("$packageName/")
        findViewById<TextView>(R.id.keyboardState).text = when {
            oursSelected -> "Selected — in your keyboard switcher"
            oursEnabled -> "Enabled — tap to select Murrscribe"
            else -> "Not enabled — tap to enable"
        }

        val a11yEnabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        val floatingOn = a11yEnabled.contains(
            "com.murrscribe.feature.floating.MurrscribeAccessibilityService",
        )
        findViewById<TextView>(R.id.floatingState).text =
            if (floatingOn) "On — bubble is showing" else "Off — tap to enable in Accessibility"

        findViewById<TextView>(R.id.overlayState).text =
            if (Settings.canDrawOverlays(this)) "Allowed" else "Not allowed — tap to allow"

        val selected = graph.selectedPack()
        findViewById<TextView>(R.id.modelSummary).text = selected.displayName
        findViewById<TextView>(R.id.modelSub).text = buildString {
            append(if (graph.isPackInstalled(selected)) "Installed" else "Not downloaded yet")
            append(" • Language: ${languageLabel(graph.selectedLanguage)}")
            append(" • Tap for model select")
        }

        val tiny = if (graph.tinyModelsPresent()) "present" else "missing"
        status.text = """
            tinyasr native: v${TinyAsr.version()} (7 expected)
            legacy tinyasr pack: $tiny
            models: ${graph.modelsDir().absolutePath}
            Sherpa-ONNX: ${if (graph.sherpaEngine.isAvailable) "ready" else "unavailable"}
        """.trimIndent()
    }

    private fun languageLabel(code: String): String {
        val base = code.substringBefore("-").substringBefore("_")
        val display = try {
            Locale.forLanguageTag(base).getDisplayLanguage(Locale.ENGLISH)
                .replaceFirstChar { it.titlecase(Locale.ENGLISH) }
        } catch (e: Exception) {
            base
        }
        return if (display.isBlank() || display.equals(base, ignoreCase = true)) {
            code.uppercase(Locale.ROOT)
        } else {
            "$display ($code)"
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_MIC = 1
    }
}
