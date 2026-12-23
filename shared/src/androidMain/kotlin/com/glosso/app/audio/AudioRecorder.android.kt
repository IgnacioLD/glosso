package com.glosso.app.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

actual fun platformRecorder(): AudioRecorder = AndroidRecorder()

/**
 * Records mono 16 kHz PCM, the only format the recognizer accepts, and hands back
 * a complete WAV (header included) ready to base64 into a score request.
 */
class AndroidRecorder : AudioRecorder {

    private companion object {
        const val SAMPLE_RATE = Wav.SAMPLE_RATE
        const val CLOSE_LIMIT_MS = 1_000L
    }

    /** One recording. Its own thread closes the microphone, so no caller waits for the audio service. */
    private inner class Take(private val record: AudioRecord, private val bufferSize: Int) {
        private val pcm = ByteArrayOutputStream()

        @Volatile
        var running = true

        private val worker = thread {
            val buffer = ByteArray(bufferSize)
            while (running) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    pcm.write(buffer, 0, read)
                    if (running) amplitude = Wav.peak(buffer, read)
                }
            }
            runCatching { record.stop() }
            record.release()
        }

        /** Blocks until the last buffer is in, at most [CLOSE_LIMIT_MS]. */
        fun finish(): ByteArray {
            worker.join(CLOSE_LIMIT_MS)
            // A read the audio service never answers would keep the microphone open: this ends it.
            if (worker.isAlive) runCatching { record.stop() }
            return pcm.toByteArray()
        }
    }

    private var take: Take? = null

    /** Peak level of the latest buffer, 0..1, for the live waveform. */
    @Volatile
    override var amplitude: Float = 0f
        private set

    @SuppressLint("MissingPermission")
    override fun start() {
        if (take != null) return
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val bufferSize = maxOf(minBuffer, SAMPLE_RATE)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            error("Microphone unavailable")
        }
        runCatching { recorder.startRecording() }.onFailure {
            recorder.release()
            throw it
        }
        take = Take(recorder, bufferSize)
    }

    /** Stops and returns a complete 16 kHz mono WAV file. */
    override suspend fun stop(): ByteArray {
        val ended = end()
        return Wav.pcm16Mono(withContext(Dispatchers.IO) { ended?.finish() ?: ByteArray(0) })
    }

    override fun cancel() {
        end()?.let { thread { it.finish() } }
    }

    private fun end(): Take? = take.also {
        it?.running = false
        take = null
        amplitude = 0f
    }
}
