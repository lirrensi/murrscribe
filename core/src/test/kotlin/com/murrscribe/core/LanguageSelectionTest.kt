package com.murrscribe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageSelectionTest {

    // --- the owner's bug: en+ru user, Ukrainian must never be offered ---

    @Test
    fun intersectExcludesUncheckedPackLanguages() {
        assertEquals(
            listOf("en", "ru"),
            LanguageSelection.intersect(listOf("en", "ru"), listOf("en", "ru", "uk")),
        )
    }

    @Test
    fun uncheckedLanguageIsNotAllowed() {
        val selected = listOf("en", "ru")
        assertFalse(LanguageSelection.isAllowed("uk", selected))
        assertFalse(LanguageSelection.isAllowed("uk-UA", selected))
        assertTrue(LanguageSelection.isAllowed("ru", selected))
        assertTrue(LanguageSelection.isAllowed("en-US", selected))
    }

    @Test
    fun disallowedHintFallsBackToCheckedLanguage() {
        // SLID/engine says "uk", user checked en+ru: single-language
        // engines must get a checked language, never uk.
        assertEquals(
            "en",
            LanguageSelection.resolveSingle("uk", listOf("en", "ru"), listOf("en", "ru", "uk")),
        )
        assertEquals(
            "ru",
            LanguageSelection.resolveSingle("uk", listOf("ru", "en"), listOf("en", "ru", "uk")),
        )
    }

    // --- selection parsing / legacy migration ---

    @Test
    fun parseLegacySingleValue() {
        assertEquals(listOf("ru"), LanguageSelection.parse("ru"))
        assertEquals("ru", LanguageSelection.primary(LanguageSelection.parse("ru")))
    }

    @Test
    fun parseNormalizesRegionsDedupsAndDropsAuto() {
        assertEquals(
            listOf("en", "ru"),
            LanguageSelection.parse("en-US, ru,EN,auto,"),
        )
        assertEquals(emptyList<String>(), LanguageSelection.parse(null))
        assertEquals(emptyList<String>(), LanguageSelection.parse("auto"))
        assertEquals(emptyList<String>(), LanguageSelection.parse(""))
    }

    @Test
    fun serializeRoundTrips() {
        assertEquals("en,ru", LanguageSelection.serialize(listOf("en", "ru")))
        assertEquals(
            listOf("en", "ru"),
            LanguageSelection.parse(LanguageSelection.serialize(listOf("en", "ru"))),
        )
    }

    // --- empty selection = unrestricted (legacy behaviour) ---

    @Test
    fun emptySelectionRestrictsNothing() {
        assertTrue(LanguageSelection.isAllowed("uk", emptyList()))
        assertTrue(LanguageSelection.isAllowed(null, emptyList()))
        assertEquals(
            listOf<String>(),
            LanguageSelection.intersect(emptyList(), listOf("en", "ru", "uk")),
        )
        assertEquals(
            "uk",
            LanguageSelection.resolveSingle("uk", emptyList(), listOf("en", "ru", "uk")),
        )
    }

    // --- resolveSingle fallbacks ---

    @Test
    fun allowedCoveredHintWins() {
        assertEquals(
            "ru",
            LanguageSelection.resolveSingle("ru", listOf("en", "ru"), listOf("en", "ru", "uk")),
        )
    }

    @Test
    fun noCheckedLanguageCoveredFallsToFirstPackLanguage() {
        assertEquals(
            "en",
            LanguageSelection.resolveSingle(null, listOf("de"), listOf("en", "ru", "uk")),
        )
        assertEquals(
            "en",
            LanguageSelection.resolveSingle(null, listOf("de"), listOf("auto")),
        )
    }

    @Test
    fun autoPackAcceptsAllowedHint() {
        assertEquals(
            "en",
            LanguageSelection.resolveSingle("en", listOf("en", "ru"), listOf("auto")),
        )
    }

    @Test
    fun primaryFallsBackToEnglish() {
        assertEquals("en", LanguageSelection.primary(emptyList()))
        assertEquals("ru", LanguageSelection.primary(listOf("ru", "en")))
    }
}
