package com.glosso.app.tutor

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * The conversation tutor as the app sees it: the wire shapes of docs/TUTOR-CHAT-CONTRACT.md
 * and the state of one conversation. Nothing here touches the network or the device.
 */

internal val TutorJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    // A request is written whole, as the contract shows it, not minus whatever equals a default.
    encodeDefaults = true
}

/** One line of a conversation as it travels: [role] is `tutor` or `learner`. */
@Serializable
data class TutorLine(val role: String, val text: String)

@Serializable
data class TutorChatRequest(
    val course: String,
    val native: String,
    val unit: String,
    val history: List<TutorLine> = emptyList(),
    /** Empty only with an empty history: that makes the tutor open the scene. */
    val message: String = "",
    val goals: Int = 0,
)

/** Today's tutor turns; the day is the UTC day. */
@Serializable
data class TutorAllowance(
    val limit: Int = 0,
    val remaining: Int = 0,
    /** Turns the goals not yet done would add today. */
    val canEarn: Int = 0,
    val patron: Boolean = false,
    /** Epoch seconds of the next reset. */
    val resetsAt: Long = 0,
)

/** One tutor turn. [allowance] is null when the learner's own key paid for it. */
@Serializable
data class TutorTurn(
    val reply: String,
    val correction: String? = null,
    val done: Boolean = false,
    val didWell: String? = null,
    val workOn: String? = null,
    /** Set once [done]: every goal of the mission met or not; null from a server that does not say. */
    val passed: Boolean? = null,
    val turn: Int = 0,
    val maxTurns: Int = 12,
    val allowance: TutorAllowance? = null,
)

/** Today's cloud voice, in millionths of a US dollar: shown as a bar, never as a number. */
@Serializable
data class VoiceAllowance(val limit: Int = 0, val remaining: Int = 0, val resetsAt: Long = 0)

@Serializable
data class VoiceChoice(val id: String, val language: String = "", val costPer1000Chars: Int = 0, val costly: Boolean = false)

@Serializable
data class ListenerChoice(val id: String, val costPerMinute: Int = 0)

@Serializable
data class CloudVoice(
    val allowance: VoiceAllowance = VoiceAllowance(),
    val maxSeconds: Int = 20,
    /** The first voice of a language is its default. */
    val voices: List<VoiceChoice> = emptyList(),
    /** The first listener is the default. */
    val listeners: List<ListenerChoice> = emptyList(),
)

/** `GET /v1/tutor`. */
@Serializable
data class TutorStatus(
    val allowance: TutorAllowance = TutorAllowance(),
    val maxTurns: Int = 12,
    val maxMessageChars: Int = 400,
    /** The last day (ISO date) of the Pro pass sent with the request, else null. */
    val patronUntil: String? = null,
    /** Null when the server has the cloud voice off. */
    val cloudVoice: CloudVoice? = null,
)

@Serializable
data class TutorVoiceRequest(
    val course: String,
    val native: String,
    val unit: String,
    val history: List<TutorLine> = emptyList(),
    /** A 16 kHz mono 16-bit WAV as `AudioRecorder.stop()` returns it; empty only to open the scene. */
    val audioBase64: String = "",
    val goals: Int = 0,
    val voice: String = "",
    val listener: String = "",
)

/** The first line of a spoken turn's answer; the audio follows it. */
@Serializable
data class TutorVoiceTurn(
    val heard: String = "",
    val turn: TutorTurn,
    val voice: String? = null,
    /** Why there will be no audio: the turn is answered all the same. */
    val voiceError: String? = null,
    val cloudVoice: VoiceAllowance = VoiceAllowance(),
)

/** `GET /v1/tutor/prompt`: the tutor's instructions, for a learner whose own key pays. */
@Serializable
data class TutorPrompt(
    val system: String,
    val opening: String,
    val closing: String,
    val maxTurns: Int = 12,
    val maxMessageChars: Int = 400,
    val maxOutputTokens: Int = 300,
)

@Serializable
data class TutorReportRequest(val course: String, val unit: String, val text: String, val reason: String)

/** Why a learner flags something the tutor wrote; [id] is the contract's. */
enum class ReportReason(val id: String) { OFFENSIVE("offensive"), WRONG("wrong"), OTHER("other") }

@Serializable
data class PassRedeemRequest(val productId: String, val purchaseToken: String)

@Serializable
data class PassRedeemed(val code: String, val lastDay: String)

@Serializable
internal data class TutorError(val code: String = "", val allowance: TutorAllowance? = null)

/** Why a tutor call did not answer, in the terms the screens speak. */
enum class TutorProblem {
    /** The server has a tutor and it is switched off. */
    OFF,

    /** The server is older than the tutor, or it is not the Glosso server that answered. */
    ABSENT,
    VOICE_OFF,
    PRO_OFF,
    UNKNOWN_UNIT,
    TOO_LONG,
    NOT_HEARD,

    /** A tap on the microphone, which is held while speaking (the app's own, never the server's). */
    HOLD_TO_TALK,

    /** Today's turns (or today's cloud voice) are used. */
    OUT_FOR_TODAY,

    /** The tutor of everyone together has reached the day's ceiling. */
    RESTING,
    VOICE_RESTING,

    /** Too many requests in a minute. */
    SLOW_DOWN,
    UNAVAILABLE,
    VOICE_UNAVAILABLE,
    OFFLINE,
    PURCHASE_INVALID,
    PURCHASE_PENDING,
    PURCHASE_EXPIRED,

    /** The learner's own provider refused the key, or the account has no credit. */
    KEY_REJECTED,
    NO_CREDIT,

    /** A request the server calls malformed: ours to fix, nothing the learner can do. */
    BUG,
}

sealed interface TutorAnswer<out T> {
    data class Ok<T>(val value: T) : TutorAnswer<T>
    data class Refused(val problem: TutorProblem, val allowance: TutorAllowance? = null) : TutorAnswer<Nothing>
}

/**
 * What an error answer means. [code] is the contract's; without one the answer came from
 * something that is not the tutor: a server older than it (404), a proxy, a rate limiter.
 */
fun tutorProblem(status: Int, code: String?): TutorProblem = when (code) {
    "tutor_off" -> TutorProblem.OFF
    "voice_off" -> TutorProblem.VOICE_OFF
    "patron_off" -> TutorProblem.PRO_OFF
    "bad_request" -> TutorProblem.BUG
    "unknown_unit" -> TutorProblem.UNKNOWN_UNIT
    "too_long" -> TutorProblem.TOO_LONG
    "not_heard" -> TutorProblem.NOT_HEARD
    "install_limit", "ip_limit" -> TutorProblem.OUT_FOR_TODAY
    "tutor_resting" -> TutorProblem.RESTING
    "voice_resting" -> TutorProblem.VOICE_RESTING
    "voice_unavailable", "voice_unsupported" -> TutorProblem.VOICE_UNAVAILABLE
    "purchase_invalid" -> TutorProblem.PURCHASE_INVALID
    "purchase_pending" -> TutorProblem.PURCHASE_PENDING
    "purchase_expired" -> TutorProblem.PURCHASE_EXPIRED
    else -> when (status) {
        401, 404 -> TutorProblem.ABSENT
        429 -> TutorProblem.SLOW_DOWN
        else -> TutorProblem.UNAVAILABLE
    }
}

/** A line on screen. A learner's line carries the tutor's [correction] of it, which is never sent back. */
data class ChatLine(val tutor: Boolean, val text: String, val correction: String? = null)

/** One conversation: one mission of one unit. */
data class Chat(
    val lines: List<ChatLine> = emptyList(),
    /** What the learner is writing. */
    val draft: String = "",
    /** The learner's line now with the tutor ("" while the tutor opens the scene); null when nothing is on its way. */
    val pending: String? = null,
    val done: Boolean = false,
    val didWell: String? = null,
    val workOn: String? = null,
    val passed: Boolean? = null,
    val maxChars: Int = 400,
    /** Why the last turn did not go through. The learner's line is back in [draft]. */
    val problem: TutorProblem? = null,
) {
    val waiting: Boolean get() = pending != null

    /** The conversation as the server takes it: lines only, oldest first, corrections left out. */
    val history: List<TutorLine> get() = lines.map { TutorLine(if (it.tutor) "tutor" else "learner", it.text) }

    /** True once the learner may write: the scene is open, the mission not over, nothing on its way. */
    val canSend: Boolean get() = !waiting && !done && lines.isNotEmpty() && draft.isNotBlank()

    fun typing(text: String): Chat = copy(draft = text.take(maxChars))

    /** Hands [message] to the tutor ("" opens the scene). */
    fun sending(message: String): Chat = copy(draft = "", pending = message, problem = null)

    /** The tutor answered [said], the line that was [pending] or what the server heard in a recording. */
    fun answered(turn: TutorTurn, said: String = pending.orEmpty()): Chat = copy(
        lines = lines + listOfNotNull(
            said.takeIf { it.isNotBlank() }?.let { ChatLine(tutor = false, text = it, correction = turn.correction) },
            ChatLine(tutor = true, text = turn.reply),
        ),
        pending = null,
        done = turn.done,
        didWell = turn.didWell.takeIf { turn.done },
        workOn = turn.workOn.takeIf { turn.done },
        passed = turn.passed.takeIf { turn.done },
    )

    /** The turn was refused and not counted: the learner's line goes back where it can be sent again, ahead of anything written meanwhile. */
    fun refused(problem: TutorProblem): Chat =
        copy(draft = listOf(pending.orEmpty(), draft).filter { it.isNotBlank() }.joinToString(" ").take(maxChars), pending = null, problem = problem)
}

/** How full a bar of today's allowance is, 0..1. */
fun allowanceFraction(remaining: Int, limit: Int): Float = if (limit <= 0) 0f else (remaining.toFloat() / limit).coerceIn(0f, 1f)

/** Listeners that cost more than twice the cheapest, by the rule the server uses for voices. */
fun costlyListeners(listeners: List<ListenerChoice>): Set<String> {
    val cheapest = listeners.minOfOrNull { it.costPerMinute } ?: return emptySet()
    return listeners.filter { it.costPerMinute > 2 * cheapest && it.costPerMinute > 0 }.mapTo(HashSet()) { it.id }
}

/**
 * The first name of a voice: "Emily" in `microsoft/mai-voice-2.1-flash|en-GB-Emily:MAI-Voice-2.1-Flash`,
 * "Emma" in `hexgrad/kokoro-82m|bf_emma`. Null for a model with one nameless voice.
 */
fun voiceName(id: String): String? = id.substringAfter('|', "").substringBefore(':')
    .substringAfterLast('-').substringAfterLast('_').takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }

/** A listener by the name of its family: `openai/whisper-large-v3-turbo` is "Whisper". */
fun listenerName(id: String): String =
    id.substringAfter('/').substringBefore('-').let { if (it == "gpt") "GPT" else it.replaceFirstChar { c -> c.uppercase() } }

/** The ISO date [date] ("2027-01-19") as days since 1970-01-01, or null when it is not one. */
fun isoEpochDay(date: String): Long? {
    val (y, m, d) = date.split('-').map { it.toIntOrNull() ?: return null }.takeIf { it.size == 3 } ?: return null
    if (m !in 1..12 || d !in 1..31) return null
    // Days from the civil date, counting years from March so the leap day falls last.
    val year = if (m <= 2) y - 1 else y
    val era = year.floorDiv(400)
    val yearOfEra = year - era * 400
    val dayOfYear = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    return era * 146_097L + dayOfEra - 719_468L
}
