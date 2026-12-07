package com.glosso.engine.phonetics

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class Wav2Vec2AudioTest {
    /** A headerless-format WAV (44 zero bytes, read as 16 kHz mono) holding a steady tone. */
    private fun tone(seconds: Int): ByteArray {
        val samples = seconds * Wav2Vec2Audio.SAMPLE_RATE
        val out = ByteArray(44 + samples * 2)
        for (i in 0 until samples) {
            val v = (sin(2 * PI * 220 * i / Wav2Vec2Audio.SAMPLE_RATE) * 10_000).toInt()
            out[44 + 2 * i] = v.toByte()
            out[45 + 2 * i] = (v shr 8).toByte()
        }
        return out
    }

    @Test
    fun `a normal take is prepared`() {
        assertNotNull(Wav2Vec2Audio.prepare(tone(5)))
    }

    @Test
    fun `a take longer than the cap is refused before the model`() {
        assertNull(Wav2Vec2Audio.prepare(tone(31)))
    }
}
