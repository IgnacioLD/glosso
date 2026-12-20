package com.glosso.app.tutor

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.glosso.app.platform.PlatformContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

actual val tutorCallsSupported: Boolean = true

actual fun callAudio(context: PlatformContext): CallAudio = AndroidCallAudio(context.applicationContext)

// The Android engine has no WebSockets; OkHttp has.
private val socketClient by lazy { HttpClient(OkHttp) { install(WebSockets) } }

actual fun callSocketClient(): HttpClient = socketClient

/**
 * Ported from Glossaria (CallAudio.android.kt), without the earpiece: a
 * VOICE_COMMUNICATION capture (the platform's echo canceller and noise suppressor
 * on top) and a streaming AudioTrack, both at SAMPLE_RATE. The phone is in
 * communication mode for the call (what makes the echo canceller and the call
 * volume apply), on the loudspeaker unless a headset is connected, also mid-call.
 * The caller holds RECORD_AUDIO.
 */
private class AndroidCallAudio(context: Context) : CallAudio {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val previousMode = manager.mode.also { manager.mode = AudioManager.MODE_IN_COMMUNICATION }
    private val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
        )
        .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4, 32768))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val lock = Any()

    @Volatile
    private var running = true
    private var recorder: AudioRecord? = null
    private var effects: List<AudioEffect> = emptyList()
    private var headset = false

    private val player = Thread({
        track.play()
        while (running) {
            val pcm = try { queue.poll(100, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null } ?: continue
            synchronized(lock) { if (running) track.write(pcm, 0, pcm.size) }
        }
    }, "tutor-playback").apply { start() }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = route()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = route()
    }

    init {
        route(force = true)
        manager.registerAudioDeviceCallback(devices, Handler(Looper.getMainLooper()))
    }

    /** A headset connecting takes the call; the last one going puts it back on the loudspeaker. */
    private fun route(force: Boolean = false) {
        val device = headsetDevice()
        if (!running || (!force && (device != null) == headset)) return
        headset = device != null
        if (Build.VERSION.SDK_INT >= 31) {
            (device ?: manager.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER })
                ?.let(manager::setCommunicationDevice)
        } else @Suppress("DEPRECATION") {
            manager.isSpeakerphoneOn = device == null
            val sco = device?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            if (sco) manager.startBluetoothSco() else manager.stopBluetoothSco()
            manager.isBluetoothScoOn = sco
        }
    }

    @SuppressLint("InlinedApi") // TYPE_BLE_HEADSET is only reported on API 31+, where it exists
    private fun headsetDevice(): AudioDeviceInfo? {
        val candidates = if (Build.VERSION.SDK_INT >= 31) manager.availableCommunicationDevices
        else manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        return candidates.firstOrNull { it.type in HEADSETS }
    }

    @SuppressLint("MissingPermission") // the call screen asks for RECORD_AUDIO before a call starts
    override fun start(onChunk: (ByteArray) -> Unit) {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, CHUNK_BYTES * 4),
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) { "microphone" }
        effects = listOfNotNull(
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true } else null,
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true } else null,
        )
        recorder = record
        record.startRecording()
        Thread({
            val chunk = ByteArray(CHUNK_BYTES)
            while (running && record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                var read = 0
                while (read < chunk.size && running) {
                    val n = record.read(chunk, read, chunk.size - read)
                    if (n <= 0) break
                    read += n
                }
                if (read == chunk.size) onChunk(chunk.copyOf())
            }
        }, "tutor-capture").start()
    }

    override fun play(pcm: ByteArray) {
        if (running) queue.offer(pcm)
    }

    override fun clear() {
        queue.clear()
        synchronized(lock) {
            track.pause()
            track.flush()
            track.play()
        }
    }

    override fun stop() {
        if (!running) return
        running = false
        queue.clear()
        player.interrupt()
        recorder?.run {
            runCatching { stop() }
            release()
        }
        effects.forEach { it.release() }
        manager.unregisterAudioDeviceCallback(devices)
        if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice() else @Suppress("DEPRECATION") {
            manager.isSpeakerphoneOn = false
            manager.stopBluetoothSco()
            manager.isBluetoothScoOn = false
        }
        manager.mode = previousMode
        synchronized(lock) {
            runCatching { track.stop() }
            track.release()
        }
    }
}

@SuppressLint("InlinedApi")
private val HEADSETS = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
)

@androidx.compose.runtime.Composable
actual fun KeepScreenOn() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}
