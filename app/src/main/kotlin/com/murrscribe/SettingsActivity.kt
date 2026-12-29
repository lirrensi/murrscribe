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

        intro(getString(R.string.settings_intro))

        // ------------------------------------------------ language detection
        section(getString(R.string.sec_detection))
        val detectionCard = card()
        val detectorGroup = mutableListOf<Triple<View, MaterialRadioButton, String>>()
        switchRow(
            detectionCard,
            getString(R.string.set_detect),
            getString(R.string.set_detect_sub),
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
            detectionCard, getString(R.string.set_det_telegram),
            getString(R.string.set_det_telegram_sub),
            graph.lidMode == "telegram", graph.lidEnabled,
        ) {
            graph.lidMode = "telegram"
            refreshRadios()
        }
        detectorGroup += Triple(telegram.first, telegram.second, "telegram")
        divider(detectionCard)
        val sherpa = radioRow(
            detectionCard, getString(R.string.set_det_sherpa),
            getString(R.string.set_det_sherpa_sub),
            graph.lidMode == "sherpa", graph.lidEnabled,
        ) {
            graph.lidMode = "sherpa"
            refreshRadios()
        }
        detectorGroup += Triple(sherpa.first, sherpa.second, "sherpa")
        radioGroups += RadioGroup(detectorGroup.toMutableList())
        hint(detectionCard, getString(R.string.set_det_hint))

        // ------------------------------------------------ voice activity
        section(getString(R.string.sec_vad))
        val vadCard = card()
        radioGroup(
            vadCard,
            listOf(
                Triple("low", getString(R.string.vad_low), getString(R.string.vad_low_sub)),
                Triple("normal", getString(R.string.vad_normal), getString(R.string.vad_normal_sub)),
                Triple("high", getString(R.string.vad_high), getString(R.string.vad_high_sub)),
            ),
            { graph.vadSensitivity },
        ) { graph.vadSensitivity = it }
        hint(vadCard, getString(R.string.vad_hint))

        // ------------------------------------------------ recording
        section(getString(R.string.sec_recording))
        val recCard = card()
        textIn(recCard, getString(R.string.set_kbd_silence), bold = true)
        radioGroup(
            recCard,
            listOf(
                Triple("0", getString(R.string.sil_off), getString(R.string.sil_off_sub)),
                Triple("900", getString(R.string.sil_09), getString(R.string.sil_09_sub)),
                Triple("1500", getString(R.string.sil_15), getString(R.string.sil_15_sub)),
                Triple("3000", getString(R.string.sil_3), getString(R.string.sil_3_sub)),
            ),
            { graph.silenceAutoStopMs.toString() },
        ) { graph.silenceAutoStopMs = it.toInt() }
        divider(recCard)
        textIn(recCard, getString(R.string.set_float_quiet), bold = true)
        radioGroup(
            recCard,
            listOf(
                Triple("0", getString(R.string.sil_off), getString(R.string.fq_off_sub)),
                Triple("3000", getString(R.string.sil_3), getString(R.string.fq_3_sub)),
                Triple("6000", getString(R.string.fq_6), getString(R.string.fq_6_sub)),
            ),
            { graph.floatingQuietStopMs.toString() },
        ) { graph.floatingQuietStopMs = it.toInt() }
        graph.syncFloatingSettings()

        // ------------------------------------------------ floating mic
        section(getString(R.string.sec_floating))
        val floatCard = card()
        switchRow(
            floatCard,
            getString(R.string.set_autoinsert),
            getString(R.string.set_autoinsert_sub),
            graph.floatingAutoInsert,
        ) { on ->
            graph.floatingAutoInsert = on
            graph.syncFloatingSettings()
        }
        divider(floatCard)
        switchRow(
            floatCard,
            getString(R.string.set_liveinsert),
            getString(R.string.set_liveinsert_sub),
            graph.floatingLiveInsert,
        ) { on ->
            graph.floatingLiveInsert = on
            graph.syncFloatingSettings()
        }

        // ------------------------------------------------ writing
        section(getString(R.string.sec_writing))
        val writingCard = card()
        switchRow(
            writingCard,
            getString(R.string.set_cleanup),
            getString(R.string.set_cleanup_sub),
            graph.cleanupEnabled,
        ) { graph.cleanupEnabled = it }

        // ------------------------------------------------ appearance
        section(getString(R.string.sec_appearance))
        val themeCard = card()
        radioGroup(
            themeCard,
            listOf(
                Triple("system", getString(R.string.theme_system), getString(R.string.theme_system_sub)),
                Triple("light", getString(R.string.theme_light), getString(R.string.theme_light_sub)),
                Triple("dark", getString(R.string.theme_dark), getString(R.string.theme_dark_sub)),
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
        section(getString(R.string.sec_system))
        val sysCard = card()
        var first = true
        fun link(title: String, sub: String, action: () -> Unit) {
            if (!first) divider(sysCard)
            first = false
            linkRow(sysCard, title, sub, action)
        }
        link(getString(R.string.link_model_setup), getString(R.string.link_model_setup_sub)) {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        link(getString(R.string.link_kbd), getString(R.string.link_kbd_sub)) {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        link(getString(R.string.link_a11y), getString(R.string.link_a11y_sub)) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        link(getString(R.string.link_overlay), getString(R.string.link_overlay_sub)) {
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
