package com.murrscribe.textrules

import org.junit.Assert.assertEquals
import org.junit.Test

class PersonalDictionaryTest {
    @Test
    fun longestPhraseWinsCaseInsensitively() {
        val dict = PersonalDictionary(mapOf("hum" to "Hum", "hum type" to "HumType"))
        // "hum type" must win over "hum"; case differences must not matter.
        assertEquals("i use HumType daily", dict.apply("i use HUM TYPE daily"))
    }

    @Test
    fun wholePhraseOnly() {
        val dict = PersonalDictionary(mapOf("ack me" to "Acme"))
        assertEquals("back me up", dict.apply("back me up"))
        assertEquals("Acme corp", dict.apply("ack me corp"))
    }
}

class HesitationRemoverTest {
    @Test
    fun removesEnglishFillers() {
        assertEquals(
            "hello, this is a test.",
            HesitationRemover.apply("hello, um, this is uh a test.", "en"),
        )
    }

    @Test
    fun leavesOtherLanguagesAlone() {
        val ru = "Привет, ээ, это тест"
        assertEquals(ru, HesitationRemover.apply(ru, "ru"))
        assertEquals(ru, HesitationRemover.apply(ru, null))
    }
}
