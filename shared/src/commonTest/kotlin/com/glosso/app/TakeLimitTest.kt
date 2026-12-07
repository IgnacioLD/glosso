package com.glosso.app

import com.glosso.app.audio.Wav
import com.glosso.engine.phonetics.SpeechGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TakeLimitTest {
    @Test
    fun countdownShowsOnlyInTheLastFiveSeconds() {
        assertNull(takeSecondsLeft(0))
        assertNull(takeSecondsLeft(TAKE_LIMIT_MS - TAKE_COUNTDOWN_MS - 1))
        assertEquals(5, takeSecondsLeft(TAKE_LIMIT_MS - TAKE_COUNTDOWN_MS))
        assertEquals(1, takeSecondsLeft(TAKE_LIMIT_MS - 1))
        assertEquals(0, takeSecondsLeft(TAKE_LIMIT_MS + 300))
    }

    @Test
    fun theLimitStaysUnderTheScorersThirtySeconds() {
        assertTrue(TAKE_LIMIT_MS * Wav.SAMPLE_RATE / 1000 < SpeechGate.MAX_SAMPLES)
    }

    @Test
    fun onlyATakeNearTheLimitReadsAsTooLong() {
        fun take(ms: Long) = Wav.pcm16Mono(ByteArray((ms * Wav.SAMPLE_RATE * 2 / 1000).toInt()))
        assertFalse(isLongTake(take(3_000)))
        assertFalse(isLongTake(take(TAKE_LIMIT_MS - 1_500)))
        assertTrue(isLongTake(take(TAKE_LIMIT_MS)))
        assertTrue(isLongTake(take(60_000)))
    }
}
