package com.murrscribe.core

/**
 * Pure logic for the user's spoken-language selection: an ordered set of
 * checked languages (first = primary), e.g. `["en", "ru"]`.
 *
 * The set is a whitelist: dictation engines may only ever use languages
 * inside it. In particular, multi-pass engines (Telegram tinyasr
 * auto-switch) receive exactly `intersect(selected, packLanguages)` —
 * never the whole pack list — so an unchecked language (Ukrainian for an
 * en+ru user) cannot win the engine's surest-match contest.
 *
 * An empty selection means "no restriction" (legacy/auto behaviour);
 * the app UI always keeps at least one language checked, so emptiness
 * only occurs for pre-multi-select data handled by callers' fallbacks.
 */
object LanguageSelection {

    /** Normalized base code ("en-US" -> "en"); null for blank/"auto". */
    fun base(code: String?): String? {
        if (code.isNullOrBlank()) return null
        val normalized = code.trim()
            .substringBefore("-").substringBefore("_").lowercase()
        return normalized.takeIf { it.isNotEmpty() && it != "auto" }
    }

    /** Stored comma-joined form ("en,ru") -> ordered distinct bases. */
    fun parse(stored: String?): List<String> =
        stored?.split(",")?.mapNotNull { base(it) }?.distinct().orEmpty()

    /** Ordered selection -> stored comma-joined form. */
    fun serialize(selected: List<String>): String =
        selected.mapNotNull { base(it) }.distinct().joinToString(",")

    /** First checked language, or [fallback] when the selection is empty. */
    fun primary(selected: List<String>, fallback: String = "en"): String =
        selected.mapNotNull { base(it) }.firstOrNull() ?: fallback

    /**
     * True when [code] may be used under [selected]. An empty selection
     * restricts nothing; a blank/"auto" code is never explicitly allowed.
     */
    fun isAllowed(code: String?, selected: List<String>): Boolean {
        if (selected.isEmpty()) return true
        val wanted = base(code) ?: return false
        return selected.any { base(it) == wanted }
    }

    /**
     * Checked languages the pack covers, in selection order. This is the
     * exact list handed to multi-pass engines: checked ∩ pack, nothing else.
     */
    fun intersect(selected: List<String>, available: List<String>): List<String> {
        val availBases = available.mapNotNull { base(it) }.toSet()
        return selected.mapNotNull { base(it) }.distinct().filter { it in availBases }
    }

    /**
     * The single language for single-language engines (Sherpa/Whisper/…):
     * the hint when it is allowed *and* covered, else the first checked
     * language the pack covers, else the pack's first language, else "en".
     * A pack advertising "auto" covers any allowed hint.
     */
    fun resolveSingle(
        hint: String?,
        selected: List<String>,
        available: List<String>,
    ): String {
        val availBases = available.mapNotNull { base(it) }
        val hasAuto = available.any { it.equals("auto", ignoreCase = true) }
        val hintBase = base(hint)
        if (hintBase != null && isAllowed(hintBase, selected) &&
            (hintBase in availBases || hasAuto)
        ) {
            return hintBase
        }
        intersect(selected, available).firstOrNull()?.let { return it }
        return availBases.firstOrNull() ?: "en"
    }
}
