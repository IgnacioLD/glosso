package com.glosso.app

import com.glosso.app.audio.AndroidRecorder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Play reported ANRs in `AndroidRecorder.stop` (2.5.12): it waited for the audio
 * service on the main thread. Here the service does not answer until the test says so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidRecorderTest {

    private val reading = CountDownLatch(1)
    private val answer = CountDownLatch(1)

    @Before
    fun slowMicrophone() {
        ShadowAudioRecord.setSourceProvider {
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int {
                    reading.countDown()
                    answer.await(5, TimeUnit.SECONDS)
                    return sizeInBytes
                }
            }
        }
    }

    @After
    fun restore() {
        answer.countDown()
        ShadowAudioRecord.clearSource()
    }

    @Test
    fun `stop leaves the calling thread free and still returns the last buffer`() = runBlocking {
        val recorder = AndroidRecorder()
        recorder.start()
        assertTrue(reading.await(5, TimeUnit.SECONDS))

        val wav = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { recorder.stop() }

        assertFalse("stop() must suspend, not wait, while the microphone closes", wav.isCompleted)
        answer.countDown()
        assertTrue("the buffer being read is part of the take", wav.await().size > WAV_HEADER)
    }

    @Test
    fun `cancel returns at once and the microphone can be opened again`() {
        val recorder = AndroidRecorder()
        recorder.start()
        assertTrue(reading.await(5, TimeUnit.SECONDS))

        val started = System.nanoTime()
        recorder.cancel()
        assertTrue("cancel() must not wait", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 500)

        recorder.start()
        recorder.cancel()
    }

    private companion object {
        const val WAV_HEADER = 44
    }
}
