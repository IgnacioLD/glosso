package com.glosso.app.tutor

import com.glosso.app.api.TutorSession
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.http.URLBuilder
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * One placement call on Cartesia, ported from Glossaria's TutorCall: asks the
 * server for a session, speaks the call protocol over a WebSocket, hands-free
 * (the platform's echo canceller keeps the tutor out of the microphone), and
 * hangs up at the server's hard limit. The tutor's `tutor_report` carries its
 * verdict on the level.
 */
internal class CloudPlacementCall(
    private val level: String,
    private val session: suspend () -> TutorSession,
    private val audioFactory: () -> CallAudio,
    private val socket: HttpClient,
    private val scope: CoroutineScope,
) : PlacementCall {
    private val _state = MutableStateFlow(CallState())
    override val state: StateFlow<CallState> = _state

    private val toServer = Channel<String>(Channel.UNLIMITED)
    @kotlin.concurrent.Volatile
    private var audio: CallAudio? = null
    private var job: Job? = null

    /** When the tutor's voice received so far has finished playing (it arrives faster than it plays). */
    private var playedUntil = TimeSource.Monotonic.markNow()

    init {
        job = scope.launch {
            val opened = try {
                session()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch finish(failed = true)
            }
            val url = URLBuilder(opened.url).apply {
                parameters.append("cartesia_version", opened.cartesiaVersion)
                parameters.append("access_token", opened.token)
            }.buildString()
            try {
                socket.webSocket(url) {
                    send(Frame.Text(SESSION_CREATE))
                    val writer = launch { for (message in toServer) send(Frame.Text(message)) }
                    for (frame in incoming) {
                        if (frame is Frame.Text) handle(parseEvent(frame.readText()), opened.maxSeconds)
                    }
                    writer.cancel()
                }
                // A normal close: the tutor ended the call after its goodbye.
                finish(failed = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                finish(failed = _state.value.tutorLevel == null)
            }
        }
        // Also when the screen's scope ends mid-call: the microphone never stays open.
        job?.invokeOnCompletion { stopAudio() }
    }

    private fun stopAudio() {
        audio?.stop()
        audio = null
    }

    private fun handle(event: ServerEvent, maxSeconds: Int) {
        when (event) {
            ServerEvent.Ready -> {
                _state.update { it.copy(stage = CallStage.Live, secondsLeft = maxSeconds) }
                scope.launch {
                    for (left in maxSeconds - 1 downTo 0) {
                        delay(1_000)
                        if (_state.value.stage == CallStage.Ended) return@launch
                        _state.update { it.copy(secondsLeft = left) }
                    }
                    finish(failed = false)
                }
                audio = audioFactory().also { it.start { pcm -> toServer.trySend(audioInput(pcm)) } }
            }
            is ServerEvent.Audio -> {
                audio?.play(event.pcm)
                val now = TimeSource.Monotonic.markNow()
                playedUntil = maxOf(playedUntil, now) + (event.pcm.size / 2 * 1000L / SAMPLE_RATE).milliseconds
            }
            ServerEvent.ClearAudio -> {
                audio?.clear()
                playedUntil = TimeSource.Monotonic.markNow()
            }
            is ServerEvent.TurnStarted -> _state.update { it.copy(tutorSpeaking = event.tutor) }
            is ServerEvent.TurnEnded -> {
                _state.update { it.copy(tutorSpeaking = false) }
                // The goodbye after the report: the agent does not always end the call itself.
                if (event.tutor && event.text.isNotEmpty() && _state.value.tutorLevel != null) endAfterPlayback()
            }
            is ServerEvent.ToolCall -> {
                if (event.name == "tutor_report") {
                    val found = reportedLevel(level, event.parameters.text("summary"), event.parameters.text("level_fit"))
                    if (found != null) {
                        _state.update { it.copy(tutorLevel = found) }
                        // In case no goodbye follows.
                        scope.launch {
                            delay(REPORT_GRACE_MS)
                            finish(failed = false)
                        }
                    }
                }
                // The tutor waits for this answer before its goodbye.
                if (event.expectsResponse) toServer.trySend(toolResult(event.id))
            }
            is ServerEvent.Error -> if (event.fatal) scope.launch { finish(failed = _state.value.tutorLevel == null) }
            ServerEvent.Other -> Unit
        }
    }

    private fun endAfterPlayback() {
        scope.launch {
            delay((-playedUntil.elapsedNow()).coerceAtLeast(Duration.ZERO) + 1.seconds)
            finish(failed = false)
        }
    }

    override fun hangUp() {
        scope.launch { finish(failed = false) }
    }

    private fun finish(failed: Boolean) {
        if (_state.value.stage == CallStage.Ended) return
        _state.update { it.copy(stage = CallStage.Ended, tutorSpeaking = false, failed = failed) }
        stopAudio()
        toServer.close()
        job?.cancel()
    }
}

/** How long the call waits for the tutor's goodbye once its verdict is in. */
private const val REPORT_GRACE_MS = 20_000L
