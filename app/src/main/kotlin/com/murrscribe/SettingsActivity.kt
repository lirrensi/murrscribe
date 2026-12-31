package com.murrscribe

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.switchmaterial.SwitchMaterial
import com.murrscribe.core.DefaultCatalog
import com.murrscribe.core.LanguageSelection
import com.murrscribe.core.Transcript
import com.murrscribe.engine.remote.RemoteProviders
import com.murrscribe.engine.remote.RemoteRequestBuilder
import com.murrscribe.engine.remote.RemoteTextFixer
import com.murrscribe.engine.remote.TextFixPresets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * The app's Settings page (donor inventories: Whisper+ SettingsActivity and
 * HumType's Writing/Floating/Easier cards — see docs/SETTINGS_INVENTORY.md
 * for adopted/deferred/rejected mapping). Everything here writes through
 * to AppGraph settings immediately; dictation behavior reads live values.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var body: LinearLayout
    private val radioGroups = mutableListOf<RadioGroup>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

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

        // ------------------------------------------------ spoken languages
        // The checked set is a whitelist every engine path enforces:
        // unchecked languages are never offered to auto-detection, so e.g.
        // an en+ru user can't have Russian misread as Ukrainian any more.
        section(getString(R.string.sec_languages))
        val languagesCard = card()
        val availableLanguages = run {
            val fromInstalled = graph.catalogPacks
                .filter { graph.isPackInstalled(it) }
                .flatMap { it.languages }
            val base = fromInstalled.ifEmpty {
                graph.catalogById(DefaultCatalog.DEFAULT_PACK_ID)?.languages.orEmpty()
            }.ifEmpty { listOf("en") }
            // Always list currently checked languages too, so they can be
            // unchecked even if their pack was deleted since.
            (base.mapNotNull { LanguageSelection.base(it) } + graph.selectedLanguages)
                .distinct()
        }
        val langChecks = mutableListOf<Triple<String, View, MaterialCheckBox>>()
        var applyingAuto = false
        var manualBeforeAuto = graph.selectedLanguages.takeIf { it.isNotEmpty() }
            ?: availableLanguages
        fun persistLanguages() {
            if (applyingAuto) return
            val chosen = availableLanguages.filter { code ->
                langChecks.firstOrNull { it.first == code }?.third?.isChecked == true
            }
            if (chosen.isNotEmpty()) {
                graph.selectedLanguages = chosen
                manualBeforeAuto = chosen
            }
        }
        fun setLanguageRowsEnabled(enabled: Boolean) {
            langChecks.forEach { (_, row, box) ->
                row.isEnabled = enabled
                row.alpha = if (enabled) 1f else 0.45f
                box.isEnabled = enabled
            }
        }
        // Auto: no stored restriction — every pack uses all of its own
        // languages (including packs installed later). Toggling off
        // restores the manual set from before Auto was switched on.
        checkRow(
            languagesCard,
            getString(R.string.set_languages_auto),
            getString(R.string.set_languages_auto_sub),
            graph.autoLanguageSelection,
        ) { on ->
            applyingAuto = true
            if (on) {
                manualBeforeAuto = graph.selectedLanguages.takeIf { it.isNotEmpty() }
                    ?: manualBeforeAuto
                graph.selectedLanguages = emptyList()
                langChecks.forEach { it.third.isChecked = true }
                setLanguageRowsEnabled(false)
            } else {
                val restored = manualBeforeAuto
                    .filter { code -> availableLanguages.any { it.equals(code, true) } }
                    .ifEmpty { availableLanguages }
                graph.selectedLanguages = restored
                langChecks.forEach { (code, _, box) ->
                    box.isChecked = restored.any { it.equals(code, ignoreCase = true) }
                }
                setLanguageRowsEnabled(true)
            }
            applyingAuto = false
        }
        divider(languagesCard)
        var firstLangRow = true
        for (code in availableLanguages) {
            if (!firstLangRow) divider(languagesCard)
            firstLangRow = false
            lateinit var box: MaterialCheckBox
            val (rowView, assigned) = checkRow(
                languagesCard,
                languageLabel(code),
                null,
                graph.autoLanguageSelection ||
                    graph.selectedLanguages.any { it.equals(code, ignoreCase = true) },
                enabled = !graph.autoLanguageSelection,
            ) { on ->
                if (applyingAuto) return@checkRow
                if (!on && langChecks.count { it.third.isChecked } == 0) {
                    // Last checked language: keep it, say why.
                    box.isChecked = true
                    Toast.makeText(
                        this, R.string.set_languages_at_least_one, Toast.LENGTH_SHORT,
                    ).show()
                    return@checkRow
                }
                persistLanguages()
            }
            box = assigned
            langChecks += Triple(code, rowView, box)
        }
        hint(languagesCard, getString(R.string.set_languages_hint))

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

        // ------------------------------------------------ AI text fixing (opt-in)
        // One unified OpenAI-compatible endpoint (base URL + optional key
        // + model id). Quick-fill sets the base (e.g. OpenRouter) in two
        // taps; Fetch models replaces typing a model id by picking one.
        // Custom IDs typed into the model field always work as-is.
        section(getString(R.string.sec_textfix))
        val fixCard = card()
        val fixFields = mutableListOf<EditText>()
        lateinit var fixBaseEdit: EditText
        lateinit var fixModelEdit: EditText
        fun setFixFieldsEnabled(on: Boolean) {
            for (f in fixFields) {
                f.isEnabled = on
                f.alpha = if (on) 1f else 0.45f
            }
        }
        switchRow(
            fixCard,
            getString(R.string.set_fix),
            getString(R.string.set_fix_sub),
            graph.textFixEnabled,
        ) { on ->
            graph.textFixEnabled = on
            setFixFieldsEnabled(on)
        }
        divider(fixCard)
        switchRow(
            fixCard,
            getString(R.string.set_fix_noreason),
            getString(R.string.set_fix_noreason_sub),
            graph.textFixDisableReasoning,
        ) { on ->
            graph.textFixDisableReasoning = on
        }
        divider(fixCard)
        linkRow(
            fixCard,
            getString(R.string.set_fix_quickfill),
            getString(R.string.set_fix_quickfill_sub),
        ) {
            val labels = TextFixPresets.list.map { preset ->
                "${preset.displayName} — ${preset.baseUrl.ifBlank { "(LAN URL)" }}"
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.set_fix_quickfill))
                .setSingleChoiceItems(labels, -1) { dialog, which ->
                    val preset = TextFixPresets.list[which]
                    graph.textFixBaseUrl = preset.baseUrl
                    fixBaseEdit.setText(preset.baseUrl)
                    if (preset.suggestedModel.isNotBlank()) {
                        graph.textFixModel = preset.suggestedModel
                        fixModelEdit.setText(preset.suggestedModel)
                    }
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        divider(fixCard)
        fixBaseEdit = inputRow(
            fixCard,
            getString(R.string.set_fix_base),
            "https://openrouter.ai/api/v1",
            password = false,
            initial = graph.textFixBaseUrl,
        ) { graph.textFixBaseUrl = it }
        fixFields += fixBaseEdit
        divider(fixCard)
        fixFields += inputRow(
            fixCard,
            getString(R.string.set_fix_key),
            getString(R.string.set_fix_key_sub),
            password = true,
            initial = graph.textFixApiKey,
        ) { graph.textFixApiKey = it }
        divider(fixCard)
        fixModelEdit = inputRow(
            fixCard,
            getString(R.string.set_fix_model),
            getString(R.string.set_fix_model_sub),
            password = false,
            initial = graph.textFixModel,
        ) { graph.textFixModel = it }
        fixFields += fixModelEdit
        divider(fixCard)
        fixFields += promptRow(
            fixCard,
            getString(R.string.set_fix_prompt),
            RemoteTextFixer.DEFAULT_SYSTEM_PROMPT,
            graph.textFixPrompt,
        ) { graph.textFixPrompt = it }
        setFixFieldsEnabled(graph.textFixEnabled)
        divider(fixCard)
        linkRow(
            fixCard,
            getString(R.string.set_fix_fetch),
            getString(R.string.set_fix_fetch_sub),
        ) {
            val cfg = graph.textFixConfig()
            if (cfg.normalizedBase() == null) {
                Toast.makeText(this, R.string.set_fix_not_ready, Toast.LENGTH_SHORT).show()
            } else {
                val progress = AlertDialog.Builder(this)
                    .setMessage(getString(R.string.set_fix_working))
                    .setCancelable(false)
                    .create()
                progress.show()
                scope.launch {
                    try {
                        val models = RemoteTextFixer.fetchModels(cfg)
                        progress.dismiss()
                        if (models.isEmpty()) {
                            Toast.makeText(
                                this@SettingsActivity,
                                getString(R.string.set_fix_fetch_failed, "empty list"),
                                Toast.LENGTH_LONG,
                            ).show()
                        } else {
                            AlertDialog.Builder(this@SettingsActivity)
                                .setTitle(getString(R.string.set_fix_fetch_title))
                                .setSingleChoiceItems(
                                    models.toTypedArray(),
                                    models.indexOf(graph.textFixModel),
                                ) { dialog, which ->
                                    graph.textFixModel = models[which]
                                    fixModelEdit.setText(models[which])
                                    dialog.dismiss()
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                        }
                    } catch (e: Exception) {
                        progress.dismiss()
                        AlertDialog.Builder(this@SettingsActivity)
                            .setMessage(getString(R.string.set_fix_fetch_failed, e.message ?: "error"))
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                    }
                }
            }
        }
        divider(fixCard)
        linkRow(
            fixCard,
            getString(R.string.set_fix_test),
            getString(R.string.set_fix_test_sub),
        ) {
            val cfg = graph.textFixConfig()
            if (!cfg.isReady()) {
                Toast.makeText(this, R.string.set_fix_not_ready, Toast.LENGTH_SHORT).show()
            } else {
                val progress = AlertDialog.Builder(this)
                    .setMessage(getString(R.string.set_fix_working))
                    .setCancelable(false)
                    .create()
                progress.show()
                scope.launch {
                    val sample = "um hello uh this is teh test and the the model shoud fix this"
                    val message = try {
                        val out = RemoteTextFixer(cfg).process(
                            Transcript(text = sample, language = "en", rawText = sample),
                            "en",
                        )
                        "$sample\n\n→\n\n${out.text}"
                    } catch (e: Exception) {
                        e.message ?: "error"
                    }
                    progress.dismiss()
                    AlertDialog.Builder(this@SettingsActivity)
                        .setTitle(getString(R.string.set_fix_test_title))
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }

        // ------------------------------------------------ remote (opt-in)
        section(getString(R.string.sec_remote))
        val remoteCard = card()
        val remoteFields = mutableListOf<EditText>()
        var modelEdit: EditText? = null
        var endpointEdit: EditText? = null
        fun refreshRemoteHints() {
            val preset = RemoteProviders.byId(graph.remoteProviderId)
            val defaultModel = preset?.defaultModel.orEmpty()
            modelEdit?.hint = if (defaultModel.isBlank()) {
                getString(R.string.set_remote_model)
            } else {
                "${getString(R.string.set_remote_model)} — blank = $defaultModel"
            }
            val presetEndpoint = preset?.endpointUrl.orEmpty()
            endpointEdit?.hint = if (presetEndpoint.isBlank()) {
                "http://192.168.1.10:8000/v1/audio/transcriptions"
            } else {
                "Blank = $presetEndpoint"
            }
        }
        fun setRemoteFieldsEnabled(on: Boolean) {
            for (f in remoteFields) {
                f.isEnabled = on
                f.alpha = if (on) 1f else 0.45f
            }
        }
        switchRow(
            remoteCard,
            getString(R.string.set_remote),
            getString(R.string.set_remote_sub),
            graph.remoteEnabled,
        ) { on ->
            graph.remoteEnabled = on
            setRemoteFieldsEnabled(on)
        }
        divider(remoteCard)
        textIn(remoteCard, getString(R.string.set_remote_provider), bold = true)
        radioGroup(
            remoteCard,
            RemoteProviders.presets.map { Triple(it.id, it.displayName, it.subtitle) },
            { graph.remoteProviderId },
        ) { id ->
            graph.remoteProviderId = id
            // Switching providers resets model/endpoint overrides to the new
            // preset's defaults (the old provider's values would be wrong).
            graph.remoteModel = ""
            graph.remoteEndpoint = ""
            modelEdit?.setText("")
            endpointEdit?.setText("")
            refreshRemoteHints()
        }
        divider(remoteCard)
        remoteFields += inputRow(
            remoteCard,
            getString(R.string.set_remote_key),
            getString(R.string.set_remote_key_sub),
            password = true,
            initial = graph.remoteApiKey,
        ) { graph.remoteApiKey = it }
        divider(remoteCard)
        modelEdit = inputRow(
            remoteCard,
            getString(R.string.set_remote_model),
            "",
            password = false,
            initial = graph.remoteModel,
        ) { graph.remoteModel = it }
        remoteFields += modelEdit
        divider(remoteCard)
        endpointEdit = inputRow(
            remoteCard,
            getString(R.string.set_remote_endpoint),
            "",
            password = false,
            initial = graph.remoteEndpoint,
        ) { graph.remoteEndpoint = it }
        remoteFields += endpointEdit
        refreshRemoteHints()
        setRemoteFieldsEnabled(graph.remoteEnabled)
        hint(remoteCard, getString(R.string.set_remote_hint))
        divider(remoteCard)
        linkRow(
            remoteCard,
            getString(R.string.set_remote_preview),
            getString(R.string.set_remote_preview_sub),
        ) {
            val message = try {
                RemoteRequestBuilder.preview(graph.remoteConfig(), graph.selectedLanguage)
            } catch (e: Exception) {
                e.message ?: "could not build preview"
            }
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.set_remote_preview_title))
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }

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

    /** Returns the row + its checkbox so callers can read/revert state. */
    private fun checkRow(
        parent: LinearLayout,
        title: String,
        sub: String?,
        checked: Boolean,
        enabled: Boolean = true,
        onChange: (Boolean) -> Unit,
    ): Pair<View, MaterialCheckBox> {
        val row = baseRow(parent)
        titles(row, title, sub)
        val box = MaterialCheckBox(this).apply {
            isChecked = checked
            isFocusable = false
            isEnabled = enabled
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        row.addView(box)
        row.isEnabled = enabled
        row.alpha = if (enabled) 1f else 0.45f
        row.setOnClickListener { if (row.isEnabled) box.isChecked = !box.isChecked }
        return row to box
    }

    /** "English (en)" — display name in the device locale, never a bare code. */
    private fun languageLabel(code: String): String {
        val base = LanguageSelection.base(code) ?: code
        val display = try {
            Locale.forLanguageTag(base).getDisplayLanguage(Locale.getDefault())
                .replaceFirstChar { it.titlecase(Locale.getDefault()) }
        } catch (e: Exception) {
            base
        }
        return if (display.isBlank() || display.equals(base, ignoreCase = true)) {
            base.uppercase(Locale.ROOT)
        } else {
            "$display (${base.lowercase(Locale.ROOT)})"
        }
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

    /** Labelled single-line text field (API key / model / endpoint). */
    private fun inputRow(
        parent: LinearLayout,
        label: String,
        hintText: String,
        password: Boolean,
        initial: String,
        onText: (String) -> Unit,
    ): EditText {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        col.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(onSurface())
        })
        val edit = EditText(this).apply {
            hint = hintText
            textSize = 15f
            isSingleLine = true
            setText(initial)
            setSelection(initial.length)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (password) {
                    InputType.TYPE_TEXT_VARIATION_PASSWORD
                } else {
                    InputType.TYPE_TEXT_VARIATION_URI
                }
        }
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(e: Editable?) {
                onText(e?.toString()?.trim().orEmpty())
            }
        })
        col.addView(edit)
        parent.addView(col)
        return edit
    }

    /**
     * Multi-line prompt editor: [hintText] is the built-in default
     * prompt shown (greyed) while the field is empty — blank always
     * means "use the default", typing replaces it wholesale.
     */
    private fun promptRow(
        parent: LinearLayout,
        label: String,
        hintText: String,
        initial: String,
        onText: (String) -> Unit,
    ): EditText {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        col.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(onSurface())
        })
        val edit = EditText(this).apply {
            hint = hintText
            textSize = 14f
            isSingleLine = false
            minLines = 4
            maxLines = 10
            gravity = Gravity.TOP or Gravity.START
            setText(initial)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(e: Editable?) {
                onText(e?.toString().orEmpty())
            }
        })
        col.addView(edit)
        parent.addView(col)
        return edit
    }

    private fun refreshRadios() {
        val graph = appGraph()
        for (group in radioGroups) {
            // Refresh by matching against the group's live setting: detector
            // radios carry lid values; others were refreshed at click time.
            // Simplest correct approach: recompute from known mappings by
            // checking the first row's value domain.
            val values = group.rows.map { it.third }
            val remoteProviderIds = RemoteProviders.presets.map { it.id }.toSet()
            val current = when {
                values.all { it in remoteProviderIds } -> graph.remoteProviderId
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
