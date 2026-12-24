package com.glosso.server.tutor

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import kotlin.math.roundToInt

private val logger = KotlinLogging.logger("TutorVoice")
private val json = Json { ignoreUnknownKeys = true }

/**
 * `POST /v1/tutor/voice`: a tutor turn spoken at both ends. The chat fields are the
 * same as `POST /v1/tutor/chat`, with the learner's line as a recording instead of text.
 */
@Serializable
data class TutorVoiceRequest(
    val course: String,
    val native: String,
    val unit: String,
    val history: List<TutorTurn> = emptyList(),
    /** One learner turn as the app records it: a 16 kHz mono 16-bit WAV. Empty only to make the tutor open the scene. */
    val audioBase64: String = "",
    val goals: Int = 0,
    /** The id of a voice from `GET /v1/tutor`; empty for the course's default. */
    val voice: String = "",
    /** The id of a listener from `GET /v1/tutor`; empty for the default. */
    val listener: String = "",
)

/** The first line of a voice turn's answer; the reply's audio follows it. */
@Serializable
data class TutorVoiceTurn(
    /** What the server heard the learner say; add it to the history as the learner's line. */
    val heard: String,
    val turn: TutorChatResponse,
    /** The voice about to speak, or null when there will be no audio. If no audio follows all the same, the voice failed. */
    val voice: String?,
    /** Why there is no audio (`voice_resting`, `voice_unsupported`): speak the reply on the phone. */
    val voiceError: String?,
    val cloudVoice: VoiceAllowance,
)

/** Today's cloud voice for this installation, in millionths of a US dollar; the day is UTC. */
@Serializable
data class VoiceAllowance(val limit: Int, val remaining: Int, val resetsAt: Long)

/** A voice the learner can choose, as `GET /v1/tutor` lists it. */
@Serializable
data class VoiceChoice(
    val id: String,
    val language: String,
    /** What a thousand characters (about a minute of the tutor speaking) take from the allowance. */
    val costPer1000Chars: Int,
    /** Costs more than twice the cheapest voice of its language: show that it uses the allowance up faster. */
    val costly: Boolean,
)

/** A speech recognizer the learner can choose. */
@Serializable
data class ListenerChoice(val id: String, val costPerMinute: Int)

@Serializable
data class CloudVoiceStatus(
    val allowance: VoiceAllowance,
    val maxSeconds: Int,
    /** The first voice of a language is its default. */
    val voices: List<VoiceChoice>,
    /** The first listener is the default. */
    val listeners: List<ListenerChoice>,
)

/** A voice for one course language, and what a million characters of it cost in US dollars. */
data class TtsVoice(val language: String, val model: String, val voice: String, val usdPerMillionChars: Double) {
    val id: String get() = if (voice.isEmpty()) model else "$model|$voice"
}

data class SttModel(val model: String, val usdPerMinute: Double)

/** Every number that bounds the cloud voice, with the environment variable that sets it. */
data class VoiceConfig(
    /** `GLOSSO_TUTOR_VOICE_TTS`: `<course>|<model>|<voice>|<usd per million characters>`, comma separated; the first of a course is its default. */
    val voices: List<TtsVoice> = DEFAULT_VOICES,
    /** `GLOSSO_TUTOR_VOICE_STT`: `<model>|<usd per minute>`, comma separated; the first is the default. */
    val listeners: List<SttModel> = DEFAULT_LISTENERS,
    /** `GLOSSO_TUTOR_VOICE_TEXT_MODELS`: the text models of a voice turn, fastest first; no free ones, they fail slowly. */
    val textModels: List<String> = listOf("google/gemma-4-26b-a4b-it", "google/gemma-4-31b-it"),
    /** `GLOSSO_TUTOR_VOICE_USD_PER_INSTALL`: per installation per day. */
    val usdPerInstall: Double = 0.02,
    /** `GLOSSO_TUTOR_VOICE_USD_PER_IP`: per address per day. */
    val usdPerIp: Double = 0.10,
    /** `GLOSSO_TUTOR_VOICE_USD_PER_DAY`: the cloud voice of everyone together stops for the day at this spend. */
    val usdPerDay: Double = 0.30,
    /** `GLOSSO_TUTOR_VOICE_USD_PER_PASS`: per patron pass per day, in place of the installation's allowance. */
    val usdPerPass: Double = 0.10,
    /** `GLOSSO_TUTOR_VOICE_PASS_USD_PER_DAY`: the cloud voice of all passes together; raise it as passes sell. */
    val passUsdPerDay: Double = 1.0,
    /** `GLOSSO_TUTOR_VOICE_MAX_SECONDS`: the longest recording. */
    val maxSeconds: Int = 20,
) {
    /** The voice [id] of [course], or the course's default when the id is empty or not one of its voices. */
    fun voice(course: String, id: String): TtsVoice? =
        voices.firstOrNull { it.language == course && it.id == id } ?: voices.firstOrNull { it.language == course }

    fun listener(id: String): SttModel? = listeners.firstOrNull { id.isEmpty() || it.model == id }

    companion object {
        // Every model here started speaking within 0.7 s, or heard 5 s of speech within 0.8 s, when measured
        // on 2026-12-20 (docs/TUTOR-CHAT-CONTRACT.md has the table and what was left out). Prices are OpenRouter's.
        // The first of each course is the one the owner chose by ear on 2026-12-21.
        val DEFAULT_VOICES: List<TtsVoice> = listOf(
            TtsVoice("en", "microsoft/mai-voice-2.1-flash", "en-GB-Emily:MAI-Voice-2.1-Flash", 15.0),
            TtsVoice("en", "hexgrad/kokoro-82m", "bf_emma", 0.99),
            TtsVoice("en", "fish-audio/s3-pro", "", 15.0),
            TtsVoice("en", "x-ai/grok-voice-tts-1.0", "eve", 15.0),
            TtsVoice("en", "elevenlabs/eleven-flash-v2.5", "george", 40.0),
            TtsVoice("ru", "fish-audio/s3-pro", "", 15.0),
            TtsVoice("ru", "microsoft/mai-voice-2.1-flash", "ru-RU-Masha:MAI-Voice-2.1-Flash", 15.0),
            TtsVoice("ru", "fish-audio/drama-3", "", 10.0),
            TtsVoice("ru", "x-ai/grok-voice-tts-1.0", "eve", 15.0),
            TtsVoice("ru", "elevenlabs/eleven-v4-turbo", "george", 40.0),
        )
        val DEFAULT_LISTENERS: List<SttModel> = listOf(
            // First because it writes down what was said, mistakes included; the next one tidied "I from Spain" into "I'm from Spain".
            SttModel("openai/whisper-large-v3-turbo", 0.0002),
            SttModel("qwen/qwen3-asr-0.6b", 0.0002),
            SttModel("openai/gpt-4o-mini-transcribe", 0.0023),
            SttModel("mistralai/voxtral-mini-transcribe", 0.003),
            SttModel("elevenlabs/scribe-v2", 0.0037),
            SttModel("assemblyai/universal-3-5-pro", 0.005),
        )

        fun fromEnv(env: (String) -> String?): VoiceConfig {
            val d = VoiceConfig()
            fun text(name: String) = env(name)?.trim()?.takeIf { it.isNotEmpty() }
            fun usd(name: String, default: Double) = text(name)?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: default
            fun entries(name: String) = text(name)?.split(',')?.map { e -> e.split('|').map { it.trim() } }
            return VoiceConfig(
                voices = entries("GLOSSO_TUTOR_VOICE_TTS")?.mapNotNull { p ->
                    p.getOrNull(3)?.toDoubleOrNull()?.takeIf { p.size == 4 && it >= 0 }?.let { TtsVoice(p[0], p[1], p[2], it) }
                }?.takeIf { it.isNotEmpty() } ?: d.voices,
                listeners = entries("GLOSSO_TUTOR_VOICE_STT")?.mapNotNull { p ->
                    p.getOrNull(1)?.toDoubleOrNull()?.takeIf { p.size == 2 && it >= 0 }?.let { SttModel(p[0], it) }
                }?.takeIf { it.isNotEmpty() } ?: d.listeners,
                textModels = text("GLOSSO_TUTOR_VOICE_TEXT_MODELS")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: d.textModels,
                usdPerInstall = usd("GLOSSO_TUTOR_VOICE_USD_PER_INSTALL", d.usdPerInstall),
                usdPerIp = usd("GLOSSO_TUTOR_VOICE_USD_PER_IP", d.usdPerIp),
                usdPerDay = usd("GLOSSO_TUTOR_VOICE_USD_PER_DAY", d.usdPerDay),
                usdPerPass = usd("GLOSSO_TUTOR_VOICE_USD_PER_PASS", d.usdPerPass),
                passUsdPerDay = usd("GLOSSO_TUTOR_VOICE_PASS_USD_PER_DAY", d.passUsdPerDay),
                maxSeconds = text("GLOSSO_TUTOR_VOICE_MAX_SECONDS")?.toIntOrNull()?.coerceIn(1, 60) ?: d.maxSeconds,
            )
        }
    }
}

/** What a transcription answered; [costUsd] is null when the API does not say. */
data class Transcript(val text: String, val costUsd: Double?)

/** The seam to the speech provider, so tests run without a network. Blocking; failures are [ModelFailure]. */
interface SpeechModel {
    fun transcribe(model: String, wav: ByteArray, language: String): Transcript

    /** MP3 audio of [text], readable as it is made, so the phone can start playing before it is all there. */
    fun speak(model: String, voice: String, text: String): InputStream
}

/** OpenRouter's speech endpoints: `/audio/transcriptions` and `/audio/speech` (which streams its audio). */
class OpenRouterSpeech(
    private val apiKey: String,
    private val timeout: Duration = Duration.ofSeconds(15),
    private val dataCollection: String = "deny",
    private val base: String = "https://openrouter.ai/api/v1",
) : SpeechModel {
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(timeout).build()

    private fun <T> post(path: String, body: JsonObject, handler: HttpResponse.BodyHandler<T>): HttpResponse<T> {
        val request = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout)
            .header("Authorization", "Bearer $apiKey").header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()
        val response = try {
            client.send(request, handler)
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            throw ModelFailure(quota = false, "transport: ${e.javaClass.simpleName}")
        }
        if (response.statusCode() !in 200..299) {
            (response.body() as? InputStream)?.close()
            throw ModelFailure(quota = response.statusCode() in setOf(402, 404, 429), "http ${response.statusCode()}")
        }
        return response
    }

    override fun transcribe(model: String, wav: ByteArray, language: String): Transcript {
        val response = post(
            "/audio/transcriptions",
            buildJsonObject {
                put("model", model)
                putJsonObject("input_audio") {
                    put("data", Base64.getEncoder().encodeToString(wav))
                    put("format", "wav")
                }
                put("language", language)
                putJsonObject("provider") { put("data_collection", dataCollection) }
            },
            HttpResponse.BodyHandlers.ofString(),
        )
        return parseTranscript(response.body())
    }

    override fun speak(model: String, voice: String, text: String): InputStream {
        val response = post(
            "/audio/speech",
            buildJsonObject {
                put("model", model)
                put("input", text)
                if (voice.isNotEmpty()) put("voice", voice)
                put("response_format", "mp3")
                putJsonObject("provider") { put("data_collection", dataCollection) }
            },
            HttpResponse.BodyHandlers.ofInputStream(),
        )
        if (response.headers().firstValue("Content-Type").orElse("").startsWith("application/json")) {
            response.body().close()
            throw ModelFailure(quota = false, "no audio")
        }
        return response.body()
    }
}

/** The text and the reported cost of a transcription answer. */
internal fun parseTranscript(body: String): Transcript {
    val answer = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        ?: throw ModelFailure(quota = false, "not json")
    val text = answer.string("text") ?: throw ModelFailure(quota = false, "no text")
    return Transcript(text.trim(), ((answer["usage"] as? JsonObject)?.get("cost") as? JsonPrimitive)?.doubleOrNull)
}

/**
 * The day's cloud voice spend, apart from the text counters: per installation, per
 * address and in all, in US dollars. An allowance in money rather than in turns, so
 * a dearer voice simply buys fewer seconds.
 */
class VoiceLimits(
    private val config: VoiceConfig,
    private val today: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) },
) {
    private var day: LocalDate? = null
    private val installs = HashMap<String, Double>()
    private val ips = HashMap<String, Double>()
    private var total = 0.0

    private fun roll() {
        val now = today()
        if (now == day) return
        day = now
        installs.clear()
        ips.clear()
        total = 0.0
    }

    /** Why [install] at [ip] gets no cloud voice now (`voice_resting`, `ip_limit`, `install_limit`), or null. */
    @Synchronized
    fun refusal(install: String, ip: String): String? {
        roll()
        return when {
            total >= config.usdPerDay -> "voice_resting"
            (ips[ip] ?: 0.0) >= config.usdPerIp -> "ip_limit"
            (installs[install] ?: 0.0) >= config.usdPerInstall -> "install_limit"
            else -> null
        }
    }

    @Synchronized
    fun spend(install: String, ip: String, usd: Double) {
        roll()
        installs.merge(install, usd, Double::plus)
        ips.merge(ip, usd, Double::plus)
        total += usd
    }

    @Synchronized
    fun spent(): Double {
        roll()
        return total
    }

    @Synchronized
    fun allowance(install: String): VoiceAllowance {
        roll()
        return VoiceAllowance(
            limit = micros(config.usdPerInstall),
            remaining = micros(config.usdPerInstall - (installs[install] ?: 0.0)).coerceAtLeast(0),
            resetsAt = day!!.plusDays(1).atStartOfDay().toEpochSecond(ZoneOffset.UTC),
        )
    }
}

private fun micros(usd: Double): Int = (usd * 1_000_000).roundToInt()

sealed interface VoiceResult {
    /**
     * [speak] starts the reply's audio: apart from [turn], so the text is sent without waiting for it.
     * It answers null when there is none ([turn] says why, unless the voice failed just now). Blocking; the caller closes the stream.
     */
    class Ok(val turn: TutorVoiceTurn, val speak: () -> InputStream?) : VoiceResult
    data class Refused(val status: Int, val error: TutorError) : VoiceResult
}

/**
 * The optional cloud voice, for phones that cannot run the speech models: one request
 * hears the learner, asks the tutor and answers with the reply's text at once and its
 * audio as it is made, so the learner waits for one round trip. It only ever speaks what the tutor just
 * said, so it is no general speech service, and it keeps nothing.
 */
class TutorVoice(
    val config: VoiceConfig,
    private val speech: SpeechModel,
    val limits: VoiceLimits,
    /** A pass has its own allowance and its own ceiling, so paying learners and free ones never eat each other's voice. */
    val passLimits: VoiceLimits = VoiceLimits(config.copy(usdPerInstall = config.usdPerPass, usdPerIp = Double.MAX_VALUE, usdPerDay = config.passUsdPerDay)),
) {
    fun status(install: String, pass: String? = null): CloudVoiceStatus = CloudVoiceStatus(
        allowance = if (pass != null) passLimits.allowance(pass) else limits.allowance(install),
        maxSeconds = config.maxSeconds,
        voices = config.voices.map { voice ->
            val cheapest = config.voices.filter { it.language == voice.language }.minOf { it.usdPerMillionChars }
            VoiceChoice(voice.id, voice.language, (voice.usdPerMillionChars * 1000).roundToInt(), voice.usdPerMillionChars > 2 * cheapest && voice.usdPerMillionChars > 0)
        },
        listeners = config.listeners.map { ListenerChoice(it.model, micros(it.usdPerMinute)) },
    )

    /** One spoken turn. Blocking: call it off the event loop. */
    fun turn(chat: TutorChat, install: String, ip: String, request: TutorVoiceRequest, patronCode: String?): VoiceResult {
        val pass = chat.passId(patronCode)
        val limits = if (pass != null) passLimits else limits
        val who = pass ?: install
        fun refused(status: Int, code: String, message: String, counted: Boolean = false): VoiceResult.Refused {
            val left = limits.allowance(who).takeIf { counted }
            return VoiceResult.Refused(
                status,
                TutorError(message, code, left?.let { TutorAllowance(it.limit, it.remaining, 0, pass != null, it.resetsAt) }),
            )
        }
        limits.refusal(who, ip)?.let { return refused(429, it, "No cloud voice left today", true) }
        val began = System.nanoTime()
        fun ms() = (System.nanoTime() - began) / 1_000_000
        var heardAt = 0L
        var heard = ""
        if (request.audioBase64.isNotEmpty()) {
            val wav = runCatching { Base64.getDecoder().decode(request.audioBase64) }.getOrNull()
                ?: return refused(400, "bad_request", "audioBase64 is not base64")
            val seconds = wavSeconds(wav) ?: return refused(400, "bad_request", "The audio must be a 16 kHz mono 16-bit WAV")
            if (seconds > config.maxSeconds) return refused(413, "too_long", "The recording is too long")
            if (!LANGUAGE.matches(request.course)) return refused(400, "bad_request", "Unknown course")
            val listener = config.listener(request.listener) ?: return refused(400, "bad_request", "Unknown listener")
            val transcript = try {
                speech.transcribe(listener.model, wav, request.course)
            } catch (e: ModelFailure) {
                logger.warn { "tutor voice: ${listener.model} failed to listen (${e.message})" }
                return if (e.quota) {
                    refused(429, "voice_resting", "The cloud voice is resting", true)
                } else {
                    refused(502, "voice_unavailable", "The cloud voice is unavailable", true)
                }
            }
            limits.spend(who, ip, transcript.costUsd ?: (seconds / 60.0 * listener.usdPerMinute))
            heard = transcript.text
            if (heard.isBlank()) return refused(422, "not_heard", "Nothing was heard", true)
            heardAt = ms()
        }
        val asked = TutorChatRequest(request.course, request.native, request.unit, request.history, heard.take(chat.config.maxMessageChars), request.goals)
        val answer = when (val result = chat.chat(install, ip, asked, patronCode, voice = true)) {
            is TutorResult.Ok -> result.response
            is TutorResult.Refused -> return VoiceResult.Refused(result.status, result.error)
            is TutorResult.Patron -> error("a chat never answers a patron code")
        }
        val answeredAt = ms()
        val chosen = config.voice(request.course, request.voice)
        val voiceError = when {
            chosen == null -> "voice_unsupported"
            limits.refusal(who, ip) != null -> "voice_resting"
            else -> null
        }
        val voice = chosen.takeIf { voiceError == null }
        // The speech endpoint answers audio and no cost, so this is metered here: characters at the listed price.
        // Charged before it speaks, so the allowance sent with the text is right; a voice that fails gives it back.
        val cost = voice?.let { answer.reply.length * it.usdPerMillionChars / 1_000_000 } ?: 0.0
        limits.spend(who, ip, cost)
        fun speak(): InputStream? {
            if (voice == null) return null
            val asking = System.nanoTime()
            val audio = try {
                speech.speak(voice.model, voice.voice, answer.reply)
            } catch (e: ModelFailure) {
                logger.warn { "tutor voice: ${voice.model} failed to speak (${e.message})" }
                limits.spend(who, ip, -cost)
                null
            }
            // The three waits of a spoken turn, to keep it conversational: hearing, the tutor's text, the voice starting.
            logger.info { "tutor voice turn: heard in $heardAt ms, answered in ${answeredAt - heardAt} ms, voice ${voice.id} started in ${(System.nanoTime() - asking) / 1_000_000} ms" }
            return audio
        }
        return VoiceResult.Ok(TutorVoiceTurn(heard, answer, voice?.id, voiceError, limits.allowance(who)), ::speak)
    }

    private companion object {
        val LANGUAGE = Regex("^[a-z]{2}$")
    }
}

/** The length of a 16 kHz mono 16-bit WAV as the app records it (`Wav.pcm16Mono` in :shared), or null for anything else. */
internal fun wavSeconds(wav: ByteArray): Double? {
    fun int(at: Int, bytes: Int) = (0 until bytes).sumOf { (wav[at + it].toInt() and 0xFF) shl (8 * it) }
    if (wav.size <= 44 || String(wav, 0, 4, Charsets.US_ASCII) != "RIFF" || String(wav, 8, 4, Charsets.US_ASCII) != "WAVE") return null
    if (int(20, 2) != 1 || int(22, 2) != 1 || int(24, 4) != 16_000 || int(34, 2) != 16) return null
    return (wav.size - 44) / 32_000.0
}
