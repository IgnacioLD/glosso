package com.glosso.server.tutor

import com.glosso.server.tts.JdkHttpTransport
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** One earlier line of the conversation: [role] is `tutor` or `learner`, nothing else. */
@Serializable
data class TutorTurn(val role: String, val text: String)

/**
 * `POST /v1/tutor/chat`. There is no field for instructions: the server writes the
 * prompt from the course files of [unit]. [goals] is how many of today's goals the
 * app says the learner has done; it can only raise the allowance up to the ceiling.
 */
@Serializable
data class TutorChatRequest(
    val course: String,
    val native: String,
    val unit: String,
    val history: List<TutorTurn> = emptyList(),
    /** The learner's new line; empty only to make the tutor open the scene. */
    val message: String = "",
    val goals: Int = 0,
)

/** Today's tutor turns for this installation (or patron code); the day is UTC. */
@Serializable
data class TutorAllowance(
    val limit: Int,
    val remaining: Int,
    /** Turns the learner can still unlock today by doing the goals. */
    val canEarn: Int,
    val patron: Boolean,
    /** Epoch seconds of the next reset. */
    val resetsAt: Long,
)

@Serializable
data class TutorChatResponse(
    val reply: String,
    val correction: String?,
    val done: Boolean,
    val didWell: String?,
    val workOn: String?,
    /** Set once [done]: every goal met (true) or not (false); null when the model did not say. */
    val passed: Boolean? = null,
    val turn: Int,
    val maxTurns: Int,
    val allowance: TutorAllowance,
)

/** `GET /v1/tutor`: whether the tutor is on for this installation and what the app must respect. */
@Serializable
data class TutorStatus(
    val allowance: TutorAllowance,
    val maxTurns: Int,
    val maxMessageChars: Int,
    /** The last day (ISO date, UTC) the patron code sent with the request is valid, else null. */
    val patronUntil: String?,
    /** The cloud voice and its choices, or null when it is off. */
    val cloudVoice: CloudVoiceStatus? = null,
)

/** Every tutor refusal: [code] is for the app, [error] for a log. */
@Serializable
data class TutorError(val error: String, val code: String, val allowance: TutorAllowance? = null)

/** Every number that bounds the tutor, with the environment variable that sets it. */
data class TutorConfig(
    /** `GLOSSO_TUTOR_FREE_MODELS`: tried first, in order. */
    val freeModels: List<String> = listOf(
        "google/gemma-4-31b-it:free",
        "google/gemma-4-26b-a4b-it:free",
        "nvidia/nemotron-3.5-super-vl:free",
    ),
    /** `GLOSSO_TUTOR_PAID_MODELS`: used when the free ones are out, while the paid budget lasts. */
    val paidModels: List<String> = listOf("google/gemma-4-26b-a4b-it", "google/gemma-4-31b-it", "deepseek/deepseek-v4.1-flash"),
    /** `GLOSSO_TUTOR_PATRON_MODELS`: what a patron code talks to. */
    val patronModels: List<String> = listOf("anthropic/claude-haiku-5.5", "google/gemini-3.1-flash-lite", "google/gemma-4-31b-it"),
    /** `GLOSSO_TUTOR_TURNS_BASE`: turns per installation per day for everyone. */
    val turnsBase: Int = 12,
    /** `GLOSSO_TUTOR_TURNS_PER_GOAL`: turns each goal done today adds. */
    val turnsPerGoal: Int = 12,
    /** `GLOSSO_TUTOR_GOALS`: how many goals a day count. */
    val goals: Int = 2,
    /** `GLOSSO_TUTOR_TURNS_CEILING`: per installation per day, whatever the app claims. */
    val turnsCeiling: Int = 36,
    /** `GLOSSO_TUTOR_TURNS_PER_IP`: per address per day. */
    val turnsPerIp: Int = 150,
    /** `GLOSSO_TUTOR_TURNS_GLOBAL`: every installation together per day. */
    val turnsGlobal: Int = 3000,
    /** `GLOSSO_TUTOR_PAID_USD_PER_DAY`: paid models stop for the day at this spend. */
    val paidUsdPerDay: Double = 0.30,
    /** `GLOSSO_TUTOR_PATRON_TURNS`: turns per patron code per day. */
    val patronTurns: Int = 60,
    /** `GLOSSO_TUTOR_PATRON_USD_PER_DAY`: all patrons together stop at this spend. */
    val patronUsdPerDay: Double = 0.30,
    /** `GLOSSO_TUTOR_PATRON_PRODUCTS`: the Play products that are patron passes, and the days each gives. */
    val patronProducts: Map<String, Int> = mapOf("patron_month" to 30, "patron_year" to 365),
    /** `GLOSSO_TUTOR_MISSION_TURNS`: tutor turns in one conversation. */
    val missionTurns: Int = 12,
    /** `GLOSSO_TUTOR_MAX_MESSAGE_CHARS`: the longest learner line. */
    val maxMessageChars: Int = 400,
    /** `GLOSSO_TUTOR_HISTORY_MESSAGES`: earlier lines sent upstream, newest kept. */
    val historyMessages: Int = 16,
    /** `GLOSSO_TUTOR_MAX_OUTPUT_TOKENS`: the cap on a model's answer. */
    val maxOutputTokens: Int = 300,
    /** `GLOSSO_TUTOR_COOLDOWN_SECONDS`: how long a model out of quota is left alone. */
    val cooldownSeconds: Long = 900,
) {
    /** The allowance for an installation that claims [goalsDone] goals: never above the ceiling. */
    fun limitFor(goalsDone: Int): Int =
        minOf(turnsBase + goalsDone.coerceIn(0, goals) * turnsPerGoal, turnsCeiling)

    companion object {
        fun fromEnv(env: (String) -> String?): TutorConfig {
            val d = TutorConfig()
            fun int(name: String, default: Int) = env(name)?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: default
            fun usd(name: String, default: Double) = env(name)?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: default
            // An empty variable counts as unset (docker compose injects ""); a budget of 0 is how a list is switched off.
            fun models(name: String, default: List<String>) =
                env(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() } ?: default
            return TutorConfig(
                freeModels = models("GLOSSO_TUTOR_FREE_MODELS", d.freeModels),
                paidModels = models("GLOSSO_TUTOR_PAID_MODELS", d.paidModels),
                patronModels = models("GLOSSO_TUTOR_PATRON_MODELS", d.patronModels),
                turnsBase = int("GLOSSO_TUTOR_TURNS_BASE", d.turnsBase),
                turnsPerGoal = int("GLOSSO_TUTOR_TURNS_PER_GOAL", d.turnsPerGoal),
                goals = int("GLOSSO_TUTOR_GOALS", d.goals),
                turnsCeiling = int("GLOSSO_TUTOR_TURNS_CEILING", d.turnsCeiling),
                turnsPerIp = int("GLOSSO_TUTOR_TURNS_PER_IP", d.turnsPerIp),
                turnsGlobal = int("GLOSSO_TUTOR_TURNS_GLOBAL", d.turnsGlobal),
                paidUsdPerDay = usd("GLOSSO_TUTOR_PAID_USD_PER_DAY", d.paidUsdPerDay),
                patronTurns = int("GLOSSO_TUTOR_PATRON_TURNS", d.patronTurns),
                patronUsdPerDay = usd("GLOSSO_TUTOR_PATRON_USD_PER_DAY", d.patronUsdPerDay),
                patronProducts = env("GLOSSO_TUTOR_PATRON_PRODUCTS")?.split(',')
                    ?.mapNotNull { e -> e.substringAfter('=', "").trim().toIntOrNull()?.takeIf { it in 1..3660 }?.let { e.substringBefore('=').trim() to it } }
                    ?.toMap()?.takeIf { it.isNotEmpty() } ?: d.patronProducts,
                missionTurns = int("GLOSSO_TUTOR_MISSION_TURNS", d.missionTurns).coerceAtLeast(2),
                maxMessageChars = int("GLOSSO_TUTOR_MAX_MESSAGE_CHARS", d.maxMessageChars),
                historyMessages = int("GLOSSO_TUTOR_HISTORY_MESSAGES", d.historyMessages),
                maxOutputTokens = int("GLOSSO_TUTOR_MAX_OUTPUT_TOKENS", d.maxOutputTokens),
                cooldownSeconds = int("GLOSSO_TUTOR_COOLDOWN_SECONDS", d.cooldownSeconds.toInt()).toLong(),
            )
        }
    }
}

/**
 * The day's counters: turns per installation, per address and in all, the paid
 * spend, and the same for patrons, kept apart so neither pool can eat the other.
 * The day is UTC. Nothing else about the tutor is kept anywhere.
 * shortcut: in memory, so a restart starts the day again; cap the key's spend at OpenRouter too, and move to PostgreSQL if restarts are abused.
 */
class TutorLimits(
    private val config: TutorConfig,
    private val today: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) },
) {
    private var day: LocalDate? = null
    private val installs = HashMap<String, Int>()
    private val ips = HashMap<String, Int>()
    private val patrons = HashMap<String, Int>()
    private var total = 0
    private var paidUsd = 0.0
    private var patronUsd = 0.0

    private fun roll() {
        val now = today()
        if (now == day) return
        day = now
        installs.clear()
        ips.clear()
        patrons.clear()
        total = 0
        paidUsd = 0.0
        patronUsd = 0.0
    }

    /** Counts a turn for [install] from [ip], or returns why not: `tutor_resting`, `ip_limit` or `install_limit`. */
    @Synchronized
    fun take(install: String, ip: String, goalsDone: Int): String? {
        roll()
        return when {
            total >= config.turnsGlobal -> "tutor_resting"
            (ips[ip] ?: 0) >= config.turnsPerIp -> "ip_limit"
            (installs[install] ?: 0) >= config.limitFor(goalsDone) -> "install_limit"
            else -> {
                installs.merge(install, 1, Int::plus)
                ips.merge(ip, 1, Int::plus)
                total++
                null
            }
        }
    }

    /** Gives back a turn [take] counted, when no model answered it. */
    @Synchronized
    fun refund(install: String, ip: String) {
        roll()
        installs.computeIfPresent(install) { _, n -> (n - 1).takeIf { it > 0 } }
        ips.computeIfPresent(ip) { _, n -> (n - 1).takeIf { it > 0 } }
        if (total > 0) total--
    }

    /** Counts a turn for the patron code [id]; false when the code's day or the patron budget is used up. */
    @Synchronized
    fun takePatron(id: String): Boolean {
        roll()
        if ((patrons[id] ?: 0) >= config.patronTurns || patronUsd >= config.patronUsdPerDay) return false
        patrons.merge(id, 1, Int::plus)
        return true
    }

    @Synchronized
    fun refundPatron(id: String) {
        roll()
        patrons.computeIfPresent(id) { _, n -> (n - 1).takeIf { it > 0 } }
    }

    @Synchronized
    fun budgetLeft(patron: Boolean): Boolean {
        roll()
        return if (patron) patronUsd < config.patronUsdPerDay else paidUsd < config.paidUsdPerDay
    }

    @Synchronized
    fun spend(usd: Double, patron: Boolean) {
        roll()
        if (patron) patronUsd += usd else paidUsd += usd
    }

    @Synchronized
    fun allowance(install: String, goalsDone: Int): TutorAllowance {
        roll()
        val limit = config.limitFor(goalsDone)
        return TutorAllowance(
            limit = limit,
            remaining = (limit - (installs[install] ?: 0)).coerceAtLeast(0),
            canEarn = config.limitFor(config.goals) - limit,
            patron = false,
            resetsAt = resetsAt(),
        )
    }

    /** The patron code's own allowance, or null when it has no turn left today. */
    @Synchronized
    fun patronAllowance(id: String): TutorAllowance? {
        roll()
        val left = config.patronTurns - (patrons[id] ?: 0)
        if (left <= 0 || patronUsd >= config.patronUsdPerDay) return null
        return TutorAllowance(config.patronTurns, left, canEarn = 0, patron = true, resetsAt = resetsAt())
    }

    private fun resetsAt(): Long = day!!.plusDays(1).atStartOfDay().toEpochSecond(ZoneOffset.UTC)
}

/**
 * Patron codes the owner hands to supporters: `GLOSSO-<id>-<last day>-<signature>`,
 * signed with `GLOSSO_TUTOR_PATRON_SECRET`. Nothing is stored: a code proves itself,
 * ends on its last day, and its daily turns are counted per code, so a shared code
 * shares one allowance.
 */
class PatronCodes(secret: ByteArray, private val revoked: Set<String> = emptySet()) {
    init {
        require(secret.size >= 32) { "GLOSSO_TUTOR_PATRON_SECRET must be at least 32 bytes" }
    }

    private val key = SecretKeySpec(secret, "HmacSHA256")

    /** A new code valid through [lastDay]. The same [seed] always gives the same code, so a purchase cannot be turned into two. */
    fun issue(lastDay: LocalDate, seed: String? = null): String {
        val bytes = seed?.let { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).copyOf(5) }
            ?: ByteArray(5).also { SecureRandom().nextBytes(it) }
        val id = bytes.joinToString("") { "%02X".format(it) }
        return "GLOSSO-$id-${lastDay.toEpochDay()}-${sign(id, lastDay.toEpochDay().toString())}"
    }

    /** The code's id and last day when [code] is ours, not revoked and not past it on [today]; else null. */
    fun verify(code: String, today: LocalDate): Pair<String, LocalDate>? {
        val parts = code.trim().uppercase().split('-')
        if (parts.size != 4 || parts[0] != "GLOSSO" || parts[1] in revoked) return null
        val lastDay = parts[2].toLongOrNull()?.takeIf { it in 0..100_000 }?.let(LocalDate::ofEpochDay) ?: return null
        if (!MessageDigest.isEqual(sign(parts[1], parts[2]).toByteArray(), parts[3].toByteArray())) return null
        return if (today.isAfter(lastDay)) null else parts[1] to lastDay
    }

    private fun sign(id: String, day: String): String =
        Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal("$id\n$day".toByteArray())
            .take(8).joinToString("") { "%02X".format(it) }
}

/** What a tutor call answers: the body and the HTTP status the route sends. */
sealed interface TutorResult {
    data class Ok(val response: TutorChatResponse) : TutorResult
    data class Refused(val status: Int, val error: TutorError) : TutorResult
    data class Patron(val response: PlayRedeemResponse) : TutorResult
}

/**
 * The conversation tutor: one conversation is the speaking mission of one course
 * unit. The server only ever sees and returns text (the phone does the listening
 * and the speaking), keeps no conversation, and sends upstream nothing but the
 * prompt and the lines of this conversation.
 */
class TutorChat(
    val config: TutorConfig,
    private val assetsDir: File,
    val limits: TutorLimits,
    private val router: ModelRouter,
    val patronCodes: PatronCodes? = null,
    private val today: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) },
    private val play: PlayVerifier? = null,
    val voice: TutorVoice? = null,
) {
    private val textLane = Lane(
        config.freeModels.map { it to false } + config.paidModels.map { it to true },
        budgetLeft = { limits.budgetLeft(patron = false) },
        spend = { limits.spend(it, patron = false) },
    )
    private val patronLane = Lane(
        config.patronModels.map { it to true },
        budgetLeft = { limits.budgetLeft(patron = true) },
        spend = { limits.spend(it, patron = true) },
    )

    /** A spoken turn's text model is paid from the voice budget, and is a fast paid one: a free model that fails slowly is wrong for a conversation. */
    private fun voiceLane(install: String, ip: String): Lane {
        val cloud = voice ?: return textLane
        return Lane(
            cloud.config.textModels.map { it to true },
            budgetLeft = { cloud.limits.refusal(install, ip) == null },
            spend = { cloud.limits.spend(install, ip, it) },
        )
    }

    private fun patron(code: String?): Pair<String, LocalDate>? = code?.let { patronCodes?.verify(it, today()) }

    /** The pass behind a patron code that is valid today, else null. */
    fun passId(code: String?): String? = patron(code)?.first

    fun status(install: String, goalsDone: Int, patronCode: String?): TutorStatus {
        val patron = patron(patronCode)
        return TutorStatus(
            allowance = patron?.let { limits.patronAllowance(it.first) } ?: limits.allowance(install, goalsDone),
            maxTurns = config.missionTurns,
            maxMessageChars = config.maxMessageChars,
            patronUntil = patron?.second?.toString(),
            cloudVoice = voice?.status(install, patron?.first),
        )
    }

    /** One tutor turn. Blocking: call it off the event loop. */
    fun chat(install: String, ip: String, request: TutorChatRequest, patronCode: String? = null, voice: Boolean = false): TutorResult {
        invalid(request)?.let { return refused(400, "bad_request", it) }
        val mission = loadMission(assetsDir, request.course, request.native, request.unit)
            ?: return refused(404, "unknown_unit", "No such unit")
        val turn = request.history.count { it.role == "tutor" } + 1
        val last = turn >= config.missionTurns
        val messages = buildList {
            add(ChatMessage("system", tutorSystemPrompt(mission, config.missionTurns)))
            for (line in request.history.takeLast(config.historyMessages)) {
                // The tutor's own lines go back in the shape it must answer in.
                if (line.role == "tutor") {
                    add(ChatMessage("assistant", buildJsonObject { put("reply", line.text) }.toString()))
                } else {
                    add(ChatMessage("user", line.text))
                }
            }
            add(ChatMessage("user", request.message.ifBlank { OPENING_CUE }))
            if (last) add(ChatMessage("system", CLOSING_CUE))
        }

        fun ok(reply: TutorReply, allowance: TutorAllowance): TutorResult {
            val done = reply.done || last
            return TutorResult.Ok(
                TutorChatResponse(
                    reply = reply.reply,
                    correction = reply.correction.takeIf { request.message.isNotBlank() },
                    done = done,
                    didWell = reply.didWell.takeIf { done },
                    workOn = reply.workOn.takeIf { done },
                    passed = reply.passed.takeIf { done },
                    turn = turn,
                    maxTurns = config.missionTurns,
                    allowance = allowance,
                ),
            )
        }

        val patronId = patron(patronCode)?.first
        if (patronId != null && limits.takePatron(patronId)) {
            val outcome = router.reply(messages, patronLane)
            if (outcome is RouteOutcome.Answered) {
                val left = limits.patronAllowance(patronId) ?: limits.allowance(install, request.goals)
                return ok(outcome.reply, left)
            }
            // The patron models are down or their budget is spent: the turn falls back to the free pool.
            limits.refundPatron(patronId)
        }
        limits.take(install, ip, request.goals)?.let { code ->
            return refused(429, code, "No tutor turns left", limits.allowance(install, request.goals))
        }
        val lane = if (voice) voiceLane(install, ip) else textLane
        return when (val outcome = router.reply(messages, lane)) {
            is RouteOutcome.Answered -> ok(outcome.reply, limits.allowance(install, request.goals))
            RouteOutcome.Resting -> {
                limits.refund(install, ip)
                refused(429, "tutor_resting", "The tutor is resting until tomorrow", limits.allowance(install, request.goals))
            }
            RouteOutcome.Unavailable -> {
                limits.refund(install, ip)
                refused(502, "tutor_unavailable", "The tutor is unavailable", limits.allowance(install, request.goals))
            }
        }
    }

    /**
     * `POST /v1/tutor/patron/play`: turns a Google Play purchase of a patron pass into a patron code.
     * Google is asked every time and nothing is stored: the code's id comes from the purchase
     * token and its last day from the purchase date, so presenting a purchase again changes nothing.
     */
    fun redeemPlay(request: PlayRedeemRequest): TutorResult {
        val codes = patronCodes
        val verifier = play
        if (codes == null || verifier == null) return refused(503, "patron_off", "Patron passes are not configured")
        val days = config.patronProducts[request.productId] ?: return refused(400, "bad_request", "Unknown product")
        if (request.purchaseToken.isBlank() || request.purchaseToken.length > 2000) return refused(400, "bad_request", "Bad purchase token")
        val purchase = try {
            verifier.purchase(request.productId, request.purchaseToken)
        } catch (e: Exception) {
            return refused(502, "store_unavailable", "Google Play could not be asked")
        } ?: return refused(403, "purchase_invalid", "Google Play does not know this purchase")
        if (purchase.state == PlayPurchase.PENDING) return refused(409, "purchase_pending", "The payment is not complete yet")
        if (purchase.state != PlayPurchase.PURCHASED) return refused(403, "purchase_invalid", "The purchase was cancelled or refunded")
        val lastDay = java.time.Instant.ofEpochMilli(purchase.purchasedAtMillis).atZone(ZoneOffset.UTC).toLocalDate().plusDays(days.toLong())
        if (today().isAfter(lastDay)) return refused(410, "purchase_expired", "This pass has ended")
        return TutorResult.Patron(PlayRedeemResponse(codes.issue(lastDay, seed = request.purchaseToken), lastDay.toString()))
    }

    private fun invalid(request: TutorChatRequest): String? = when {
        request.message.length > config.maxMessageChars -> "message is too long"
        request.history.size > MAX_HISTORY -> "history is too long"
        request.history.any { it.role != "tutor" && it.role != "learner" } -> "history roles are tutor or learner"
        request.history.any { it.text.isBlank() || it.text.length > MAX_HISTORY_CHARS } -> "a history line is empty or too long"
        request.message.isBlank() && request.history.isNotEmpty() -> "message is required"
        else -> null
    }

    private fun refused(status: Int, code: String, message: String, allowance: TutorAllowance? = null) =
        TutorResult.Refused(status, TutorError(message, code, allowance))

    companion object {
        const val MAX_HISTORY = 40
        const val MAX_HISTORY_CHARS = 800

        /**
         * Production: on when `GLOSSO_TUTOR_CHAT=1` and `OPENROUTER_API_KEY` are set, else null
         * (the routes answer 503 `tutor_off`). Patrons need `GLOSSO_TUTOR_PATRON=1` and `GLOSSO_TUTOR_PATRON_SECRET`
         * too, and the cloud voice `GLOSSO_TUTOR_VOICE=1`: each is off, and can spend nothing, until then.
         */
        fun fromEnv(assetsDir: File, env: (String) -> String? = System::getenv): TutorChat? {
            if (env("GLOSSO_TUTOR_CHAT")?.trim()?.lowercase() !in setOf("1", "true", "on")) return null
            val key = env("OPENROUTER_API_KEY")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val config = TutorConfig.fromEnv(env)
            val limits = TutorLimits(config)
            val timeout = env("GLOSSO_TUTOR_TIMEOUT_SECONDS")?.trim()?.toLongOrNull()?.coerceIn(2, 60) ?: 15
            val dataCollection = if (env("GLOSSO_TUTOR_DATA_COLLECTION")?.trim() == "allow") "allow" else "deny"
            val model = OpenRouterChat(key, JdkHttpTransport(Duration.ofSeconds(timeout)), dataCollection)
            val router = ModelRouter(model, config.maxOutputTokens, quotaCooldownMs = config.cooldownSeconds * 1000)
            val on = setOf("1", "true", "on")
            val patronOn = env("GLOSSO_TUTOR_PATRON")?.trim()?.lowercase() in on
            val patrons = env("GLOSSO_TUTOR_PATRON_SECRET")?.takeIf { patronOn && it.toByteArray().size >= 32 }?.let { secret ->
                PatronCodes(
                    secret.toByteArray(),
                    env("GLOSSO_TUTOR_PATRON_REVOKED").orEmpty().split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet(),
                )
            }
            val voice = if (env("GLOSSO_TUTOR_VOICE")?.trim()?.lowercase() in on) {
                val voiceConfig = VoiceConfig.fromEnv(env)
                TutorVoice(voiceConfig, OpenRouterSpeech(key, Duration.ofSeconds(timeout), dataCollection), VoiceLimits(voiceConfig))
            } else {
                null
            }
            val play = if (patrons != null) GooglePlayVerifier.fromEnv(env) else null
            return TutorChat(config, assetsDir, limits, router, patrons, play = play, voice = voice)
        }
    }
}

/** The tutor's instructions for a unit, without any model call; served whether or not the server's own tutor is on. */
fun tutorPrompt(assetsDir: File, config: TutorConfig, course: String, native: String, unit: String): TutorPrompt? {
    val mission = loadMission(assetsDir, course, native, unit) ?: return null
    return TutorPrompt(
        system = tutorSystemPrompt(mission, config.missionTurns),
        opening = OPENING_CUE,
        closing = CLOSING_CUE,
        maxTurns = config.missionTurns,
        maxMessageChars = config.maxMessageChars,
        maxOutputTokens = config.maxOutputTokens,
    )
}
