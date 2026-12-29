package com.murrscribe.textrules

import com.murrscribe.core.Transcript
import com.murrscribe.core.TextPostProcessor

/**
 * Personal dictionary: spoken phrase -> written form. Matching is
 * case-insensitive, whole-phrase, longest entry first (so multi-word names
 * win over their parts). Language-neutral by design: entries apply to
 * whatever language pack the user runs.
 */
class PersonalDictionary(entries: Map<String, String> = emptyMap()) {
    private val entries: List<Pair<Regex, String>> =
        entries.entries
            .sortedByDescending { it.key.length }
            .map { (spoken, written) ->
                Regex(
                    pattern = "\\b" + Regex.escape(spoken.trim()) + "\\b",
                    options = setOf(RegexOption.IGNORE_CASE),
                ) to written
            }

    fun apply(text: String): String =
        entries.fold(text) { acc, (regex, written) -> regex.replace(acc, written) }
}

/**
 * English hesitation cleanup ("um", "uh", "erm" as standalone words).
 * Language-specific rules live behind [language] gates: callers pass the
 * utterance language so English rules are never sprayed onto other
 * languages (owner correction, wishlist §6). Unknown/no language = no-op
 * for now; per-language packs slot in here later.
 */
object HesitationRemover {
    private val englishFillers = Regex("\\b(um|uh|erm|uhm)\\b", RegexOption.IGNORE_CASE)

    fun apply(text: String, language: String?): String {
        if (language == null || !language.startsWith("en")) return text
        return englishFillers.replace(text, "")
            .replace(Regex("\\s+([.,!?;])"), "$1")
            .replace(Regex("([,.;:!?])\\1+"), "$1")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }
}

/**
 * v1 Kotlin text post-processor: dictionary replacements, then
 * language-gated hesitation removal. Deterministic, offline, no model.
 * More rules (scratch-that, emails, dates, lists, …) join this pipeline as
 * separately tested, language-scoped steps — see docs/EXPANSION_WISHLIST.md.
 */
class KotlinTextPostProcessor(
    private val dictionary: PersonalDictionary = PersonalDictionary(),
) : TextPostProcessor {
    override val id: String = "kotlin-rules-v1"

    override suspend fun process(transcript: Transcript, language: String?): Transcript {
        val cleaned = HesitationRemover.apply(dictionary.apply(transcript.text), language)
        return transcript.copy(text = cleaned)
    }
}
