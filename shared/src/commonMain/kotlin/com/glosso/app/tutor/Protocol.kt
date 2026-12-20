package com.glosso.app.tutor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.io.encoding.Base64

/*
 * The Cartesia Managed Agents call protocol over its WebSocket, ported from
 * Glossaria (app/shared/.../tutor/call/Protocol.kt): JSON messages, the audio as
 * base64 PCM 16-bit mono at SAMPLE_RATE both ways.
 */

/** What the call server sends. */
sealed interface ServerEvent {
    data object Ready : ServerEvent
    class Audio(val pcm: ByteArray) : ServerEvent
    data object ClearAudio : ServerEvent
    data class TurnStarted(val tutor: Boolean) : ServerEvent
    data class TurnEnded(val tutor: Boolean, val text: String) : ServerEvent
    data class ToolCall(val id: String, val name: String, val parameters: JsonObject, val expectsResponse: Boolean) : ServerEvent
    data class Error(val fatal: Boolean, val message: String) : ServerEvent
    data object Other : ServerEvent
}

private val json = Json { ignoreUnknownKeys = true }

fun parseEvent(text: String): ServerEvent {
    val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return ServerEvent.Other
    fun str(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun bool(key: String) = (o[key] as? JsonPrimitive)?.booleanOrNull == true
    return when (str("type")) {
        "session_ready" -> ServerEvent.Ready
        "audio_output" -> runCatching { ServerEvent.Audio(Base64.decode(str("audio"))) }.getOrDefault(ServerEvent.Other)
        "audio_output_clear" -> ServerEvent.ClearAudio
        "turn_started" -> ServerEvent.TurnStarted(str("role") == "assistant")
        "turn_ended" -> ServerEvent.TurnEnded(str("role") == "assistant", str("text").trim())
        "client_tool_call" -> ServerEvent.ToolCall(str("tool_call_id"), str("tool_name"), parameters(o["parameters"]), bool("expects_response"))
        "error" -> ServerEvent.Error(bool("fatal"), str("message"))
        else -> ServerEvent.Other
    }
}

/** Tool parameters arrive as an object or as a JSON string holding one. */
private fun parameters(value: JsonElement?): JsonObject = when (value) {
    is JsonObject -> value
    is JsonPrimitive -> value.contentOrNull?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: JsonObject(emptyMap())
    else -> JsonObject(emptyMap())
}

fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

val SESSION_CREATE: String = buildJsonObject {
    put("type", "session_create")
    putJsonObject("audio") {
        put("input_format", "pcm_16000")
        put("output_delivery", "as_available")
        put("continuous_input", true)
    }
}.toString()

fun audioInput(pcm: ByteArray): String = buildJsonObject {
    put("type", "audio_input")
    put("audio", Base64.encode(pcm))
}.toString()

fun toolResult(id: String): String = buildJsonObject {
    put("type", "client_tool_result")
    put("tool_call_id", id)
    put("result", "saved")
}.toString()
