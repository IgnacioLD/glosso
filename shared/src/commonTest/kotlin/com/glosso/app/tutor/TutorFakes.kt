package com.glosso.app.tutor

import com.glosso.app.api.AssetVersionStore
import com.glosso.app.api.ContentScope
import com.glosso.app.api.GlossoApi
import com.glosso.app.platform.KeyValueStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf

internal class MemoryStore : KeyValueStore {
    val values = mutableMapOf<String, Any>()
    override fun getString(key: String): String? = values[key] as? String
    override fun getBoolean(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
    override fun contains(key: String): Boolean = key in values
    override fun edit(commit: Boolean, block: KeyValueStore.Editor.() -> Unit) {
        object : KeyValueStore.Editor {
            override fun putString(key: String, value: String) { values[key] = value }
            override fun putBoolean(key: String, value: Boolean) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
            override fun clear() = values.clear()
        }.block()
    }
}

/** A [TutorStore] on a fresh [MemoryStore], with a wrapping a test can see through. */
internal fun freshTutorStore(seal: (String) -> String? = { "sealed:$it" }): MemoryStore {
    val store = MemoryStore()
    TutorStore.today = { 20_000 }
    TutorStore.use(store, seal) { it.removePrefix("sealed:").takeIf { _ -> it.startsWith("sealed:") } }
    return store
}

internal val JSON = headersOf(HttpHeaders.ContentType, "application/json")

internal fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK): HttpResponseData = respond(body, status, JSON)

/** A Glosso client that sends a device id, as the app's does, over [handler]. */
internal fun glossoApi(seen: MutableList<HttpRequestData> = mutableListOf(), handler: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): GlossoApi {
    val scope = object : ContentScope {
        override val language = "en"
        override val accent = "en-GB"
        override val authoredAccent = "en-GB"
        override val uiLanguage = "es"
    }
    val engine = MockEngine { request ->
        seen += request
        handler(request)
    }
    return GlossoApi({ "http://glosso.test" }, engine, null, AssetVersionStore.None, "client-key", { "device-1" }, { false }, scope)
}

internal const val STATUS = """{"allowance":{"limit":24,"remaining":23,"canEarn":12,"patron":false,"resetsAt":1797897600},
    "maxTurns":12,"maxMessageChars":400,"patronUntil":null,
    "cloudVoice":{"allowance":{"limit":20000,"remaining":20000,"resetsAt":1797897600},"maxSeconds":20,
      "voices":[{"id":"microsoft/mai-voice-2.1-flash|en-GB-Emily","language":"en","costPer1000Chars":15000,"costly":true},
                {"id":"hexgrad/kokoro-82m|bf_emma","language":"en","costPer1000Chars":990,"costly":false}],
      "listeners":[{"id":"openai/whisper-large-v3-turbo","costPerMinute":200},{"id":"elevenlabs/scribe-v2","costPerMinute":3700}]}}"""

/** The first part of a spoken turn: the JSON in one line, as the server writes it. */
internal fun String.oneLine() = replace("\n", "") + "\n"

internal fun turnJson(reply: String, correction: String? = null, done: Boolean = false, remaining: Int = 22): String =
    """{"reply":"$reply","correction":${correction?.let { "\"$it\"" }},"done":$done,"didWell":${if (done) "\"Saludaste bien.\"" else "null"},
        "workOn":${if (done) "\"El verbo to be.\"" else "null"},"turn":1,"maxTurns":12,
        "allowance":{"limit":24,"remaining":$remaining,"canEarn":12,"patron":false,"resetsAt":1797897600}}"""

internal const val PROMPT = """{"system":"You are Nina.","opening":"(Start the scene.)","closing":"This is your last turn.",
    "maxTurns":3,"maxMessageChars":400,"maxOutputTokens":300}"""
