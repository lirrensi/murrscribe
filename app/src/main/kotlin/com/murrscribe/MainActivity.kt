package com.murrscribe

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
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
        showLaunchSplash(savedInstanceState)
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
                    fakeResult.text = getString(R.string.main_fake_result, transcript.text)
                }
            }
        refreshStatus()
    }

    /**
     * In-app launch splash (owner call): the vertical splash art
     * full-screen (centre-crop) for a beat on cold start, then fade into
     * Main. The wide assets/splash.jpg is the README banner; the vertical
     * source (assets/splash-vertical-source.webp, compressed by
     * scripts/generate_splash_image.py) is the in-app full-screen art.
     * The platform splash (black + cat icon, values-v31) covers the time
     * before the first frame; its photo slots circle-crop artwork, which
     * is why the full-screen art lives here instead. Skipped on recreation
     * (rotation etc. must not replay it).
     */
    private fun showLaunchSplash(savedInstanceState: Bundle?) {
        if (savedInstanceState != null) return
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
            importantForAccessibility =
                android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val art = ImageView(this).apply {
            setImageResource(R.drawable.splash_art_vertical)
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = null
        }
        overlay.addView(
            art,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        val content = findViewById<ViewGroup>(android.R.id.content)
        content.addView(
            overlay,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        overlay.bringToFront()
        overlay.postDelayed(
            {
                overlay.animate()
                    .alpha(0f)
                    .setDuration(SPLASH_FADE_MS)
                    .withEndAction { (overlay.parent as? ViewGroup)?.removeView(overlay) }
                    .start()
            },
            SPLASH_VISIBLE_MS,
        )
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) refreshStatus()
    }

    private fun refreshStatus() {
        val graph = appGraph()

        val vadName = getString(
            when (graph.vadSensitivity) {
                "low" -> R.string.vad_low
                "high" -> R.string.vad_high
                else -> R.string.vad_normal
            },
        )
        findViewById<TextView>(R.id.settingsState).text = if (graph.lidEnabled) {
            getString(
                R.string.main_settings_summary_on,
                getString(
                    if (graph.lidMode == "sherpa") R.string.main_detector_sherpa
                    else R.string.main_detector_telegram,
                ),
                vadName,
            )
        } else {
            getString(R.string.main_settings_summary_off, vadName)
        }

        val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        findViewById<TextView>(R.id.micState).text =
            if (micGranted) getString(R.string.main_state_mic_granted) else getString(R.string.main_state_mic_not)

        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val oursEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        ).orEmpty()
        val oursSelected = defaultIme.startsWith("$packageName/")
        findViewById<TextView>(R.id.keyboardState).text = when {
            oursSelected -> getString(R.string.main_state_kbd_selected)
            oursEnabled -> getString(R.string.main_state_kbd_enabled)
            else -> getString(R.string.main_state_kbd_not)
        }

        val a11yEnabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        val floatingOn = a11yEnabled.contains(
            "com.murrscribe.feature.floating.MurrscribeAccessibilityService",
        )
        findViewById<TextView>(R.id.floatingState).text =
            if (floatingOn) getString(R.string.main_state_float_on) else getString(R.string.main_state_float_off)

        findViewById<TextView>(R.id.overlayState).text =
            if (Settings.canDrawOverlays(this)) getString(R.string.main_state_overlay_on) else getString(R.string.main_state_overlay_not)

        val selected = graph.selectedPack()
        findViewById<TextView>(R.id.modelSummary).text = selected.displayName
        findViewById<TextView>(R.id.modelSub).text = getString(
            if (graph.isPackInstalled(selected)) R.string.main_model_sub_installed else R.string.main_model_sub_not,
            if (graph.autoLanguageSelection) {
                getString(R.string.languages_auto_label)
            } else {
                graph.selectedLanguages.joinToString(", ") { languageLabel(it) }
            },
        )

        val tiny = getString(if (graph.tinyModelsPresent()) R.string.main_diag_present else R.string.main_diag_missing)
        status.text = getString(
            R.string.main_diagnostics_body,
            TinyAsr.version(),
            tiny,
            graph.modelsDir().absolutePath,
            getString(if (graph.sherpaEngine.isAvailable) R.string.main_diag_ready else R.string.main_diag_unavailable),
        )
    }

    private fun languageLabel(code: String): String {
        val base = code.substringBefore("-").substringBefore("_")
        val display = try {
            Locale.forLanguageTag(base).getDisplayLanguage(Locale.getDefault())
                .replaceFirstChar { it.titlecase(Locale.getDefault()) }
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
        private const val SPLASH_VISIBLE_MS = 900L
        private const val SPLASH_FADE_MS = 220L
    }
}
