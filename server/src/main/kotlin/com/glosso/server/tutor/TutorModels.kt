package com.glosso.server.tutor

import com.glosso.engine.safety.fitForAllAges
import com.glosso.server.tts.HttpTransport
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger("TutorModels")
private val json = Json { ignoreUnknownKeys = true; isLenient = true }

/** One chat message sent upstream: [role] is `system`, `user` or `assistant`. */
data class ChatMessage(val role: String, val content: String)

/** A model's answer; [costUsd] is what the API says it charged, null when it does not say. */
data class Completion(val text: String, val costUsd: Double?)

/** A model could not answer; [quota] when it is out of quota, rate limited or out of credit. */
class ModelFailure(val quota: Boolean, message: String) : Exception(message)

/** The seam to the model provider, so tests route without a network. Blocking. */
fun interface ChatModel {
    fun complete(model: String, messages: List<ChatMessage>, maxTokens: Int): Completion
}

/**
 * OpenRouter's chat completions API. [dataCollection] `deny` keeps a request away
 * from providers that store prompts or may train on them; the request carries
 * nothing that identifies the learner or the installation.
 */
class OpenRouterChat(
    private val apiKey: String,
    private val transport: HttpTransport,
    private val dataCollection: String = "deny",
    private val base: String = "https://openrouter.ai/api/v1",
) : ChatModel {
    override fun complete(model: String, messages: List<ChatMessage>, maxTokens: Int): Completion {
        val body = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                for (message in messages) addJsonObject {
                    put("role", message.role)
                    put("content", message.content)
                }
            }
            put("max_tokens", maxTokens)
            put("temperature", 0.6)
            putJsonObject("provider") { put("data_collection", dataCollection) }
            // Thinking spends the output cap and the seconds of a spoken turn; models that cannot turn it off answer 400 and are skipped.
            putJsonObject("reasoning") { put("enabled", false) }
        }
        val response = try {
            transport.send(
                HttpTransport.Request(
                    "POST",
                    "$base/chat/completions",
                    mapOf("Authorization" to "Bearer $apiKey", "Content-Type" to "application/json"),
                    body.toString().toByteArray(),
                ),
            )
        } catch (e: Exception) {
            throw ModelFailure(quota = false, "transport: ${e.javaClass.simpleName}")
        }
        // 402 is "no credit" (a negative balance blocks free models too), 429 a rate or daily limit, and
        // 404 "no endpoint matches your data policy": in all three the model is not ours to use for now.
        if (response.status !in 200..299) {
            throw ModelFailure(quota = response.status in setOf(402, 404, 429), "http ${response.status}")
        }
        val answer = runCatching { json.parseToJsonElement(response.bodyText()) as? JsonObject }.getOrNull()
            ?: throw ModelFailure(quota = false, "not json")
        // A failure while generating arrives as 200 with an error object.
        (answer["error"] as? JsonObject)?.let { error ->
            // Only the number is kept: nothing an upstream writes is ever repeated in a log or an answer.
            val code = (error["code"] as? JsonPrimitive)?.content?.toIntOrNull()
            throw ModelFailure(quota = code in setOf(402, 404, 429), "error $code")
        }
        val text = (((answer["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject)
            ?.string("content")?.takeIf { it.isNotBlank() }
            ?: throw ModelFailure(quota = false, "no content")
        val cost = ((answer["usage"] as? JsonObject)?.get("cost") as? JsonPrimitive)?.doubleOrNull
        return Completion(text, cost)
    }
}

/** The tutor's turn as the model wrote it. */
data class TutorReply(
    val reply: String,
    val correction: String?,
    val done: Boolean,
    val didWell: String?,
    val workOn: String?,
    /** Whether every goal of the mission was met; null while it goes on or when the model did not say. */
    val passed: Boolean? = null,
)

/** The JSON object a model answered with, or null when it is not one or has no reply. */
fun parseTutorReply(text: String): TutorReply? {
    val start = text.indexOf('{')
    val end = text.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    val body = runCatching { json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject }.getOrNull()
        ?: return null
    fun text(key: String): String? = body.string(key)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }?.take(MAX_FIELD)
    // The turn stands without a remark no learner should read; without its reply it does not.
    fun aside(key: String): String? = text(key)?.takeIf(::fitForAllAges)
    val reply = text("reply") ?: return null
    return TutorReply(
        reply = reply,
        correction = aside("correction"),
        done = (body["done"] as? JsonPrimitive)?.booleanOrNull ?: false,
        didWell = aside("did_well"),
        workOn = aside("work_on"),
        passed = (body["passed"] as? JsonPrimitive)?.booleanOrNull,
    )
}

private const val MAX_FIELD = 600

/** Counted when a paid model answers without saying what it cost, so an unknown price can never be free. */
const val UNKNOWN_COST_USD = 0.002

sealed interface RouteOutcome {
    data class Answered(val reply: TutorReply, val model: String) : RouteOutcome

    /** Every model is out of quota or over budget: nothing more today. */
    data object Resting : RouteOutcome

    /** The models failed for another reason: worth trying again soon. */
    data object Unavailable : RouteOutcome
}

/** The models a turn may use, in order (true marks a paid one), with the budget its paid calls draw from. */
class Lane(val models: List<Pair<String, Boolean>>, val budgetLeft: () -> Boolean, val spend: (Double) -> Unit)

/**
 * Picks the model for a turn: a lane's models in order, the paid ones while their
 * budget lasts. A model that fails is skipped for this request and for a while after
 * ([quotaCooldownMs] when it was out of quota, [errorCooldownMs] otherwise).
 */
class ModelRouter(
    private val model: ChatModel,
    private val maxTokens: Int,
    private val quotaCooldownMs: Long,
    private val errorCooldownMs: Long = 60_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Cooling(val until: Long, val quota: Boolean)

    private val cooling = ConcurrentHashMap<String, Cooling>()

    private fun cooling(id: String): Cooling? = cooling[id]?.takeIf { it.until > now() }

    fun reply(messages: List<ChatMessage>, lane: Lane): RouteOutcome {
        val began = now()
        for ((id, paid) in lane.models) {
            if (cooling(id) != null) continue
            if (paid && !lane.budgetLeft()) break
            if (now() - began > PATIENCE_MS) break
            val started = now()
            val completion = try {
                model.complete(id, messages, maxTokens)
            } catch (e: ModelFailure) {
                cooling[id] = Cooling(now() + if (e.quota) quotaCooldownMs else errorCooldownMs, e.quota)
                logger.warn { "tutor model $id failed (${e.message}) after ${now() - started} ms" }
                continue
            }
            lane.spend(completion.costUsd ?: if (paid) UNKNOWN_COST_USD else 0.0)
            val reply = parseTutorReply(completion.text)
            if (reply == null) {
                logger.warn { "tutor model $id answered without the reply object" }
                continue
            }
            if (!fitForAllAges(reply.reply)) {
                logger.warn { "tutor model $id wrote a reply unfit for all ages" }
                continue
            }
            logger.info { "tutor turn by $id in ${now() - started} ms, cost ${completion.costUsd ?: "unknown"}" }
            return RouteOutcome.Answered(reply, id)
        }
        val freeOut = lane.models.filter { !it.second }.all { cooling(it.first)?.quota == true }
        val paidOut = !lane.budgetLeft() || lane.models.filter { it.second }.all { cooling(it.first)?.quota == true }
        return if (freeOut && paidOut) RouteOutcome.Resting else RouteOutcome.Unavailable
    }

    private companion object {
        /** No new model is tried this long after the turn began, so a bad hour cannot keep the learner waiting. */
        const val PATIENCE_MS = 20_000L
    }
}
