package com.glosso.app.tutor

import com.glosso.app.PassPurchase
import com.glosso.app.api.GlossoApi
import io.ktor.client.request.parameter
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.HttpStatement
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import io.ktor.utils.io.readLine
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray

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

/**
 * A whole spoken turn. The text comes first and goes to [onTurn] at once; the answer is the reply's
 * audio (MP3), empty when the voice could not speak or was cut off: the turn stands all the same.
 */
suspend fun GlossoApi.tutorVoice(request: TutorVoiceRequest, patron: String?, onTurn: (TutorVoiceTurn) -> Unit): TutorAnswer<ByteArray> =
    tutorStream({ tutorRequest(HttpMethod.Post, "/voice", patron) { json(TutorJson.encodeToString(request)) } }) { response ->
        val body = response.bodyAsChannel()
        onTurn(TutorJson.decodeFromString(body.readLine() ?: error("No turn")))
        try {
            body.readBuffer().readByteArray()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ByteArray(0)
        }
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

/** One text of the tutor the learner flags. No device id and no other line of the conversation is kept with it. */
suspend fun GlossoApi.tutorReport(request: TutorReportRequest): TutorAnswer<Unit> =
    tutorAnswer({ tutorCall(HttpMethod.Post, "/report") { json(TutorJson.encodeToString(request)) } }) {}

/** Turns a pass paid on Google Play into the Pro code. */
suspend fun GlossoApi.redeemPass(purchase: PassPurchase): TutorAnswer<PassRedeemed> =
    tutorAnswer({
        tutorCall(HttpMethod.Post, "/patron/play") {
            json(TutorJson.encodeToString(PassRedeemRequest(purchase.productId, purchase.purchaseToken)))
        }
    }) { TutorJson.decodeFromString(it.bodyAsText()) }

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
    return answerOf(response, read)
}

/** [tutorAnswer] for an answer that is read as it arrives, not once it is all here. */
private suspend fun <T> tutorStream(call: suspend () -> HttpStatement, read: suspend (HttpResponse) -> T): TutorAnswer<T> = try {
    call().execute { answerOf(it, read) }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    TutorAnswer.Refused(TutorProblem.OFFLINE)
}

private suspend fun <T> answerOf(response: HttpResponse, read: suspend (HttpResponse) -> T): TutorAnswer<T> = try {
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
