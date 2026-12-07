package com.glosso.app.audio

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper

actual fun platformAudioDevice(): AudioDevice = AndroidAudioDevice()

/**
 * The production [AudioDevice]: one Android `MediaPlayer` per clip, driven from a
 * thread of its own.
 *
 * Every MediaPlayer call is a Binder call into the media server, and for a
 * streamed clip the server reads it back through this process: setDataSource()
 * and release() can wait seconds behind a DNS lookup or a stalled connection.
 * Made from the main thread, that was the 2.5.6 ANRs (onboarding's play button
 * on slow phones and networks). So calls are queued to this clip's thread, a
 * hang there only delays this clip, and the callbacks come back on the main
 * thread, where [Player] keeps its state.
 *
 * setSource() and prepareAsync() therefore cannot report a failure by their
 * return value: a failure arrives as [onError], like a failed prepare already did.
 */
private class AndroidAudioDevice : AudioDevice {

    private val thread = HandlerThread("glosso-clip").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    /** Only touched on [thread]. */
    private lateinit var mp: MediaPlayer

    // Main-thread state. A callback the worker posted before release() must not
    // reach the Player once it has moved on to another clip.
    private var released = false
    private var playing = false
    private var prepared: () -> Unit = {}
    private var completed: () -> Unit = {}
    private var failed: () -> Unit = {}

    init {
        // Built on the worker so its listeners run there (the creating looper).
        worker.post {
            mp = MediaPlayer()
            mp.setOnPreparedListener { toMain { prepared() } }
            mp.setOnCompletionListener { toMain { playing = false; completed() } }
            mp.setOnErrorListener { _, _, _ -> toMain { playing = false; failed() }; true }
        }
    }

    private fun toMain(block: () -> Unit) {
        main.post { if (!released) block() }
    }

    /** Runs [block] on the worker; an exception there is reported as [onError]. */
    private fun call(block: () -> Unit) {
        worker.post { if (runCatching(block).isFailure) toMain { playing = false; failed() } }
    }

    override fun setSource(source: AudioSource): Boolean {
        call {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build(),
            )
            when (source) {
                is AudioSource.Url -> mp.setDataSource(source.url)
                is AudioSource.File -> mp.setDataSource(source.path)
            }
        }
        return true
    }

    override fun onPrepared(block: () -> Unit) {
        prepared = block
    }

    override fun onCompletion(block: () -> Unit) {
        completed = block
    }

    override fun onError(block: () -> Unit) {
        failed = block
    }

    override fun prepareAsync(): Boolean {
        call { mp.prepareAsync() }
        return true
    }

    override fun start() {
        playing = true
        call { mp.start() }
    }

    override fun pause() {
        playing = false
        call { mp.pause() }
    }

    override fun stop() {
        playing = false
        worker.post { runCatching { mp.stop() } }
    }

    override fun release() {
        if (released) return
        released = true
        playing = false
        worker.post {
            runCatching { mp.release() }
            thread.quitSafely()
        }
    }

    override fun setSpeed(speed: Float) {
        // Only valid once prepared; a no-op on a device without a source.
        worker.post { runCatching { mp.playbackParams = mp.playbackParams.setSpeed(speed) } }
    }

    /** What this device was last told, not a Binder call: the main thread never asks the server. */
    override val isPlaying: Boolean get() = playing
}
