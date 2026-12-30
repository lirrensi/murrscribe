package com.murrscribe

import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.murrscribe.core.DefaultCatalog
import com.murrscribe.core.ModelDescriptor
import com.murrscribe.setup.PackInstaller
import com.murrscribe.setup.RemoteCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Model select (the logical layer): the bundled catalog lists packs by the
 * languages they cover; the user picks a language, downloads exactly the
 * pack they need (resumable, size+SHA-256 verified, atomic), and taps Use.
 * Downloads never happen implicitly — dictation stays fully offline after.
 *
 * Card anatomy: title + state badge, language coverage line, size/engine/RAM
 * meta line, optional progress line, and only the buttons that make sense
 * for the pack's state (Download when absent; Use/Delete when installed;
 * a disabled "✓ Selected" in place of Use for the active pack). The active
 * card is stroked in primary on the secondary container — selection must be
 * visible at a glance, not buried in a status sentence.
 */
class SetupActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var installer: PackInstaller
    private lateinit var packList: LinearLayout
    private lateinit var statusLine: TextView
    private lateinit var packCount: TextView
    private lateinit var languageField: AutoCompleteTextView
    private lateinit var cancelButton: Button
    private lateinit var downloadProgress: LinearProgressIndicator

    private var downloadJob: Job? = null
    private var languages: List<String> = listOf("en")

    private class RowViews(
        val descriptor: ModelDescriptor,
        val card: MaterialCardView,
        val badge: TextView,
        val meta: TextView,
        val progress: TextView,
        val download: Button,
        val use: Button,
        val delete: Button,
    )

    private val rows = mutableListOf<RowViews>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        findViewById<View>(R.id.root).applySystemBarInsets()
        installer = PackInstaller(appGraph())
        packList = findViewById(R.id.packList)
        statusLine = findViewById(R.id.setupStatus)
        packCount = findViewById(R.id.packCount)
        languageField = findViewById(R.id.languageField)
        cancelButton = findViewById(R.id.btnCancelDownload)
        downloadProgress = findViewById(R.id.downloadProgress)
        cancelButton.setOnClickListener { downloadJob?.cancel() }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnRefreshIndex)
            .setOnClickListener { fetchIndex(manual = true) }
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
            .setNavigationOnClickListener { finish() }

        setupLanguageField()
        buildRows()
        refreshAll()
        fetchIndex(manual = false) // silent Git-index refresh; bundled fallback on any failure
    }

    /**
     * Fetches the remote Git index (catalog.json). On a validated, changed
     * index the pack list + language choices rebuild in place; on any
     * failure the current (cached/bundled) catalog stays untouched.
     */
    private fun fetchIndex(manual: Boolean) {
        if (downloadJob?.isActive == true) {
            if (manual) statusLine.text = getString(R.string.setup_status_wait_download)
            return
        }
        scope.launch {
            if (manual) statusLine.text = getString(R.string.setup_status_refreshing)
            try {
                val packs = RemoteCatalog.fetch(this@SetupActivity)
                val changed = appGraph().applyRemoteCatalog(packs)
                Log.d(TAG, "remote index: ${packs.size} packs, changed=$changed")
                if (changed) {
                    rebuildCatalog()
                    statusLine.text =
                        getString(R.string.setup_status_index_updated, packs.size)
                } else if (manual) {
                    statusLine.text = getString(R.string.setup_status_index_current, packs.size)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "remote index fetch failed: ${e.message}")
                if (manual) {
                    statusLine.text =
                        getString(R.string.setup_status_index_failed, e.message)
                }
            }
        }
    }

    private fun rebuildCatalog() {
        rows.clear()
        packList.removeAllViews()
        setupLanguageField()
        buildRows()
        refreshAll()
    }

    private fun sectionOf(descriptor: ModelDescriptor): String =
        descriptor.section.ifBlank {
            when (descriptor.engineId) {
                "tinyasr" -> DefaultCatalog.SECTION_TELEGRAM
                "sherpa-onnx" -> "Sherpa-ONNX · " + when (descriptor.family) {
                    "whisper" -> "Whisper"
                    "moonshine" -> "Moonshine"
                    "sensevoice" -> "SenseVoice"
                    "paraformer" -> "Paraformer"
                    "dolphin" -> "Dolphin"
                    "canary", "cohere" -> "Canary & Cohere"
                    "nemo" -> "NeMo / Parakeet"
                    "zipformerctc" -> "Zipformer"
                    // "transducer" deliberately unmapped: it is the shared
                    // encoder/decoder/joiner RNN-T format (Zipformer, NeMo,
                    // GigaAM, TinyASR-Zipformer...), not an architecture —
                    // labelling it "Zipformer" misnames every other family
                    // that uses it. Falls through to "Transducer".
                    else -> descriptor.family.replaceFirstChar { it.titlecase() }
                }
                else -> descriptor.engineId
            }
        }

    private fun sectionHeader(section: String, count: Int, first: Boolean): View {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val onSurface = ContextCompat.getColor(this, R.color.murrscribe_on_surface)
        val onVariant = ContextCompat.getColor(this, R.color.murrscribe_on_surface_variant)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(if (first) 6 else 26)
                bottomMargin = dp(12)
            }
        }
        box.addView(TextView(this).apply {
            text = section
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(onSurface)
        })
        box.addView(TextView(this).apply {
            text = resources.getQuantityString(R.plurals.setup_pack_count, count, count)
            textSize = 12f
            setTextColor(onVariant)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        })
        box.addView(com.google.android.material.divider.MaterialDivider(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })
        return box
    }

    private fun setupLanguageField() {
        val graph = appGraph()
        languages = graph.allCatalogLanguages()
            .filter { !it.equals("auto", ignoreCase = true) }
            .ifEmpty { listOf("en") }
        val adapter = ArrayAdapter(
            this,
            R.layout.dropdown_item,
            languages.map { languageLabel(it) },
        )
        languageField.setAdapter(adapter)
        val selectedIndex = languages.indexOfFirst {
            it.equals(graph.selectedLanguage, ignoreCase = true)
        }.coerceAtLeast(0)
        languageField.setText(languageLabel(languages[selectedIndex]), false)
        languageField.setOnClickListener { languageField.showDropDown() }
        languageField.setOnItemClickListener { _, _, position, _ ->
            graph.selectedLanguage = languages[position]
            statusLine.text =
                getString(R.string.setup_status_language, languageLabel(languages[position]))
            refreshAll()
        }
    }

    /** "English (en)" — display name in English, never the ROOT-locale code. */
    private fun languageLabel(code: String): String {
        val base = code.substringBefore("-").substringBefore("_")
        val display = languageName(code)
        return if (display.equals(base, ignoreCase = true)) {
            code.uppercase(Locale.ROOT)
        } else {
            "$display (${base.lowercase(Locale.ROOT)})"
        }
    }

    private fun languageName(code: String): String {
        val base = code.substringBefore("-").substringBefore("_").lowercase(Locale.ROOT)
        if (base == "auto") return "Automatic"
        val display = try {
            Locale.forLanguageTag(base).getDisplayLanguage(Locale.getDefault())
                .replaceFirstChar { it.titlecase(Locale.getDefault()) }
        } catch (e: Exception) {
            base
        }
        return display.ifBlank { code }
    }

    private fun buildRows() {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val onSurface = ContextCompat.getColor(this, R.color.murrscribe_on_surface)
        val onVariant = ContextCompat.getColor(this, R.color.murrscribe_on_surface_variant)

        val catalog = appGraph().catalogPacks
        val sectionCounts = catalog.groupingBy { sectionOf(it) }.eachCount()
        var currentSection: String? = null
        for (descriptor in catalog) {
            val section = sectionOf(descriptor)
            if (section != currentSection) {
                packList.addView(
                    sectionHeader(section, sectionCounts[section] ?: 0, currentSection == null),
                )
                currentSection = section
            }
            val card = MaterialCardView(this).apply {
                radius = dp(20).toFloat()
                cardElevation = dp(1).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(12) }
            }
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(16), dp(18), dp(16))
            }

            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val title = TextView(this).apply {
                text = descriptor.displayName
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(onSurface)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val badge = TextView(this).apply {
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                letterSpacing = 0.06f
                setPadding(dp(10), dp(4), dp(10), dp(5))
                maxLines = 1
            }
            header.addView(title)
            header.addView(badge)

            val languagesView = TextView(this).apply {
                text = descriptor.languages.joinToString(" • ") { languageName(it) }
                textSize = 14f
                setTextColor(onSurface)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            }
            val meta = TextView(this).apply {
                textSize = 13f
                setTextColor(onVariant)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(3) }
            }
            val progress = TextView(this).apply {
                textSize = 13f
                setTextColor(onVariant)
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) }
            }

            val buttons = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(14) }
            }
            fun rowButton(label: String, outlined: Boolean): Button {
                val button = if (outlined) {
                    MaterialButton(
                        this@SetupActivity,
                        null,
                        com.google.android.material.R.attr.materialButtonOutlinedStyle,
                    )
                } else {
                    MaterialButton(this@SetupActivity)
                }
                return button.apply {
                    text = label
                    textSize = 14f
                    isAllCaps = false
                    minimumHeight = dp(44)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    cornerRadius = dp(12)
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
                    ).apply { marginStart = dp(4); marginEnd = dp(4) }
                }
            }
            val download = rowButton(getString(R.string.setup_btn_download), outlined = false)
            val use = rowButton(getString(R.string.setup_btn_use), outlined = false)
            val delete = rowButton(getString(R.string.setup_btn_delete), outlined = true)
            buttons.addView(download)
            buttons.addView(use)
            buttons.addView(delete)

            container.addView(header)
            container.addView(languagesView)
            container.addView(meta)
            container.addView(progress)
            container.addView(buttons)
            card.addView(container)
            packList.addView(card)

            val row = RowViews(descriptor, card, badge, meta, progress, download, use, delete)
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
                    languageField.setText(languageLabel(graph.selectedLanguage), false)
                }
                refreshAll()
                statusLine.text = getString(R.string.setup_status_selected, descriptor.displayName)
            }
            delete.setOnClickListener {
                installer.delete(descriptor)
                if (appGraph().selectedPackId == descriptor.id) {
                    appGraph().selectedPackId = DefaultCatalog.DEFAULT_PACK_ID
                }
                refreshAll()
                statusLine.text = getString(R.string.setup_status_deleted, descriptor.displayName)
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
        downloadProgress.visibility = View.VISIBLE
        downloadProgress.isIndeterminate = true
        row.download.isEnabled = false
        row.progress.visibility = View.VISIBLE
        downloadJob = scope.launch {
            try {
                installer.install(descriptor) { label, fraction ->
                    runOnUiThread {
                        val pct = fraction?.let { " — ${(it * 100).toInt()}%" } ?: ""
                        row.progress.text = getString(R.string.setup_downloading_label, label, pct)
                        statusLine.text = getString(R.string.setup_status_downloading_pack, descriptor.displayName)
                        if (fraction != null) {
                            downloadProgress.isIndeterminate = false
                            downloadProgress.setProgressCompat((fraction * 100).toInt(), true)
                        }
                    }
                }
                val graph = appGraph()
                graph.selectedPackId = descriptor.id
                graph.selectedLanguage = preferredLanguage(descriptor)
                languageField.setText(languageLabel(graph.selectedLanguage), false)
                statusLine.text = getString(R.string.setup_status_installed_selected, descriptor.displayName)
                Toast.makeText(this@SetupActivity, R.string.setup_toast_installed, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                statusLine.text = getString(R.string.setup_status_cancelled)
            } catch (e: Exception) {
                statusLine.text = getString(R.string.setup_status_failed, e.message)
            } finally {
                cancelButton.visibility = View.GONE
                downloadProgress.visibility = View.GONE
                row.progress.visibility = View.GONE
                refreshAll()
            }
        }
    }

    private fun refreshAll() {
        val graph = appGraph()
        val primary = ContextCompat.getColor(this, R.color.murrscribe_primary)
        val onPrimary = ContextCompat.getColor(this, R.color.murrscribe_on_primary)
        val onSurface = ContextCompat.getColor(this, R.color.murrscribe_on_surface)
        val onVariant = ContextCompat.getColor(this, R.color.murrscribe_on_surface_variant)
        val secondaryContainer =
            ContextCompat.getColor(this, R.color.murrscribe_secondary_container)
        val surfaceContainer =
            ContextCompat.getColor(this, R.color.murrscribe_surface_container)
        val outline = ContextCompat.getColor(this, R.color.murrscribe_outline)
        val density = resources.displayMetrics.density
        val selectedBase = graph.selectedLanguage.substringBefore("-")
            .substringBefore("_").lowercase(Locale.ROOT)
        var installedCount = 0

        for (row in rows) {
            val d = row.descriptor
            val installed = graph.isPackInstalled(d)
            val selected = graph.selectedPackId == d.id
            if (installed) installedCount++
            val coversLanguage = d.languages.any {
                it.substringBefore("-").substringBefore("_")
                    .equals(selectedBase, ignoreCase = true)
            }

            // Badge: selection must read at a glance.
            when {
                selected && installed -> {
                    row.badge.text = getString(R.string.setup_badge_selected)
                    row.badge.background =
                        ContextCompat.getDrawable(this, R.drawable.chip_selected)
                    row.badge.setTextColor(onPrimary)
                }
                installed -> {
                    row.badge.text = getString(R.string.setup_badge_installed)
                    row.badge.background =
                        ContextCompat.getDrawable(this, R.drawable.chip_muted)
                    row.badge.setTextColor(onSurface)
                }
                else -> {
                    row.badge.text = getString(R.string.setup_badge_not_downloaded)
                    row.badge.background =
                        ContextCompat.getDrawable(this, R.drawable.chip_muted)
                    row.badge.setTextColor(onVariant)
                }
            }

            // Selected card: primary stroke on secondary container.
            row.card.strokeWidth = ((if (selected && installed) 2 else 1) * density).toInt()
            row.card.strokeColor = if (selected && installed) primary else outline
            row.card.setCardBackgroundColor(
                if (selected && installed) secondaryContainer else surfaceContainer,
            )

            val sizeMb = d.totalSizeBytes / 1_000_000.0
            row.meta.text = buildString {
                append(
                    if (sizeMb >= 1000) "%.1f GB".format(Locale.US, sizeMb / 1000.0)
                    else "%.0f MB".format(Locale.US, sizeMb),
                )
                append(" • ")
                append(
                    when (d.engineId) {
                        "tinyasr" -> getString(R.string.setup_engine_tinyasr)
                        "sherpa-onnx" -> getString(R.string.setup_engine_sherpa)
                        else -> d.engineId
                    },
                )
                val minRam = d.minRamMb
                if (minRam != null) {
                    append(
                        if (minRam >= 1024) getString(R.string.setup_meta_needs_gb, minRam / 1024.0)
                        else getString(R.string.setup_meta_needs_mb, minRam),
                    )
                }
                if (coversLanguage) append(getString(R.string.setup_meta_covers))
            }

            // Only the buttons that make sense for this state.
            row.download.visibility = if (installed) View.GONE else View.VISIBLE
            row.use.visibility = if (installed) View.VISIBLE else View.GONE
            row.delete.visibility = if (installed) View.VISIBLE else View.GONE
            row.use.isEnabled = !selected
            row.use.text = getString(if (selected) R.string.setup_btn_selected else R.string.setup_btn_use)
            row.download.isEnabled = true
        }
        packCount.text = getString(R.string.setup_count_downloaded, installedCount, rows.size)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MurrSetup"
    }
}
