package com.murrscribe

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.switchmaterial.SwitchMaterial

/**
 * The app's Settings page (donor inventories: Whisper+ SettingsActivity and
 * HumType's Writing/Floating/Easier cards — see docs/SETTINGS_INVENTORY.md
 * for adopted/deferred/rejected mapping). Everything here writes through
 * to AppGraph settings immediately; dictation behavior reads live values.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var body: LinearLayout
    private val radioGroups = mutableListOf<RadioGroup>()

    private inner class RadioGroup(
        val rows: MutableList<Triple<View, MaterialRadioButton, String>> = mutableListOf(),
    ) {
        fun refresh(current: String) {
            rows.forEach { (_, radio, value) -> radio.isChecked = value == current }
        }

        fun setEnabledAll(enabled: Boolean) {
            rows.forEach { (row, radio, _) ->
                row.isEnabled = enabled
                radio.isEnabled = enabled
                row.alpha = if (enabled) 1f else 0.45f
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<View>(R.id.root).applySystemBarInsets()
        body = findViewById(R.id.settingsBody)
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
            .setNavigationOnClickListener { finish() }
        val graph = appGraph()

        intro(
            "Everything here applies immediately and stays on this phone. " +
                "Model packs and the Git index live in Model setup.",
        )

        // ------------------------------------------------ language detection
        section("LANGUAGE DETECTION")
        val detectionCard = card()
        val detectorGroup = mutableListOf<Triple<View, MaterialRadioButton, String>>()
        switchRow(
            detectionCard,
            "Detect spoken language",
            "Off = always use the language you picked (keyboard picker / Model setup).",
            graph.lidEnabled,
        ) { on ->
            graph.lidEnabled = on
            detectorGroup.forEach { (row, radio, _) ->
                row.isEnabled = on
                radio.isEnabled = on
                row.alpha = if (on) 1f else 0.45f
            }
        }
        divider(detectionCard)
        val telegram = radioRow(
            detectionCard, "Telegram auto-switch (default)",
            "Telegram tinyasr tries every language in its pack and keeps the surest match.",
            graph.lidMode == "telegram", graph.lidEnabled,
        ) {
            graph.lidMode = "telegram"
            refreshRadios()
        }
        detectorGroup += Triple(telegram.first, telegram.second, "telegram")
        divider(detectionCard)
        val sherpa = radioRow(
            detectionCard, "Sherpa Whisper LID",
            "Sherpa-ONNX identifies the language first, using an installed multilingual Whisper pack (tiny recommended).",
            graph.lidMode == "sherpa", graph.lidEnabled,
        ) {
            graph.lidMode = "sherpa"
            refreshRadios()
        }
        detectorGroup += Triple(sherpa.first, sherpa.second, "sherpa")
        radioGroups += RadioGroup(detectorGroup.toMutableList())
        hint(
            detectionCard,
            "Detection chooses the language per dictation; your picked language stays the fallback. " +
                "A dedicated Telegram TinyLID model needs a newer native library — it is not in this build yet.",
        )

        // ------------------------------------------------ voice activity
        section("VOICE ACTIVITY")
        val vadCard = card()
        radioGroup(
            vadCard,
            listOf(
                Triple("low", "Low", "Stricter — fewer false starts from background noise."),
                Triple("normal", "Normal", "Balanced (recommended)."),
                Triple("high", "High", "Catches quiet and very short speech; may trigger on noise."),
            ),
            { graph.vadSensitivity },
        ) { graph.vadSensitivity = it }
        hint(
            vadCard,
            "Tunes our short-utterance rescue. Telegram packs carry their own Silero VAD thresholds baked in — " +
                "this setting cannot change those, it changes how hard we retry when the first pass hears nothing.",
        )

        // ------------------------------------------------ recording
        section("RECORDING")
        val recCard = card()
        textIn(recCard, "Keyboard silence auto-stop", bold = true)
        radioGroup(
            recCard,
            listOf(
                Triple("0", "Off", "Auto mode waits for your tap to stop."),
                Triple("900", "0.9 seconds", "Current default pace."),
                Triple("1500", "1.5 seconds", "Room to pause mid-sentence."),
                Triple("3000", "3 seconds", "Long pauses between thoughts."),
            ),
            { graph.silenceAutoStopMs.toString() },
        ) { graph.silenceAutoStopMs = it.toInt() }
        divider(recCard)
        textIn(recCard, "Floating mic quiet stop", bold = true)
        radioGroup(
            recCard,
            listOf(
                Triple("0", "Off", "Tap the bubble to stop (default)."),
                Triple("3000", "3 seconds", "Finishes without a second tap."),
                Triple("6000", "6 seconds", "Longer thinking pauses."),
            ),
            { graph.floatingQuietStopMs.toString() },
        ) { graph.floatingQuietStopMs = it.toInt() }
        graph.syncFloatingSettings()

        // ------------------------------------------------ floating mic
        section("FLOATING MIC")
        val floatCard = card()
        switchRow(
            floatCard,
            "Auto-insert at cursor",
            "On (default): text lands in the focused field. Off: the bubble offers Insert/Copy instead.",
            graph.floatingAutoInsert,
        ) { on ->
            graph.floatingAutoInsert = on
            graph.syncFloatingSettings()
        }

        // ------------------------------------------------ writing
        section("WRITING")
        val writingCard = card()
        switchRow(
            writingCard,
            "Clean up speech",
            "Removes English hesitations like “um”. Language-gated; raw wording is kept otherwise.",
            graph.cleanupEnabled,
        ) { graph.cleanupEnabled = it }

        // ------------------------------------------------ appearance
        section("APPEARANCE")
        val themeCard = card()
        radioGroup(
            themeCard,
            listOf(
                Triple("system", "System", "Follows Android day/night."),
                Triple("light", "Light", "Always light."),
                Triple("dark", "Dark", "Always dark."),
            ),
            { graph.themeMode },
        ) { mode ->
            graph.themeMode = mode
            AppCompatDelegate.setDefaultNightMode(
                when (mode) {
                    "light" -> AppCompatDelegate.MODE_NIGHT_NO
                    "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                },
            )
        }

        // ------------------------------------------------ models & system
        section("MODELS & SYSTEM")
        val sysCard = card()
        var first = true
        fun link(title: String, sub: String, action: () -> Unit) {
            if (!first) divider(sysCard)
            first = false
            linkRow(sysCard, title, sub, action)
        }
        link("Model setup & index", "Download packs; update the catalog index from Git.") {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        link("Android keyboard settings", "Enable or select the Murrscribe keyboard.") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        link("Accessibility settings", "Enable the floating mic service.") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        link("Overlay permission", "Let the floating bubble draw over other apps.") {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName"),
                ),
            )
        }
        refreshRadios()
    }

    // --- building blocks ----------------------------------------------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun onSurface() = ContextCompat.getColor(this, R.color.murrscribe_on_surface)
    private fun onVariant() =
        ContextCompat.getColor(this, R.color.murrscribe_on_surface_variant)

    private fun intro(text: String) {
        body.addView(TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(onVariant())
        })
    }

    private fun section(title: String) {
        body.addView(TextView(this).apply {
            text = title
            textSize = 12f
            letterSpacing = 0.08f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(onVariant())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(26); bottomMargin = dp(8) }
        })
    }

    private fun card(): LinearLayout {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(6), dp(18), dp(6))
        }
        val card = MaterialCardView(this).apply {
            radius = dp(20).toFloat()
            cardElevation = dp(1).toFloat()
            setCardBackgroundColor(
                ContextCompat.getColor(this@SettingsActivity, R.color.murrscribe_surface_container),
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(inner)
        }
        body.addView(card)
        return inner
    }

    private fun divider(parent: LinearLayout) {
        parent.addView(MaterialDivider(parent.context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        })
    }

    private fun hint(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(onVariant())
            setPadding(0, dp(8), 0, dp(10))
        })
    }

    private fun textIn(parent: LinearLayout, text: String, bold: Boolean = false) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = 15f
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(onSurface())
            setPadding(0, dp(12), 0, dp(4))
        })
    }

    private fun titles(
        row: LinearLayout,
        title: String,
        sub: String?,
    ): LinearLayout {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(onSurface())
        })
        if (!sub.isNullOrBlank()) {
            col.addView(TextView(this).apply {
                text = sub
                textSize = 13f
                setTextColor(onVariant())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(2) }
            })
        }
        row.addView(
            col,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        return col
    }

    private fun baseRow(parent: LinearLayout): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        parent.addView(row)
        return row
    }

    private fun ripple(row: View) {
        row.foreground =
            ContextCompat.getDrawable(this, android.R.drawable.list_selector_background)
    }

    private fun switchRow(
        parent: LinearLayout,
        title: String,
        sub: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit,
    ) {
        val row = baseRow(parent)
        titles(row, title, sub)
        val sw = SwitchMaterial(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        row.addView(sw)
    }

    /** Returns the row + its radio so callers can manage enable state. */
    private fun radioRow(
        parent: LinearLayout,
        title: String,
        sub: String,
        selected: Boolean,
        enabled: Boolean,
        onClick: () -> Unit,
    ): Pair<View, MaterialRadioButton> {
        val row = baseRow(parent)
        ripple(row)
        row.isEnabled = enabled
        row.alpha = if (enabled) 1f else 0.45f
        titles(row, title, sub)
        val radio = MaterialRadioButton(this).apply {
            isChecked = selected
            isEnabled = enabled
            isFocusable = false
            isClickable = false
        }
        row.addView(radio)
        row.setOnClickListener { if (row.isEnabled) onClick() }
        return row to radio
    }

    private fun radioGroup(
        parent: LinearLayout,
        options: List<Triple<String, String, String>>, // value, title, subtitle
        current: () -> String,
        onSelect: (String) -> Unit,
    ) {
        val group = RadioGroup()
        var first = true
        for ((value, title, sub) in options) {
            if (!first) divider(parent)
            first = false
            val (row, radio) = radioRow(parent, title, sub, value == current(), true) {
                onSelect(value)
                refreshRadios()
            }
            group.rows += Triple(row, radio, value)
        }
        radioGroups += group
    }

    private fun refreshRadios() {
        val graph = appGraph()
        for (group in radioGroups) {
            // Refresh by matching against the group's live setting: detector
            // radios carry lid values; others were refreshed at click time.
            // Simplest correct approach: recompute from known mappings by
            // checking the first row's value domain.
            val values = group.rows.map { it.third }
            val current = when {
                values.all { it == "telegram" || it == "sherpa" } -> graph.lidMode
                values.all { it in listOf("low", "normal", "high") } -> graph.vadSensitivity
                values.all { it in listOf("system", "light", "dark") } -> graph.themeMode
                values.all { it == "0" || it.endsWith("000") || it == "900" || it == "1500" || it == "3000" || it == "6000" } ->
                    // silence vs floating quiet: disambiguate by option count
                    if (values.size >= 4) graph.silenceAutoStopMs.toString()
                    else graph.floatingQuietStopMs.toString()
                else -> values.firstOrNull().orEmpty()
            }
            group.refresh(current)
        }
    }

    private fun linkRow(
        parent: LinearLayout,
        title: String,
        sub: String,
        action: () -> Unit,
    ) {
        val row = baseRow(parent)
        ripple(row)
        row.isClickable = true
        row.isFocusable = true
        titles(row, title, sub)
        row.addView(TextView(this).apply {
            text = "›"
            textSize = 26f
            setTextColor(onVariant())
        })
        row.setOnClickListener { action() }
    }
}
