package com.glosso.app.api

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The browser sign-in and sync calls as the server defines them, and how this
 * app reads a server from before them: the production one, until it is deployed.
 */
class GlossoApiSyncTest {

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun api(session: String? = "session-1", requests: MutableList<HttpRequestData> = mutableListOf(), reply: (HttpRequestData) -> Pair<HttpStatusCode, String>): GlossoApi {
        val engine = MockEngine { request ->
            requests += request
            val (status, body) = reply(request)
            respond(body, status, json)
        }
        return GlossoApi({ "http://test" }, engine, null, AssetVersionStore.None, "", { "device-9" }, { false }, AppContentScope, session = { session })
    }

    @Test
    fun `the session goes on the account and sync calls and on nothing else`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        val api = api(requests = requests) { request ->
            HttpStatusCode.OK to when {
                request.url.encodedPath.endsWith("/sync") -> """{"records":{"course.progress":{"version":4,"body":"x"}},"versions":{},"conflicts":{}}"""
                request.url.encodedPath.endsWith("/providers") -> """{"providers":[{"id":"codeberg","name":"Codeberg"}]}"""
                else -> """{"linkedAccounts":["google"]}"""
            }
        }

        assertEquals(mapOf("course.progress" to RemoteRecord(4, "x")), api.syncPull())
        api.syncPush(mapOf("course.progress" to RecordPush(4, "y")))
        api.me()
        api.deleteAccount()
        assertEquals(listOf(SignInProvider("codeberg", "Codeberg")), api.signInProviders())
        runCatching { api.googleSignInNonce() }

        val bearer = requests.associate { "${it.method.value} ${it.url.encodedPath}" to it.headers[HttpHeaders.Authorization] }
        assertEquals("Bearer session-1", bearer["GET /v1/sync"])
        assertEquals("Bearer session-1", bearer["POST /v1/sync"])
        assertEquals("Bearer session-1", bearer["GET /v1/me"])
        assertEquals("Bearer session-1", bearer["DELETE /v1/account"])
        assertNull(bearer["GET /v1/auth/providers"])
        assertNull(bearer["POST /v1/auth/google/nonce"])
        val pushed = (requests.first { it.method.value == "POST" && it.url.encodedPath == "/v1/sync" }.body as TextContent).text
        assertTrue(pushed, pushed.contains(""""course.progress":{"base":4,"body":"y"}"""))
    }

    @Test
    fun `signed out, no call carries a session`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        val api = api(session = null, requests = requests) { HttpStatusCode.OK to """{"linkedAccounts":[]}""" }

        api.me()
        api.deleteAccount()

        assertTrue(requests.none { HttpHeaders.Authorization in it.headers })
    }

    @Test
    fun `a browser sign-in sends the challenge and return address, then the code and verifier`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        val api = api(requests = requests) { request ->
            HttpStatusCode.OK to if (request.url.encodedPath.endsWith("/start")) """{"url":"https://id.example/authorize?state=s"}""" else """{"linkedAccounts":["codeberg"],"session":"fresh"}"""
        }

        assertEquals("https://id.example/authorize?state=s", api.startBrowserSignIn("codeberg", "challenge-1", "me.shirobyte42.glosso:/signin"))
        val signedIn = api.finishBrowserSignIn("code-1", "verifier-1")

        assertEquals(listOf("/v1/auth/oidc/codeberg/start", "/v1/auth/oidc/finish"), requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.headers["X-Device-Id"] == "device-9" })
        assertEquals("""{"challenge":"challenge-1","returnTo":"me.shirobyte42.glosso:/signin"}""", (requests[0].body as TextContent).text)
        assertEquals("""{"code":"code-1","verifier":"verifier-1"}""", (requests[1].body as TextContent).text)
        assertEquals("fresh", signedIn.session)
    }

    @Test
    fun `a server from before sync signs in without a session and has no providers or sync`() = runTest {
        val api = api(session = null) { request ->
            // What production answers today: the Google sign-in it knows, 404 for the rest.
            if (request.url.encodedPath == "/v1/auth/google") HttpStatusCode.OK to """{"linkedAccounts":["google"]}"""
            else HttpStatusCode.NotFound to "404 page not found"
        }

        val signedIn = api.signInWithGoogle("token")

        assertEquals(listOf("google"), signedIn.linkedAccounts)
        assertNull(signedIn.session)
        assertEquals(404, (runCatching { api.signInProviders() }.exceptionOrNull() as? ApiStatusException)?.status)
        assertEquals(404, (runCatching { api.syncPull() }.exceptionOrNull() as? ApiStatusException)?.status)
        assertEquals(404, (runCatching { api.syncPush(emptyMap()) }.exceptionOrNull() as? ApiStatusException)?.status)
    }

    @Test
    fun `a session the server no longer knows is a 401 the sync can act on`() = runTest {
        val api = api { HttpStatusCode.Unauthorized to """{"error":"Not signed in"}""" }

        assertEquals(401, (runCatching { api.syncPull() }.exceptionOrNull() as? ApiStatusException)?.status)
    }
}
