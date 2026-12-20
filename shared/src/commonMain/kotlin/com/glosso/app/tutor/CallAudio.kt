package com.glosso.app.tutor

import com.glosso.app.platform.PlatformContext
import io.ktor.client.HttpClient

/** PCM 16-bit little-endian mono at this rate, both ways. */
const val SAMPLE_RATE = 16_000

/** 50 ms of audio per message. */
const val CHUNK_BYTES = SAMPLE_RATE / 20 * 2

/**
 * A call's audio: the microphone with echo cancellation, streamed out in chunks,
 * and the tutor's voice streamed in. `clear` drops what is queued (the learner
 * interrupted). On the loudspeaker, or on a headset when one is connected.
 */
interface CallAudio {
    fun start(onChunk: (ByteArray) -> Unit)
    fun play(pcm: ByteArray)
    fun clear()
    fun stop()
}

/** Whether this platform can hold a tutor call; where it cannot (the web) the call is not offered. */
expect val tutorCallsSupported: Boolean

/** This platform's call audio; only where [tutorCallsSupported]. */
expect fun callAudio(context: PlatformContext): CallAudio

/** An HTTP client that speaks WebSockets; only where [tutorCallsSupported]. */
expect fun callSocketClient(): HttpClient

/** Keeps the screen on while in the composition: a call goes on without a touch for minutes. */
@androidx.compose.runtime.Composable
expect fun KeepScreenOn()
