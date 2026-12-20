package com.glosso.server.tutor

import com.glosso.server.tts.HttpTransport
import io.github.oshai.kotlinlogging.KotlinLogging
import com.glosso.server.tts.JdkHttpTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset

/** The course levels the placement call can start at, easiest first. */
val PLACEMENT_LEVELS = listOf("A1", "A2", "B1", "B2", "C1")

/** What `POST /v1/tutor/placement` answers: where the app opens the call's WebSocket. */
@Serializable
data class PlacementSession(
    val url: String,
    val token: String,
    @SerialName("cartesia_version") val cartesiaVersion: String,
    @SerialName("max_seconds") val maxSeconds: Int,
)

/** The start level, and how many of the test's [asked] questions the learner [skipped] ("I don't know"). */
@Serializable
data class PlacementRequest(val level: String, val skipped: Int = 0, val asked: Int = 0)

@Serializable
data class PlacementAvailability(val available: Boolean)

/**
 * Daily budgets of placement calls, since every call costs Cartesia time: per
 * install, per IP (an install id is the client's word) and for the whole server.
 * The day is UTC.
 * shortcut: in memory, so a restart resets the counts; move to PostgreSQL if one server restart a day is abused.
 */
class PlacementLimits(
    private val perInstall: Int,
    private val perIp: Int,
    private val global: Int,
    private val today: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) },
) {
    private var day: LocalDate? = null
    private val installs = HashMap<String, Int>()
    private val ips = HashMap<String, Int>()
    private var total = 0

    /** Why a call for [install] from [ip] would be refused now, or null when it is allowed. */
    @Synchronized
    fun refusal(install: String, ip: String): String? {
        val now = today()
        if (now != day) {
            day = now
            installs.clear()
            ips.clear()
            total = 0
        }
        return when {
            total >= global -> "daily_cap"
            (installs[install] ?: 0) >= perInstall -> "install_limit"
            (ips[ip] ?: 0) >= perIp -> "ip_limit"
            else -> null
        }
    }

    /** Counts a call when allowed; returns the refusal otherwise. */
    @Synchronized
    fun take(install: String, ip: String): String? {
        refusal(install, ip)?.let { return it }
        installs.merge(install, 1, Int::plus)
        ips.merge(ip, 1, Int::plus)
        total++
        return null
    }

    companion object {
        fun fromEnv(env: (String) -> String? = System::getenv) = PlacementLimits(
            perInstall = env("GLOSSO_TUTOR_PER_INSTALL")?.toIntOrNull() ?: 2,
            perIp = env("GLOSSO_TUTOR_PER_IP")?.toIntOrNull() ?: 6,
            global = env("GLOSSO_TUTOR_DAILY_CAP")?.toIntOrNull() ?: 50,
        )
    }
}

/** How the server follows a call to its end and deletes it; short in tests. */
data class CleanupTiming(
    val pollMs: Long = 15_000,
    val settleMs: Long = 5_000,
    /** How long to wait for the recording to exist before deleting anyway (a call that never connected has none). */
    val recordingWaitMs: Long = 90_000,
    val deleteAttempts: Int = 5,
    /** Past this a call is given up on as ended (Cartesia's token lets a call connect for four minutes). */
    val giveUpMs: Long = 15 * 60_000,
)

private val logger = KotlinLogging.logger("PlacementTutor")

/** Cartesia refused or failed a request; the route answers 502. */
class TutorUpstreamException(message: String) : Exception(message)

/**
 * The placement conversation at the end of the level test, on Cartesia Managed
 * Agents: the English tutor agent Glossaria uses ("Glosso Tutor EN"), with this
 * call's prompt as a per-session override. The key stays here; the app gets a
 * single-use token. A call is cancelled at Cartesia after [maxSeconds] (plus the
 * time to connect), whatever the app does.
 */
class PlacementTutor(
    private val apiKey: String,
    val limits: PlacementLimits,
    private val scope: CoroutineScope,
    private val transport: HttpTransport = JdkHttpTransport(Duration.ofSeconds(15)),
    val maxSeconds: Int = MAX_SECONDS,
    private val agentName: String = AGENT_NAME,
    private val base: String = "https://api.cartesia.ai",
    private val timing: CleanupTiming = CleanupTiming(),
) {
    @Volatile
    private var agentId: String? = null

    /** Opens a session at [level] (one of [PLACEMENT_LEVELS]); blocking, call it off the event loop. */
    fun start(level: String, skipped: Int = 0, asked: Int = 0): PlacementSession {
        val agent = agentId ?: findAgent().also { agentId = it }
        val body = buildJsonObject {
            putJsonObject("config_overrides") {
                put("instructions", placementPrompt(level, skipped, asked))
                put("initial_message", GREETINGS.getValue(level))
            }
        }
        val response = send("POST", "/v1/agents/websocket/$agent/sessions", body.toString())
        if (response.status == 404) agentId = null
        if (response.status !in 200..299) throw TutorUpstreamException("session ${response.status}")
        val session = json.parseToJsonElement(response.bodyText()).jsonObject
        val url = session.string("url")
        val token = session.string("token")
        if (url == null || token == null) throw TutorUpstreamException("session without url or token")
        session.string("call_id")?.let { callId -> scope.launch { endAndForget(callId) } }
        return PlacementSession(url, token, CARTESIA_VERSION, maxSeconds)
    }

    /**
     * Ends the call at Cartesia at the hard limit if the app has not, and once it is
     * over deletes its recording, transcript and summary there (Cartesia keeps them
     * by default). The recording appears some seconds after the end, so the deletion
     * waits for it, then is checked and repeated until the audio is gone.
     */
    internal suspend fun endAndForget(callId: String) {
        val started = System.nanoTime()
        fun elapsedMs() = (System.nanoTime() - started) / 1_000_000
        var cancelled = false
        while (elapsedMs() < timing.giveUpMs) {
            delay(timing.pollMs)
            val status = runCatching { send("GET", "/agents/calls/$callId", null) }.getOrNull()
                ?.takeIf { it.status in 200..299 }
                ?.let { json.parseToJsonElement(it.bodyText()).jsonObject.string("status") }
            if (status == "completed" || status == "failed") break
            if (!cancelled && elapsedMs() >= (maxSeconds + CONNECT_GRACE_SECONDS) * 1000L) {
                cancelled = true
                // Fails with 400 when the call is already over.
                runCatching { send("POST", "/agents/calls/$callId/cancel", null) }
            }
        }
        fun audio() = runCatching { send("GET", "/agents/calls/$callId/audio", null).status }.getOrNull()
        // The recording is written some seconds after the end: deleting before it exists could leave it behind.
        val waitFrom = System.nanoTime()
        while (audio() != 200 && (System.nanoTime() - waitFrom) / 1_000_000 < timing.recordingWaitMs) delay(timing.settleMs)
        repeat(timing.deleteAttempts) {
            val deleted = runCatching { send("DELETE", "/agents/calls/$callId", null).status in 200..299 }.getOrDefault(false)
            delay(timing.settleMs)
            if (deleted && audio() == 404) return
        }
        logger.warn { "placement call $callId could not be deleted at Cartesia" }
    }

    private fun findAgent(): String {
        var cursor: String? = null
        do {
            val query = "limit=100" + (cursor?.let { "&starting_after=" + java.net.URLEncoder.encode(it, Charsets.UTF_8) } ?: "")
            val response = send("GET", "/v1/agents?$query", null)
            if (response.status !in 200..299) throw TutorUpstreamException("agents ${response.status}")
            val page = json.parseToJsonElement(response.bodyText()).jsonObject
            page["data"]?.jsonArray?.map { it.jsonObject }
                ?.firstOrNull { it.string("name") == agentName }
                ?.string("id")?.let { return it }
            cursor = if (page["has_more"]?.jsonPrimitive?.content == "true") page.string("next_page") else null
        } while (cursor != null)
        throw TutorUpstreamException("agent '$agentName' not found")
    }

    private fun send(method: String, path: String, body: String?): HttpTransport.Response = transport.send(
        HttpTransport.Request(
            method,
            base + path,
            buildMap {
                put("X-API-Key", apiKey)
                put("Cartesia-Version", CARTESIA_VERSION)
                if (body != null) put("Content-Type", "application/json")
            },
            body?.toByteArray(),
        ),
    )

    companion object {
        const val CARTESIA_VERSION = "2026-08-14"
        const val AGENT_NAME = "Glosso Tutor EN"

        /** The hard length of a placement call; the prompt aims at about three minutes. */
        const val MAX_SECONDS = 240

        /** Cartesia's token lets the app connect within four minutes; it connects in seconds. */
        const val CONNECT_GRACE_SECONDS = 60

        /** The tutor's first line at each level, the one fixed sentence of the call. */
        val GREETINGS = mapOf(
            "A1" to "Hello! I am your Glosso tutor. Let's talk a little. What is your name?",
            "A2" to "Hi! I'm your Glosso tutor. Let's chat for a few minutes. What did you do today?",
            "B1" to "Hi there, I'm your Glosso tutor! Let's have a quick chat. How has your week been so far?",
            "B2" to "Hi, I'm your Glosso tutor, nice to meet you! Let's have a quick chat. What have you been up to lately?",
            "C1" to "Hello, I'm your Glosso tutor, lovely to meet you. Let's have a quick chat. What's been keeping you busy recently?",
        )

        /**
         * Production: on when `GLOSSO_TUTOR_PLACEMENT=1` and `CARTESIA_API_KEY` is set, else null (the
         * routes answer 503). The switch is its own because the TTS pipeline already has the key.
         */
        fun fromEnv(scope: CoroutineScope, env: (String) -> String? = System::getenv): PlacementTutor? {
            if (env("GLOSSO_TUTOR_PLACEMENT")?.trim()?.lowercase() !in setOf("1", "true", "on")) return null
            val key = env("CARTESIA_API_KEY")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return PlacementTutor(key, PlacementLimits.fromEnv(env), scope)
        }
    }
}

/**
 * The placement prompt (resources/tutor/placement.md) for a call that starts at
 * [level], after a test where the learner skipped [skipped] of [asked] questions.
 */
fun placementPrompt(level: String, skipped: Int = 0, asked: Int = 0): String {
    require(level in PLACEMENT_LEVELS) { "unknown level $level" }
    val note = when {
        asked > 0 && skipped * 2 >= asked ->
            "But the learner answered \"I don't know\" to $skipped of its $asked questions, so that result " +
                "says little and may be far too low: treat it only as a place to start, and climb freely."
        skipped > 0 -> "The learner answered \"I don't know\" to $skipped of its $asked questions."
        else -> "The learner answered every question."
    }
    return PROMPT.replace("{{level}}", level).replace("{{test_note}}", note)
}

private val PROMPT: String by lazy {
    PlacementTutor::class.java.getResource("/tutor/placement.md")!!.readText()
}

private val json = Json { ignoreUnknownKeys = true }

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
