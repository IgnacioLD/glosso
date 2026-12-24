package com.glosso.app.tutor

import com.glosso.app.api.GlossoApi
import com.glosso.app.audio.AudioRecorder
import com.glosso.app.platform.ioDispatcher
import com.glosso.engine.phonetics.SpeechGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.io.encoding.Base64

enum class TutorStage {
    /** Asking the server whether there is a tutor today. */
    CHECKING,

    /** No tutor now: the learner says the recorded mission, as before the tutor existed. */
    RECORDED,

    /** The learner has yet to choose between talking and writing: nothing is said or recorded before. */
    CHOICE,
    CHAT,
}

data class TutorUi(
    val stage: TutorStage = TutorStage.CHECKING,
    val chat: Chat = Chat(),
    /** Today's turns; null with the learner's own key, which has no limit of ours. */
    val allowance: TutorAllowance? = null,
    /** The cloud voice and what is left of it today; null when the server has none or the learner's own key pays. */
    val cloudVoice: CloudVoice? = null,
    val ownKey: Boolean = false,
    /**
     * The learner talks aloud, like a call: the tutor's replies play by themselves and the learner
     * holds to answer. Off (in the options, or once the voice is over for today) they write.
     */
    val talking: Boolean = false,
    val recording: Boolean = false,
    /** The tutor's reply is playing, or its voice is on the way: the text is already in the chat. */
    val speaking: Boolean = false,
    /** Why the recorded mission stands in for the tutor; null when the server simply has no tutor. */
    val rest: TutorProblem? = null,
    /** Why the conversation went on in writing. */
    val voiceNote: TutorProblem? = null,
)

/**
 * The conversation of one mission: asks the server whether the tutor is on, opens the scene, and
 * carries each turn through the Glosso server, the cloud voice or the learner's own key. Whatever
 * fails, the step it lives in can still be finished: the recorded mission is the way out.
 */
class TutorSession(
    private val scope: CoroutineScope,
    private val api: GlossoApi,
    private val openRouter: OpenRouter,
    private val recorder: AudioRecorder,
    /** How many of today's goals are done (contract, section 6). */
    private val goals: () -> Int,
    /** Plays the tutor's spoken reply (MP3) and returns once it has been heard, or [hush] stopped it. */
    private val speak: suspend (ByteArray) -> Unit,
    /** Stops the tutor's reply, if it is still playing. */
    private val hush: () -> Unit = {},
) {
    private data class Mission(val course: String, val native: String, val unit: String)

    private val _ui = MutableStateFlow(TutorUi())
    val ui: StateFlow<TutorUi> = _ui.asStateFlow()

    private var mission: Mission? = null
    private var prompt: TutorPrompt? = null
    private var job: Job? = null
    private var talkLimit: Job? = null

    /** The learner is elsewhere: a reply that arrives now is kept in the chat and not said aloud. */
    private var away = false

    /** Enters the mission of [unit]. A conversation under way with the same payer is picked up where it was. */
    fun open(course: String, native: String, unit: String) {
        away = false
        val next = Mission(course, native, unit)
        val now = _ui.value
        val underWay = next == mission && now.stage == TutorStage.CHAT && now.chat.lines.isNotEmpty() && !now.chat.done
        if (underWay && now.ownKey == (TutorStore.ownKey() != null)) {
            if (!now.ownKey) refresh()
            return
        }
        mission = next
        start()
    }

    private fun start() {
        val mission = mission ?: return
        if (_ui.value.speaking) quiet()
        job?.cancel()
        dropRecording()
        _ui.value = TutorUi()
        TutorStore.dropEndedPro()
        job = scope.launch {
            if (TutorStore.ownKey() != null) {
                when (val answer = api.tutorPrompt(mission.course, mission.native, mission.unit)) {
                    is TutorAnswer.Ok -> {
                        TutorStore.markKnown(on = true)
                        prompt = answer.value
                        _ui.value = TutorUi(TutorStage.CHAT, Chat(maxChars = answer.value.maxMessageChars), ownKey = true)
                        turn("")
                    }
                    is TutorAnswer.Refused -> recorded(answer.problem, null)
                }
                return@launch
            }
            when (val answer = api.tutorStatus(goals(), TutorStore.proCode())) {
                is TutorAnswer.Ok -> {
                    TutorStore.markKnown(on = true)
                    val status = answer.value
                    if (status.allowance.remaining <= 0) return@launch recorded(TutorProblem.OUT_FOR_TODAY, status.allowance)
                    if (status.cloudVoice != null && !TutorStore.settings.value.voiceAsked) {
                        _ui.value = TutorUi(TutorStage.CHOICE, allowance = status.allowance, cloudVoice = status.cloudVoice)
                        return@launch
                    }
                    val talking = TutorStore.settings.value.voiceOn && (status.cloudVoice?.allowance?.remaining ?: 0) > 0
                    _ui.value = TutorUi(
                        TutorStage.CHAT,
                        Chat(maxChars = status.maxMessageChars),
                        allowance = status.allowance,
                        cloudVoice = status.cloudVoice,
                        talking = talking,
                    )
                    // With the voice on the tutor opens the scene aloud: an empty recording asks for that.
                    if (talking) voiceTurn("") else turn("")
                }
                is TutorAnswer.Refused -> {
                    when (answer.problem) {
                        TutorProblem.OFF -> TutorStore.markKnown(on = false)
                        TutorProblem.ABSENT -> TutorStore.markAbsent()
                        else -> Unit
                    }
                    recorded(answer.problem, answer.allowance)
                }
            }
        }
    }

    /** Today's allowance again, after the learner has been away (goals done, a pass bought). */
    private fun refresh() {
        scope.launch {
            val answer = api.tutorStatus(goals(), TutorStore.proCode()) as? TutorAnswer.Ok ?: return@launch
            val allowance = answer.value.allowance
            _ui.update {
                // More turns since the learner left (a goal done, a pass bought): the conversation goes on.
                val resumed = allowance.remaining > 0 && it.chat.problem == TutorProblem.OUT_FOR_TODAY
                it.copy(
                    chat = if (resumed) it.chat.copy(problem = null) else it.chat,
                    allowance = allowance,
                    cloudVoice = answer.value.cloudVoice ?: it.cloudVoice,
                    // The voice may have been turned on or off in the options meanwhile.
                    talking = it.voiceNote == null && TutorStore.settings.value.voiceOn && (answer.value.cloudVoice?.allowance?.remaining ?: 0) > 0,
                )
            }
        }
    }

    /** The learner chose to talk ([aloud]) or to write: the conversation begins. */
    fun choose(aloud: Boolean) {
        TutorStore.setVoiceOn(aloud)
        if (_ui.value.stage == TutorStage.CHOICE) start()
    }

    /** Sends [text], something the tutor wrote, to Glosso for a person to look at; false when it did not arrive. */
    suspend fun report(text: String, reason: ReportReason): Boolean {
        val mission = mission ?: return false
        return api.tutorReport(TutorReportRequest(mission.course, mission.unit, text, reason.id)) is TutorAnswer.Ok
    }

    /** The same mission from the start, once it is over. */
    fun again() {
        if (_ui.value.chat.done) start()
    }

    /** Looks for the tutor again, when it could not be reached and the recorded mission stood in for it. */
    fun retry() {
        if (_ui.value.stage == TutorStage.RECORDED) start()
    }

    fun type(text: String) = _ui.update { it.copy(chat = it.chat.typing(text)) }

    /** Sends what the learner wrote; or asks again for the opening when the scene never opened. */
    fun send() {
        val chat = _ui.value.chat
        if (chat.waiting || chat.done) return
        if (chat.lines.isEmpty()) {
            job = scope.launch { turn("") }
        } else if (chat.canSend) {
            job = scope.launch { turn(chat.draft.trim()) }
        }
    }

    private suspend fun turn(message: String) {
        val mission = mission ?: return
        _ui.update { it.copy(chat = it.chat.sending(message)) }
        val now = _ui.value
        val answer = if (now.ownKey) {
            val key = TutorStore.ownKey()
            val prompt = prompt
            if (key == null || prompt == null) TutorAnswer.Refused(TutorProblem.KEY_REJECTED) else openRouter.turn(key, prompt, now.chat.history, message)
        } else {
            api.tutorChat(TutorChatRequest(mission.course, mission.native, mission.unit, now.chat.history, message, goals()), TutorStore.proCode())
        }
        when (answer) {
            is TutorAnswer.Ok -> _ui.update { it.copy(chat = it.chat.answered(answer.value), allowance = answer.value.allowance ?: it.allowance) }
            is TutorAnswer.Refused -> refused(answer.problem, answer.allowance)
        }
    }

    private fun refused(problem: TutorProblem, allowance: TutorAllowance?) {
        // Before the scene has opened there is no conversation to keep: what cannot be retried in a moment gives way to the recorded mission.
        if (_ui.value.chat.lines.isEmpty() && problem in NOT_TODAY) return recorded(problem, allowance)
        _ui.update { it.copy(chat = it.chat.refused(problem), allowance = allowance ?: it.allowance) }
    }

    private fun recorded(problem: TutorProblem, allowance: TutorAllowance?) {
        // A server without a tutor only gets the mission's own note; any other reason is said, with what to do about it.
        val rest = problem.takeIf { it != TutorProblem.OFF && it != TutorProblem.ABSENT }
        _ui.value = TutorUi(TutorStage.RECORDED, allowance = allowance, ownKey = _ui.value.ownKey, rest = rest)
    }

    /** The microphone as a toggle (TalkBack, where holding is not possible): starts the learner's turn, or ends and sends it. */
    fun talk() = if (_ui.value.recording) endTalk() else startTalk()

    /** Hold to talk: the learner presses (true) or lets go (false). */
    fun hold(down: Boolean) = if (down) startTalk() else endTalk()

    private fun startTalk() {
        val now = _ui.value
        if (now.recording || !now.talking || now.chat.waiting || now.chat.done || now.chat.lines.isEmpty()) return
        // The tutor stops talking first (the learner may speak over it), so the microphone never hears it.
        quiet()
        away = false
        // The reply just cut off was the last the day's voice paid for: said now, not after the learner has spoken for nothing.
        if ((now.cloudVoice?.allowance?.remaining ?: 0) <= 0) return voiceStopped(TutorProblem.OUT_FOR_TODAY)
        if (runCatching { recorder.start() }.isFailure) return voiceStopped(TutorProblem.VOICE_UNAVAILABLE)
        _ui.update { it.copy(recording = true, chat = it.chat.copy(problem = null)) }
        val limit = (now.cloudVoice?.maxSeconds ?: 20) * 1000L - TALK_MARGIN_MS
        talkLimit = scope.launch {
            delay(limit)
            endTalk()
        }
    }

    private fun endTalk() {
        if (!_ui.value.recording) return
        _ui.update { it.copy(recording = false) }
        job = scope.launch {
            talkLimit?.cancel()
            val wav = try {
                recorder.stop()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch voiceStopped(TutorProblem.VOICE_UNAVAILABLE)
            }
            when (heard(wav)) {
                // A press let go at once is a tap, not a turn: the learner is shown how the microphone works.
                Heard.TOO_SHORT -> _ui.update { it.copy(chat = it.chat.copy(problem = TutorProblem.HOLD_TO_TALK)) }
                // Nothing said: not sent, so it costs neither a turn nor voice.
                Heard.SILENT -> _ui.update { it.copy(chat = it.chat.copy(problem = TutorProblem.NOT_HEARD)) }
                Heard.SPEECH -> voiceTurn(withContext(ioDispatcher) { Base64.encode(wav) })
            }
        }
    }

    private suspend fun voiceTurn(audioBase64: String) {
        val mission = mission ?: return
        _ui.update { it.copy(chat = it.chat.sending("")) }
        val settings = TutorStore.settings.value
        val request = TutorVoiceRequest(
            mission.course, mission.native, mission.unit, _ui.value.chat.history, audioBase64, goals(), settings.voice, settings.listener,
        )
        var spoken: TutorVoiceTurn? = null
        val answer = api.tutorVoice(request, TutorStore.proCode()) { turn ->
            spoken = turn
            // The text is read while the voice is still on its way.
            _ui.update {
                it.copy(
                    chat = it.chat.answered(turn.turn, said = turn.heard),
                    allowance = turn.turn.allowance ?: it.allowance,
                    cloudVoice = it.cloudVoice?.copy(allowance = turn.cloudVoice),
                    speaking = turn.voice != null && !away,
                )
            }
        }
        spoken?.let { return said(it, (answer as? TutorAnswer.Ok)?.value ?: ByteArray(0)) }
        when (answer) {
            is TutorAnswer.Ok -> Unit
            is TutorAnswer.Refused -> when (answer.problem) {
                // The learner's turn was not understood or did not arrive: the same turn again, still aloud.
                TutorProblem.NOT_HEARD, TutorProblem.TOO_LONG, TutorProblem.SLOW_DOWN, TutorProblem.OFFLINE ->
                    _ui.update { it.copy(chat = it.chat.refused(answer.problem)) }
                else -> voiceRefused(answer.problem)
            }
        }
    }

    /** The reply of [spoken] aloud. Without its [audio] the turn stands and the conversation goes on in writing. */
    private suspend fun said(spoken: TutorVoiceTurn, audio: ByteArray) {
        if (audio.isNotEmpty() && !away) speak(audio)
        _ui.update { it.copy(speaking = false) }
        when {
            spoken.voiceError != null -> voiceStopped(tutorProblem(200, spoken.voiceError))
            audio.isEmpty() -> voiceStopped(TutorProblem.VOICE_UNAVAILABLE)
            // Said between turns, so the next one is not lost: the voice is over for today, the conversation is not.
            spoken.cloudVoice.remaining <= 0 -> voiceStopped(TutorProblem.OUT_FOR_TODAY)
        }
    }

    /**
     * The voice endpoint refused. Its "no more today" does not say whether the voice or the
     * turns ran out, so the server is asked: with turns left the conversation goes on in writing.
     */
    private suspend fun voiceRefused(problem: TutorProblem) {
        val opened = _ui.value.chat.lines.isNotEmpty()
        val status = (api.tutorStatus(goals(), TutorStore.proCode()) as? TutorAnswer.Ok)?.value
        if (status != null && status.allowance.remaining <= 0) {
            _ui.update { it.copy(talking = false) }
            return refused(TutorProblem.OUT_FOR_TODAY, status.allowance)
        }
        _ui.update { it.copy(chat = it.chat.copy(pending = null), allowance = status?.allowance ?: it.allowance) }
        voiceStopped(problem)
        if (!opened) turn("")
    }

    private fun voiceStopped(why: TutorProblem) {
        dropRecording()
        _ui.update { it.copy(talking = false, recording = false, voiceNote = why) }
    }

    /** Silences the tutor, whether its reply is playing or still on the way. */
    private fun quiet() {
        hush()
        if (!_ui.value.speaking) return
        job?.cancel()
        _ui.update { it.copy(speaking = false) }
    }

    private fun dropRecording() {
        talkLimit?.cancel()
        if (_ui.value.recording) recorder.cancel()
    }

    /** The learner left the step: a turn being recorded is thrown away, the conversation stays for their return. */
    fun leave() {
        away = true
        dropRecording()
        quiet()
        _ui.update { it.copy(recording = false) }
    }

    private enum class Heard { TOO_SHORT, SILENT, SPEECH }

    /** Reads the recorder's WAV (a 44-byte header, then 16-bit samples) with the scorer's own thresholds. */
    private fun heard(wav: ByteArray): Heard {
        val count = (wav.size - WAV_HEADER) / 2
        if (SpeechGate.isTooShort(count)) return Heard.TOO_SHORT
        val pcm = FloatArray(count) { i ->
            val at = WAV_HEADER + 2 * i
            ((wav[at].toInt() and 0xFF) or (wav[at + 1].toInt() shl 8)).toShort() / 32768f
        }
        return if (SpeechGate.isTooQuiet(SpeechGate.rms(pcm))) Heard.SILENT else Heard.SPEECH
    }

    companion object {
        /** Whether [problem] may be gone in a moment, so trying again makes sense. */
        fun passing(problem: TutorProblem): Boolean = problem in UNREACHABLE

        private const val WAV_HEADER = 44

        /** Stops a little before the server's limit, so the recording it gets is never over it. */
        private const val TALK_MARGIN_MS = 500L

        private val UNREACHABLE = setOf(TutorProblem.OFFLINE, TutorProblem.UNAVAILABLE, TutorProblem.SLOW_DOWN)

        /** Problems a retry in a moment does not solve. */
        private val NOT_TODAY = setOf(
            TutorProblem.OFF, TutorProblem.ABSENT, TutorProblem.UNKNOWN_UNIT, TutorProblem.OUT_FOR_TODAY,
            TutorProblem.RESTING, TutorProblem.BUG, TutorProblem.KEY_REJECTED, TutorProblem.NO_CREDIT,
        )
    }
}
