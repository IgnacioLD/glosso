package com.glosso.app.tutor

import com.glosso.engine.safety.fitForAllAges
import com.glosso.app.api.defaultHttpEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okio.ByteString.Companion.encodeUtf8
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/*
 * The learner's own OpenRouter key (docs/TUTOR-CHAT-CONTRACT.md, section 8): the phone asks
 * OpenRouter itself, with the instructions of `GET /v1/tutor/prompt`, exactly as the server
 * would. The Glosso server sees neither the conversation nor the key, and nothing here logs.
 */

/** The models tried, in order: the ones the server uses for its own paid turns (contract, section 4). */
internal val OWN_KEY_MODELS = listOf("google/gemma-4-26b-a4b-it", "google/gemma-4-31b-it", "deepseek/deepseek-v4.1-flash")

/** The server sends only the newest lines upstream; so does the phone. */
private const val HISTORY_LINES = 16

/** The tutor turn this request asks for: one more than the tutor has already spoken. */
internal fun turnNumber(history: List<TutorLine>): Int = history.count { it.role == "tutor" } + 1

/** The chat completion that asks [model] for the next tutor turn, built as the server builds its own. */
internal fun ownKeyRequest(model: String, prompt: TutorPrompt, history: List<TutorLine>, message: String): JsonObject = buildJsonObject {
    put("model", model)
    putJsonArray("messages") {
        fun say(role: String, content: String) = addJsonObject {
            put("role", role)
            put("content", content)
        }
        say("system", prompt.system)
        for (line in history.takeLast(HISTORY_LINES)) {
            // The tutor's own lines go back in the shape it must answer in.
            if (line.role == "tutor") say("assistant", buildJsonObject { put("reply", line.text) }.toString()) else say("user", line.text)
        }
        say("user", message.ifBlank { prompt.opening })
        if (turnNumber(history) >= prompt.maxTurns) say("system", prompt.closing)
    }
    put("max_tokens", prompt.maxOutputTokens)
    put("temperature", 0.6)
    // Only providers that neither keep the text nor train on it, as the Glosso server asks.
    putJsonObject("provider") { put("data_collection", "deny") }
    putJsonObject("reasoning") { put("enabled", false) }
}

/**
 * The tutor turn in a chat completion [body], or null when the model did not answer one. The
 * model writes one JSON object, sometimes inside a code fence and sometimes with keys missing.
 */
internal fun parseOwnKeyTurn(body: String, prompt: TutorPrompt, history: List<TutorLine>, message: String): TutorTurn? {
    val answer = runCatching { TutorJson.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
    val content = (((answer["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject)
        ?.get("content").text() ?: return null
    val start = content.indexOf('{')
    val end = content.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    val reply = runCatching { TutorJson.parseToJsonElement(content.substring(start, end + 1)) as? JsonObject }.getOrNull() ?: return null
    val turn = turnNumber(history)
    val done = (reply["done"] as? JsonPrimitive)?.content == "true" || turn >= prompt.maxTurns
    return TutorTurn(
        reply = reply["reply"].text()?.takeIf(::fitForAllAges) ?: return null,
        correction = reply["correction"].text()?.takeIf(::fitForAllAges).takeIf { message.isNotBlank() },
        done = done,
        didWell = reply["did_well"].text()?.takeIf(::fitForAllAges).takeIf { done },
        workOn = reply["work_on"].text()?.takeIf(::fitForAllAges).takeIf { done },
        passed = (reply["passed"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()?.takeIf { done },
        turn = turn,
        maxTurns = prompt.maxTurns,
    )
}

private fun Any?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

/** What an OpenRouter status means for the learner: 401 is the key, 402 the credit, 429 the pace. */
internal fun openRouterProblem(status: Int): TutorProblem = when (status) {
    401, 403 -> TutorProblem.KEY_REJECTED
    402 -> TutorProblem.NO_CREDIT
    429 -> TutorProblem.SLOW_DOWN
    else -> TutorProblem.UNAVAILABLE
}

/** A key as OpenRouter writes them; anything else is not sent anywhere. */
fun looksLikeOpenRouterKey(text: String): Boolean = Regex("sk-or-[A-Za-z0-9_-]{16,200}").matches(text.trim())

/** A new PKCE verifier: 64 characters from the system's secure random source ([Uuid.random]). */
@OptIn(ExperimentalUuidApi::class)
fun newSignInVerifier(): String = Uuid.random().toHexString() + Uuid.random().toHexString()

/**
 * The page where the learner lets OpenRouter make a key for Glosso (OAuth with PKCE,
 * openrouter.ai/docs/use-cases/oauth-pkce, read 2026-12-21). No `callback_url`: OpenRouter then
 * shows the code for the learner to copy, which needs no link back into the app. The limit and
 * the expiration are only what the page starts with; the learner changes them there.
 */
fun signInUrl(verifier: String): String =
    "https://openrouter.ai/auth?code_challenge=${verifier.encodeUtf8().sha256().base64Url().trimEnd('=')}" +
        "&code_challenge_method=S256&key_label=Glosso&limit=5&expiration=90-days"

/** OpenRouter, called from the phone with the learner's key. Its client shares nothing with the Glosso one: no device id, no client key. */
class OpenRouter(engine: HttpClientEngine? = null, private val base: String = "https://openrouter.ai/api/v1") {

    private val client by lazy {
        HttpClient(engine ?: defaultHttpEngine()) {
            install(HttpTimeout) {
                connectTimeoutMillis = 10_000
                requestTimeoutMillis = 20_000
                socketTimeoutMillis = 20_000
            }
        }
    }

    /** One tutor turn paid by [key]. A model that fails for a reason that is not the key gives way to the next. */
    suspend fun turn(key: String, prompt: TutorPrompt, history: List<TutorLine>, message: String): TutorAnswer<TutorTurn> {
        var problem = TutorProblem.UNAVAILABLE
        for (model in OWN_KEY_MODELS) {
            val response = try {
                client.post("$base/chat/completions") {
                    header(HttpHeaders.Authorization, "Bearer $key")
                    contentType(ContentType.Application.Json)
                    setBody(ownKeyRequest(model, prompt, history, message).toString())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return TutorAnswer.Refused(TutorProblem.OFFLINE)
            }
            if (response.status.isSuccess()) {
                parseOwnKeyTurn(response.bodyAsText(), prompt, history, message)?.let { return TutorAnswer.Ok(it) }
                continue
            }
            problem = openRouterProblem(response.status.value)
            if (problem == TutorProblem.KEY_REJECTED || problem == TutorProblem.NO_CREDIT) break
        }
        return TutorAnswer.Refused(problem)
    }

    /** Exchanges the [code] OpenRouter showed the learner for a key of theirs, or null when it is wrong, used or older than ten minutes. */
    suspend fun exchange(code: String, verifier: String): String? {
        val response = try {
            client.post("$base/auth/keys") {
                contentType(ContentType.Application.Json)
                setBody(
                    buildJsonObject {
                        put("code", code.trim())
                        put("code_verifier", verifier)
                        put("code_challenge_method", "S256")
                    }.toString(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        if (!response.status.isSuccess()) return null
        val body = response.bodyAsText()
        return runCatching { (TutorJson.parseToJsonElement(body) as? JsonObject)?.get("key").text() }.getOrNull()
    }
}
