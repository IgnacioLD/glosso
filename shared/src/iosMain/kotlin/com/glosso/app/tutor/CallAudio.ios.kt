package com.glosso.app.tutor

import com.glosso.app.platform.PlatformContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.pointed
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioConverter
import platform.AVFAudio.AVAudioConverterInputStatus_HaveData
import platform.AVFAudio.AVAudioConverterInputStatus_NoDataNow
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPCMFormatFloat32
import platform.AVFAudio.AVAudioPCMFormatInt16
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetooth
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionModeVoiceChat
import platform.AVFAudio.AVAudioSessionPortBluetoothA2DP
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortBluetoothLE
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionPortHeadphones
import platform.AVFAudio.AVAudioSessionPortHeadsetMic
import platform.AVFAudio.AVAudioSessionPortOverrideNone
import platform.AVFAudio.AVAudioSessionPortOverrideSpeaker
import platform.AVFAudio.AVAudioSessionPortUSBAudio
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.availableInputs
import platform.AVFAudio.currentRoute
import platform.AVFAudio.setActive
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue

actual val tutorCallsSupported: Boolean = true

actual fun callAudio(context: PlatformContext): CallAudio = IosCallAudio()

private val socketClient by lazy { HttpClient(Darwin) { install(WebSockets) } }

actual fun callSocketClient(): HttpClient = socketClient

/**
 * Ported from Glossaria (CallAudio.ios.kt), without the earpiece: one
 * AVAudioEngine for the call, the input node with Apple's voice processing (echo
 * cancellation), converted to SAMPLE_RATE Int16, and a player node the tutor's
 * PCM is scheduled on as it arrives. On the loudspeaker unless a headset is
 * connected, also mid-call.
 * TODO(ios): check on a device: route changes, interruptions (a phone call).
 */
@OptIn(ExperimentalForeignApi::class)
private class IosCallAudio : CallAudio {
    private val engine = AVAudioEngine()
    private val player = AVAudioPlayerNode()
    private val voice = AVAudioFormat(commonFormat = AVAudioPCMFormatFloat32, sampleRate = SAMPLE_RATE.toDouble(), channels = 1u, interleaved = false)
    private val wire = AVAudioFormat(commonFormat = AVAudioPCMFormatInt16, sampleRate = SAMPLE_RATE.toDouble(), channels = 1u, interleaved = true)
    private var pending = ByteArray(0)
    private var prepared = false
    private var stopped = false
    private var routes: Any? = null

    /** Headsets show up as inputs even while the loudspeaker override hides them from the outputs. */
    private fun headsetNow(): Boolean {
        val session = AVAudioSession.sharedInstance()
        val ports = session.currentRoute.outputs.map { (it as AVAudioSessionPortDescription).portType } +
            session.availableInputs.orEmpty().map { (it as AVAudioSessionPortDescription).portType }
        return ports.any { it in HEADSET_PORTS }
    }

    /** VoiceChat defaults to the earpiece; the loudspeaker is an override, off while a headset is there. */
    private fun route() {
        AVAudioSession.sharedInstance().overrideOutputAudioPort(
            if (headsetNow()) AVAudioSessionPortOverrideNone else AVAudioSessionPortOverrideSpeaker,
            error = null,
        )
    }

    private fun prepare() {
        if (prepared) return
        prepared = true
        val session = AVAudioSession.sharedInstance()
        session.setCategory(
            AVAudioSessionCategoryPlayAndRecord,
            mode = AVAudioSessionModeVoiceChat,
            options = AVAudioSessionCategoryOptionAllowBluetooth,
            error = null,
        )
        session.setActive(true, error = null)
        route()
        routes = NSNotificationCenter.defaultCenter.addObserverForName(AVAudioSessionRouteChangeNotification, null, NSOperationQueue.mainQueue) { _ ->
            if (!stopped) route()
        }
        // Before the engine starts, or it has no effect.
        engine.inputNode.setVoiceProcessingEnabled(true, error = null)
        engine.attachNode(player)
        engine.connect(player, to = engine.mainMixerNode, format = voice)
        engine.prepare()
        check(engine.startAndReturnError(null)) { "audio" }
        player.play()
    }

    override fun start(onChunk: (ByteArray) -> Unit) {
        prepare()
        val input = engine.inputNode
        val inputFormat = input.outputFormatForBus(0u)
        val converter = AVAudioConverter(fromFormat = inputFormat, toFormat = wire)
        input.installTapOnBus(0u, bufferSize = 4096u, format = inputFormat) { buffer, _ ->
            if (buffer != null) chunks(convert(converter, buffer), onChunk)
        }
    }

    /** Re-cuts the converter's output into CHUNK_BYTES messages, as the server expects. */
    private fun chunks(bytes: ByteArray, onChunk: (ByteArray) -> Unit) {
        var all = pending + bytes
        while (all.size >= CHUNK_BYTES) {
            onChunk(all.copyOfRange(0, CHUNK_BYTES))
            all = all.copyOfRange(CHUNK_BYTES, all.size)
        }
        pending = all
    }

    private fun convert(converter: AVAudioConverter, buffer: AVAudioPCMBuffer): ByteArray {
        val capacity = (buffer.frameLength.toDouble() * SAMPLE_RATE / buffer.format.sampleRate).toUInt() + 1u
        val out = AVAudioPCMBuffer(pCMFormat = wire, frameCapacity = capacity)
        var given = false
        converter.convertToBuffer(out, error = null) { _, status ->
            if (given) {
                status?.pointed?.value = AVAudioConverterInputStatus_NoDataNow
                null
            } else {
                given = true
                status?.pointed?.value = AVAudioConverterInputStatus_HaveData
                buffer
            }
        }
        val channel = out.int16ChannelData?.get(0) ?: return ByteArray(0)
        return channel.readBytes(out.frameLength.toInt() * 2)
    }

    override fun play(pcm: ByteArray) {
        if (stopped) return
        prepare()
        val frames = pcm.size / 2
        if (frames == 0) return
        val buffer = AVAudioPCMBuffer(pCMFormat = voice, frameCapacity = frames.toUInt())
        buffer.frameLength = frames.toUInt()
        val samples = buffer.floatChannelData?.get(0) ?: return
        for (i in 0 until frames) {
            val sample = (pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)
            samples[i] = sample / 32768f
        }
        player.scheduleBuffer(buffer, completionHandler = null)
        if (!player.playing) player.play()
    }

    override fun clear() {
        if (!prepared || stopped) return
        player.stop()
        player.play()
    }

    override fun stop() {
        if (!prepared || stopped) return
        stopped = true
        routes?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        engine.inputNode.removeTapOnBus(0u)
        player.stop()
        engine.stop()
        AVAudioSession.sharedInstance().setActive(false, error = null)
    }
}

private val HEADSET_PORTS = setOf(
    AVAudioSessionPortBluetoothHFP, AVAudioSessionPortBluetoothA2DP, AVAudioSessionPortBluetoothLE,
    AVAudioSessionPortHeadphones, AVAudioSessionPortHeadsetMic, AVAudioSessionPortUSBAudio,
)

@androidx.compose.runtime.Composable
actual fun KeepScreenOn() {
    androidx.compose.runtime.DisposableEffect(Unit) {
        platform.UIKit.UIApplication.sharedApplication.idleTimerDisabled = true
        onDispose { platform.UIKit.UIApplication.sharedApplication.idleTimerDisabled = false }
    }
}
