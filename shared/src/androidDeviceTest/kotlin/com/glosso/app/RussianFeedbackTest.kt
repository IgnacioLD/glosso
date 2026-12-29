package com.glosso.app

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import com.glosso.app.designsystem.GlossoTheme
import com.glosso.engine.model.*
import org.junit.Rule
import org.junit.Test

class RussianFeedbackTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun russianFeedbackFromOlderServer() {
        val previous = LanguagePreferences.current
        try {
            LanguagePreferences.set("ru")
            VoicePreferences.onLanguageChanged(LanguagePacks.RUSSIAN)
            val feedback = PronunciationFeedback(
                score = 55,
                words = listOf(WordFeedbackModel("Мы", 50), WordFeedbackModel("были", 60)),
                alignment = listOf(
                    PhonemeMatchModel("ɭ", "ɭ", MatchStatusModel.PERFECT),
                    PhonemeMatchModel("ʲ", "-", MatchStatusModel.MISSED),
                ),
                errors = listOf(
                    PhonemeErrorModel("y", kind = PhonemeErrorKindModel.DELETION, ruleId = "ru.deletion", wordIndex = 0),
                    PhonemeErrorModel("ʲ", kind = PhonemeErrorKindModel.DELETION, ruleId = "ru.soft.hard",
                        examples = listOf("мать", "мат"), wordIndex = 1),
                ),
            )
            rule.setContent {
                GlossoTheme(darkTheme = true) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { ResultCard(feedback, onPracticeError = {}) }
                }
            }

            rule.onNodeWithText("мать").assertDoesNotExist()
            rule.onNodeWithText("/y/", substring = true).assertDoesNotExist()
            rule.onNodeWithText("/ʲ/", substring = true).assertDoesNotExist()
            rule.onAllNodesWithText("/ɨ/", substring = true).assertCountEquals(3)
            rule.onAllNodesWithText("/lʲ/", substring = true).assertCountEquals(3)
        } finally {
            LanguagePreferences.set(previous.code)
            VoicePreferences.onLanguageChanged(previous)
        }
    }
}
