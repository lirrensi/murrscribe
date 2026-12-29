package com.murrscribe

import androidx.appcompat.app.AppCompatActivity
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.murrscribe.core.DefaultCatalog
import com.murrscribe.core.ModelDescriptor
import com.murrscribe.setup.PackInstaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Model setup (the logical layer): the bundled catalog lists packs by the
 * languages they cover; the user picks a language, downloads exactly the
 * pack they need (resumable, size+SHA-256 verified, atomic), and taps Use.
 * Downloads never happen implicitly — dictation stays fully offline after.
 */
class SetupActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var installer: PackInstaller
    private lateinit var packList: LinearLayout
    private lateinit var statusLine: TextView
    private lateinit var languageSpinner: Spinner
    private lateinit var cancelButton: Button

    private var downloadJob: Job? = null
    private var spinnerWarmingUp = false

    private class RowViews(
        val descriptor: ModelDescriptor,
        val status: TextView,
        val download: Button,
        val use: Button,
        val delete: Button,
    )

    private val rows = mutableListOf<RowViews>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        installer = PackInstaller(appGraph())
        packList = findViewById(R.id.packList)
        statusLine = findViewById(R.id.setupStatus)
        languageSpinner = findViewById(R.id.languageSpinner)
        cancelButton = findViewById(R.id.btnCancelDownload)
        cancelButton.setOnClickListener { downloadJob?.cancel() }

        setupLanguageSpinner()
        buildRows()
        refreshAll()
    }

    private fun setupLanguageSpinner() {
        val graph = appGraph()
        val languages = DefaultCatalog.allLanguages().ifEmpty { listOf("en") }
        val adapter = ArrayAdapter(
            this,
            R.layout.spinner_item,
            languages.map { languageLabel(it) },
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        languageSpinner.adapter = adapter
        val selectedIndex = languages.indexOfFirst {
            it.equals(graph.selectedLanguage, ignoreCase = true)
        }.coerceAtLeast(0)
        spinnerWarmingUp = true
        languageSpinner.setSelection(selectedIndex)
        spinnerWarmingUp = false
        languageSpinner.onItemSelectedListener =
            object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: android.widget.AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long,
                ) {
                    if (spinnerWarmingUp) return
                    graph.selectedLanguage = languages[position]
                    statusLine.text = "Spoken language: ${languageLabel(languages[position])}"
                }

                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            }
    }

    private fun languageLabel(code: String): String {
        val base = code.substringBefore("-").substringBefore("_")
        val display = try {
            java.util.Locale.forLanguageTag(base).getDisplayLanguage(java.util.Locale.ROOT)
        } catch (e: Exception) {
            base
        }
        return if (display.isBlank()) code else "$display ($code)"
    }

    private fun buildRows() {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        for (descriptor in DefaultCatalog.packs) {
            val card = com.google.android.material.card.MaterialCardView(this).apply {
                radius = dp(16).toFloat()
                cardElevation = dp(2).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(12) }
            }
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            val title = TextView(this).apply {
                text = descriptor.displayName
                textSize = 17f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Color.parseColor("#1D1B20"))
            }
            val status = TextView(this).apply {
                textSize = 14f
                setTextColor(Color.parseColor("#49454F"))
            }
            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun rowButton(label: String, outlined: Boolean): Button {
                val button = if (outlined) {
                    com.google.android.material.button.MaterialButton(
                        this@SetupActivity,
                        null,
                        com.google.android.material.R.attr.materialButtonOutlinedStyle,
                    )
                } else {
                    com.google.android.material.button.MaterialButton(this@SetupActivity)
                }
                return button.apply {
                    text = label
                    textSize = 13f
                    isAllCaps = false
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    cornerRadius = dp(12)
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
                    ).apply { marginStart = dp(4); marginEnd = dp(4) }
                }
            }
            val download = rowButton("Download", outlined = false)
            val use = rowButton("Use", outlined = true)
            val delete = rowButton("Delete", outlined = true)
            buttons.addView(download)
            buttons.addView(use)
            buttons.addView(delete)
            container.addView(title)
            container.addView(status)
            container.addView(buttons)
            card.addView(container)
            packList.addView(card)

            val row = RowViews(descriptor, status, download, use, delete)
            rows += row
            download.setOnClickListener { startDownload(row) }
            use.setOnClickListener {
                val graph = appGraph()
                graph.selectedPackId = descriptor.id
                if (!descriptor.languages.any {
                        it.equals(graph.selectedLanguage, ignoreCase = true)
                    }
                ) {
                    graph.selectedLanguage = preferredLanguage(descriptor)
                }
                refreshAll()
                statusLine.text = "${descriptor.displayName} selected for dictation."
            }
            delete.setOnClickListener {
                installer.delete(descriptor)
                if (appGraph().selectedPackId == descriptor.id) {
                    appGraph().selectedPackId = DefaultCatalog.DEFAULT_PACK_ID
                }
                refreshAll()
                statusLine.text = "${descriptor.displayName} deleted."
            }
        }
    }

    private fun preferredLanguage(descriptor: ModelDescriptor): String {
        val graph = appGraph()
        if (descriptor.languages.any { it.equals(graph.selectedLanguage, true) }) {
            return graph.selectedLanguage
        }
        if (descriptor.languages.any { it.equals("en", true) }) return "en"
        return descriptor.languages.firstOrNull { !it.equals("auto", true) } ?: "en"
    }

    private fun startDownload(row: RowViews) {
        if (downloadJob?.isActive == true) return
        val descriptor = row.descriptor
        cancelButton.visibility = View.VISIBLE
        downloadJob = scope.launch {
            try {
                installer.install(descriptor) { label, fraction ->
                    runOnUiThread {
                        val pct = fraction?.let { " — ${(it * 100).toInt()}%" } ?: ""
                        row.status.text = "Downloading $label$pct"
                        statusLine.text = "Downloading ${descriptor.displayName}…"
                    }
                }
                val graph = appGraph()
                graph.selectedPackId = descriptor.id
                graph.selectedLanguage = preferredLanguage(descriptor)
                statusLine.text = "Installed and selected: ${descriptor.displayName}"
                Toast.makeText(this@SetupActivity, "Model installed", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                statusLine.text = "Download cancelled — partial files keep for resume."
            } catch (e: Exception) {
                statusLine.text = "Download failed: ${e.message}"
            } finally {
                cancelButton.visibility = View.GONE
                refreshAll()
            }
        }
    }

    private fun refreshAll() {
        val graph = appGraph()
        for (row in rows) {
            val d = row.descriptor
            val installed = graph.isPackInstalled(d)
            val selected = graph.selectedPackId == d.id
            val sizeMb = d.totalSizeBytes / 1_000_000.0
            row.status.text = buildString {
                append(if (installed) "Installed" else "Not downloaded")
                if (selected) append(" • SELECTED")
                append(" • %.0f MB".format(Locale.US, sizeMb))
                append(" • ${d.engineId}")
                if (d.minRamMb != null) append(" • needs ~${d.minRamMb} MB RAM")
            }
            row.use.isEnabled = installed
            row.delete.isEnabled = installed
            row.download.isEnabled = !installed
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
