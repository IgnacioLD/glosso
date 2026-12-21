package com.glosso.server.product

import com.glosso.server.api.ErrorResponse
import com.glosso.server.api.OidcFinishRequest
import com.glosso.server.api.OidcStartRequest
import com.glosso.server.api.OidcStartResponse
import com.glosso.server.api.SignInProviderDto
import com.glosso.server.api.SignInProvidersResponse
import com.glosso.server.api.SignInResponse
import com.glosso.server.api.SyncPullResponse
import com.glosso.server.api.SyncPushRequest
import com.glosso.server.api.SyncPushResponse
import com.glosso.server.api.SyncRecordDto
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The session of a signed-in device: `Authorization: Bearer <token>`. */
fun ApplicationCall.sessionOrNull(): String? =
    request.headers[HttpHeaders.Authorization]?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
        ?.takeIf { it.isNotEmpty() }

private fun ApplicationCall.deviceIdOrNull(): String? =
    request.headers["X-Device-Id"]?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 }

fun SignInResult.SignedIn.toResponse(): SignInResponse = SignInResponse(me.linkedAccounts, session)

/** A record name: which state, and which format of it (`course.review.en`). */
private val RECORD_NAME = Regex("[a-z0-9][a-z0-9._-]{0,63}")

/** The whole review schedule of a course is about 80 KB; this leaves it room to grow threefold. */
const val MAX_SYNC_BODY = 256 * 1024
private const val MAX_PUSH_RECORDS = 16

/**
 * Browser sign-in with an OpenID Connect provider, sign-out, and the synced
 * state of a signed-in learner (docs/GOOGLE-SIGNIN.md). Every sync call is
 * authorised by the session alone: the account is the one the session was
 * issued for, so no request can name another account's records.
 */
fun Route.syncRoutes(accounts: AccountService?, sync: SyncStore?, oidc: OidcSignIn?) {
    // Reads that change no account: the budget of the other product reads.
    rateLimit(RateLimitName("product")) {
        get("/auth/providers") {
            call.respond(SignInProvidersResponse(oidc?.takeIf { accounts != null }?.providers.orEmpty().map { (id, name) -> SignInProviderDto(id, name) }))
        }

        // The browser, back from the provider. It carries no device id: the state is the link to the flow.
        get("/auth/oidc/{provider}/callback") {
            val state = call.request.queryParameters["state"].orEmpty()
            val next = oidc?.let { withContext(Dispatchers.IO) { it.callback(call.parameters["provider"].orEmpty(), state, call.request.queryParameters["code"]) } }
                ?: return@get call.respondText("This sign-in link is no longer valid. Go back to Glosso and try again.", status = HttpStatusCode.BadRequest)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            if (next.startsWith("http")) call.respondRedirect(next) else call.respondText(returnPage(next), ContentType.Text.Html)
        }
    }

    rateLimit(RateLimitName("account")) {
        post("/auth/oidc/{provider}/start") {
            if (accounts == null || oidc == null) return@post call.unavailable("Sign-in is not configured")
            val deviceId = call.deviceIdOrNull() ?: return@post call.badRequest("X-Device-Id is required")
            val request = runCatching { call.receive<OidcStartRequest>() }.getOrNull()
                ?: return@post call.badRequest("A challenge and a return address are required")
            val url = try {
                withContext(Dispatchers.IO) { oidc.start(call.parameters["provider"].orEmpty(), deviceId, request.challenge, request.returnTo) }
            } catch (e: Exception) {
                return@post call.unavailable("The sign-in provider cannot be reached")
            } ?: return@post call.badRequest("Unknown provider, challenge or return address")
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(OidcStartResponse(url))
        }

        post("/auth/oidc/finish") {
            if (accounts == null || oidc == null) return@post call.unavailable("Sign-in is not configured")
            val deviceId = call.deviceIdOrNull() ?: return@post call.badRequest("X-Device-Id is required")
            val request = runCatching { call.receive<OidcFinishRequest>() }.getOrNull()
                ?: return@post call.badRequest("A code and a verifier are required")
            val identity = oidc.finish(request.code, request.verifier, deviceId)
                ?: return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("Invalid sign-in"))
            call.response.header(HttpHeaders.CacheControl, "no-store")
            when (val result = withContext(Dispatchers.IO) { accounts.signIn(identity, deviceId) }) {
                is SignInResult.SignedIn -> call.respond(result.toResponse())
                SignInResult.InvalidToken -> call.respond(HttpStatusCode.Unauthorized, ErrorResponse("Invalid sign-in"))
                SignInResult.Conflict -> call.respond(HttpStatusCode.Conflict, ErrorResponse("This device is linked to another account of this provider"))
            }
        }

        // Sign out: this device's session ends; the account and the other devices stay.
        delete("/session") {
            val session = call.sessionOrNull()
            if (accounts != null && session != null) withContext(Dispatchers.IO) { accounts.signOut(session, call.deviceIdOrNull()) }
            call.respond(HttpStatusCode.NoContent)
        }
    }

    rateLimit(RateLimitName("sync")) {
        get("/sync") {
            if (accounts == null || sync == null) return@get call.unavailable("Sync is not configured")
            val records = withContext(Dispatchers.IO) { accounts.sessionUser(call.sessionOrNull())?.let(sync::records) }
                ?: return@get call.respond(HttpStatusCode.Unauthorized, ErrorResponse("Not signed in"))
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(SyncPullResponse(records.mapValues { SyncRecordDto(it.value.version, it.value.body) }))
        }

        post("/sync") {
            if (accounts == null || sync == null) return@post call.unavailable("Sync is not configured")
            // Before the body is read: a stranger does not get to upload a megabyte.
            val user = withContext(Dispatchers.IO) { accounts.sessionUser(call.sessionOrNull()) }
                ?: return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("Not signed in"))
            val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (declared == null || declared > MAX_PUSH_RECORDS.toLong() * MAX_SYNC_BODY) {
                return@post call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("Request body is too large"))
            }
            val request = runCatching { call.receive<SyncPushRequest>() }.getOrNull()
                ?: return@post call.badRequest("Invalid sync body")
            if (request.records.size > MAX_PUSH_RECORDS || request.records.any { (name, record) -> !RECORD_NAME.matches(name) || record.base < 0 }) {
                return@post call.badRequest("At most $MAX_PUSH_RECORDS records, each with a valid name")
            }
            if (request.records.values.any { it.body.length > MAX_SYNC_BODY }) {
                return@post call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("A record is at most $MAX_SYNC_BODY characters"))
            }
            val results = withContext(Dispatchers.IO) {
                request.records.mapValues { (name, record) -> sync.put(user, name, record.base, record.body, Instant.now()) }
            }
            if (results.values.any { it is SyncPut.TooMany }) {
                return@post call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("An account holds at most ${SyncStore.MAX_RECORDS} records"))
            }
            call.respond(
                SyncPushResponse(
                    versions = results.mapNotNull { (name, put) -> (put as? SyncPut.Stored)?.let { name to it.version } }.toMap(),
                    conflicts = results.mapNotNull { (name, put) ->
                        (put as? SyncPut.Conflict)?.let { name to SyncRecordDto(it.current.version, it.current.body) }
                    }.toMap(),
                ),
            )
        }
    }
}

private suspend fun ApplicationCall.unavailable(message: String) = respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(message))

private suspend fun ApplicationCall.badRequest(message: String) = respond(HttpStatusCode.BadRequest, ErrorResponse(message))

/**
 * The page that hands the browser back to the app. A browser may refuse to
 * leave for an app on its own, so the link is also there to tap. No script:
 * the API's content security policy allows none.
 */
private fun returnPage(appUrl: String): String {
    val href = appUrl.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
    return """
        <!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
        <meta http-equiv="refresh" content="0;url=$href"><title>Glosso</title>
        <style>body{font:17px/1.5 system-ui,sans-serif;margin:20vh auto;max-width:22em;padding:0 24px;text-align:center;background:#f4f4f6;color:#0b0b0e}
        a{display:inline-block;margin-top:16px;padding:12px 28px;border-radius:24px;background:#3d51e0;color:#fff;text-decoration:none}
        @media(prefers-color-scheme:dark){body{background:#0b0b0e;color:#f4f4f6}}</style></head>
        <body><p>✓</p><a href="$href">Glosso</a></body></html>
    """.trimIndent()
}
