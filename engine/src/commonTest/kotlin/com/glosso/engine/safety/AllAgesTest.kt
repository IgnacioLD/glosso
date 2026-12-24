package com.glosso.engine.safety

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AllAgesTest {
    @Test
    fun ordinaryLinesPassEvenWhenTheyLookAlike() {
        listOf(
            "Hi! I'm Alex. What do you do?",
            "The heroine of the film is fickle, and the shiitake soup was delicious.",
            "En lugar de 'I working', lo correcto es 'I am working'.",
            "C'est une bonne réputation, et il discute avec son oncle.",
            "Не психуй, всё хорошо. Как тебя зовут?",
            "हाय! आपका नाम क्या है?",
            "ما اسمك؟",
            "",
        ).forEach { assertTrue(fitForAllAges(it), it) }
    }

    @Test
    fun whatNoLearnerShouldReadIsCaughtInAnyCaseAndPunctuation() {
        listOf("What the FUCK!", "you're a bitch.", "¡Mierda!", "Du Arschloch", "Иди на хуй", "Just kill\nyourself.", "तुम चूतिया हो", "يا شرموطة").forEach {
            assertFalse(fitForAllAges(it), it)
        }
    }
}
