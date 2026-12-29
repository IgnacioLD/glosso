package com.glosso.engine.phonetics

import kotlin.test.Test
import kotlin.test.assertEquals

class AccentSymbolsTest {

    @Test
    fun `a British learner reads the sounds as a British textbook writes them`() {
        assertEquals("ɒ, ɑː", AccentSymbols.shown("ɑ", "en-GB"))
        assertEquals("əʊ", AccentSymbols.shown("oʊ", "en-GB"))
        assertEquals("r", AccentSymbols.shown("ɹ", "en-GB"))
        assertEquals("θ", AccentSymbols.shown("θ", "en-GB"))
    }

    @Test
    fun `Russian model symbols never replace the rounded front vowel in other courses`() {
        assertEquals("mˈɨ bˈɨlʲɪ", AccentSymbols.shown("mˈy bˈyɭʲɪ", "ru-RU"))
        assertEquals("tɕ ʂ ʐ ɕː ɫ zʲ", AccentSymbols.shown("tʃʲ ʃ ʒ ɕ ɭ ʑ", "ru-RU"))
        assertEquals("tɕ ɕː", AccentSymbols.shown("tɕ ɕː", "ru-RU"))
        assertEquals("y", AccentSymbols.shown("y", "fr-FR"))
        assertEquals("yː", AccentSymbols.shown("yː", "de-DE"))
        assertEquals("r", AccentSymbols.shown("r", "es-ES"))
    }

    @Test
    fun `other accents keep the dictionary symbol`() {
        assertEquals("ɑ", AccentSymbols.shown("ɑ", "en-US"))
        assertEquals("ɹ", AccentSymbols.shown("ɹ", "ru-RU"))
    }
}
