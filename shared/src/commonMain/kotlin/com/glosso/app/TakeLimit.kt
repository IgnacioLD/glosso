package com.glosso.app

import com.glosso.app.audio.Wav
import com.glosso.engine.phonetics.SpeechGate

/**
 * How long one take may run. The scorer refuses a take longer than
 * [SpeechGate.MAX_SAMPLES] (long takes ran the server out of memory), so the app
 * stops the microphone half a second before that.
 */
internal const val TAKE_LIMIT_MS = SpeechGate.MAX_SAMPLES * 1000L / Wav.SAMPLE_RATE - 500

/** The countdown starts this long before the limit. */
internal const val TAKE_COUNTDOWN_MS = 5_000L

/** Whole seconds left to show while recording, or null before the countdown starts. */
internal fun takeSecondsLeft(elapsedMs: Long): Int? {
    val left = TAKE_LIMIT_MS - elapsedMs
    if (left > TAKE_COUNTDOWN_MS) return null
    return ((left + 999) / 1000).toInt().coerceAtLeast(0)
}

/**
 * Whether a take that could not be scored was cut by the limit, so the learner
 * hears "too long" instead of "too quiet". Read from the take's length, so it also
 * covers a take a recorder returns longer than asked.
 */
internal fun isLongTake(wav: ByteArray): Boolean =
    (wav.size - 44).coerceAtLeast(0) * 1000L / (Wav.SAMPLE_RATE * 2) >= TAKE_LIMIT_MS - 1_000
