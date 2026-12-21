package com.glosso.app.tutor

import com.glosso.app.PassPurchase
import com.glosso.app.api.GlossoApi
import io.ktor.client.request.parameter
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import okio.ByteString.Companion.decodeBase64

/*
 * The tutor endpoints of the Glosso server (docs/TUTOR-CHAT-CONTRACT.md, section 3). Every call
 * answers a [TutorAnswer]: a refusal is something the screens show, never an exception.
 */

/** Whether the tutor is on, today's allowance and the cloud voice. [patron] is the Pro code, if any. */
suspend fun GlossoApi.tutorStatus(goals: Int, patron: String?): TutorAnswer<TutorStatus> =
    tutorAnswer({ tutorCall(HttpMethod.Get, "", patron) { parameter("goals", goals) } }) { TutorJson.decodeFromString(it.bodyAsText()) }

suspend fun GlossoApi.tutorChat(request: TutorChatRequest, patron: String?): TutorAnswer<TutorTurn> =
    tutorAnswer({ tutorCall(HttpMethod.Post, "/chat", patron) { json(TutorJson.encodeToString(request)) } }) {
        TutorJson.decodeFromString(it.bodyAsText())
    }

/** A whole spoken turn: the text comes in the `X-Tutor-Turn` header, the reply's audio in the body. */
suspend fun GlossoApi.tutorVoice(request: TutorVoiceRequest, patron: String?): TutorAnswer<VoiceReply> =
    tutorAnswer({ tutorCall(HttpMethod.Post, "/voice", patron) { json(TutorJson.encodeToString(request)) } }) { response ->
        // okio reads the URL-safe alphabet and a missing padding, which is how the server writes it.
        val turn = response.headers[TUTOR_TURN_HEADER]?.decodeBase64()?.utf8() ?: error("No $TUTOR_TURN_HEADER")
        VoiceReply(TutorJson.decodeFromString(turn), response.readRawBytes())
    }

/** The tutor's instructions for a unit, for a learner whose own key pays. Carries no conversation. */
suspend fun GlossoApi.tutorPrompt(course: String, native: String, unit: String): TutorAnswer<TutorPrompt> =
    tutorAnswer({
        tutorCall(HttpMethod.Get, "/prompt") {
            parameter("course", course)
            parameter("native", native)
            parameter("unit", unit)
        }
    }) { TutorJson.decodeFromString(it.bodyAsText()) }

/** Turns a pass paid on Google Play into the Pro code. */
suspend fun GlossoApi.redeemPass(purchase: PassPurchase): TutorAnswer<PassRedeemed> =
    tutorAnswer({
        tutorCall(HttpMethod.Post, "/patron/play") {
            json(TutorJson.encodeToString(PassRedeemRequest(purchase.productId, purchase.purchaseToken)))
        }
    }) { TutorJson.decodeFromString(it.bodyAsText()) }

private const val TUTOR_TURN_HEADER = "X-Tutor-Turn"

private fun io.ktor.client.request.HttpRequestBuilder.json(body: String) {
    contentType(ContentType.Application.Json)
    setBody(body)
}

/**
 * The answer of [call] read with [read], or why there is none. An answer that is not what the
 * contract says (a proxy's page, a captive portal) counts as the tutor being unavailable.
 */
internal suspend fun <T> tutorAnswer(call: suspend () -> HttpResponse, read: suspend (HttpResponse) -> T): TutorAnswer<T> {
    val response = try {
        call()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return TutorAnswer.Refused(TutorProblem.OFFLINE)
    }
    return try {
        if (response.status.isSuccess()) {
            TutorAnswer.Ok(read(response))
        } else {
            val body = response.bodyAsText()
            val error = runCatching { TutorJson.decodeFromString<TutorError>(body) }.getOrNull()
            TutorAnswer.Refused(tutorProblem(response.status.value, error?.code), error?.allowance)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        TutorAnswer.Refused(TutorProblem.UNAVAILABLE)
    }
}
