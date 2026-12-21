package com.glosso.server

import com.glosso.server.api.GoogleSignInRequest
import com.glosso.server.api.OidcFinishRequest
import com.glosso.server.api.OidcStartRequest
import com.glosso.server.api.SyncPushRecord
import com.glosso.server.api.SyncPushRequest
import com.glosso.server.generation.SchemaMigrator
import com.glosso.server.product.AccountSecret
import com.glosso.server.product.FakeOidcProvider
import com.glosso.server.product.GoogleTokens
import com.glosso.server.product.JdbcAccountStore
import com.glosso.server.product.JdbcSyncStore
import com.glosso.server.product.MAX_SYNC_BODY
import com.glosso.server.product.NimbusGoogleIdTokenVerifier
import com.glosso.server.product.OidcSignIn
import com.glosso.server.product.SyncStore
import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.nio.file.Files
import java.util.UUID
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Browser sign-in, sessions and synced state through HTTP, on the real JDBC
 * stores and a real PostgreSQL, with a local OpenID Connect provider standing
 * in for a real one. Every test uses device ids of its own: the database is shared.
 */
class SyncRouteTest {

    private val run = UUID.randomUUID().toString().take(8)
    private fun device(name: String) = "$name-$run"

    private fun ApplicationTestBuilder.app(withSync: Boolean = true, withOidc: Boolean = true): HttpClient {
        application {
            module(
                Files.createTempDirectory("glosso-sync-assets").toFile(),
                adminToken = null,
                analytics = null,
                accountStore = JdbcAccountStore(dataSource),
                accountSecret = secret,
                googleVerifier = googleVerifier,
                syncStore = JdbcSyncStore(dataSource).takeIf { withSync },
                oidc = oidc.takeIf { withOidc },
            )
        }
        return createClient { install(ContentNegotiation) { json() } }
    }

    private fun json(response: String): JsonObject = Json.parseToJsonElement(response).jsonObject

    /** The whole browser sign-in of [subject] on [deviceId]; the answer of the last call, `finish`. */
    private suspend fun signIn(
        client: HttpClient,
        deviceId: String,
        subject: String,
        finishDevice: String = deviceId,
        finishVerifier: String = VERIFIER,
    ): HttpResponse = finish(client, finishDevice, browser(client, deviceId, subject), finishVerifier)

    /** Start, the person signing in at the provider, and the browser's return: the one-time code for the app. */
    private suspend fun browser(client: HttpClient, deviceId: String, subject: String): String {
        val start = client.post("/v1/auth/oidc/fake/start") {
            header("X-Device-Id", deviceId)
            contentType(ContentType.Application.Json)
            setBody(OidcStartRequest(OidcSignIn.s256(VERIFIER), OidcSignIn.APP_RETURN))
        }
        assertEquals(HttpStatusCode.OK, start.status, start.bodyAsText())
        val url = json(start.bodyAsText()).getValue("url").jsonPrimitive.content
        val atProvider = java.net.http.HttpClient.newHttpClient()
            .send(HttpRequest.newBuilder(URI("$url&as=$subject")).build(), BodyHandlers.discarding())
        val callback = URI(atProvider.headers().firstValue("Location").get())
        assertTrue(callback.toString().startsWith("$PUBLIC/v1/auth/oidc/fake/callback"), callback.toString())
        val page = client.get("${callback.rawPath}?${callback.rawQuery}")
        assertEquals(HttpStatusCode.OK, page.status, page.bodyAsText())
        return assertNotNull(Regex("""href="me\.shirobyte42\.glosso:/signin\?code=([^"&]+)"""").find(page.bodyAsText()), page.bodyAsText())
            .groupValues[1]
    }

    private suspend fun finish(client: HttpClient, deviceId: String, code: String, verifier: String = VERIFIER) =
        client.post("/v1/auth/oidc/finish") {
            header("X-Device-Id", deviceId)
            contentType(ContentType.Application.Json)
            setBody(OidcFinishRequest(code, verifier))
        }

    private suspend fun session(client: HttpClient, deviceId: String, subject: String): String {
        val response = signIn(client, deviceId, subject)
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        return json(response.bodyAsText()).getValue("session").jsonPrimitive.content
    }

    private suspend fun pull(client: HttpClient, session: String?) =
        client.get("/v1/sync") { session?.let { header("Authorization", "Bearer $it") } }

    private suspend fun push(client: HttpClient, session: String?, vararg records: Pair<String, SyncPushRecord>) =
        client.post("/v1/sync") {
            session?.let { header("Authorization", "Bearer $it") }
            contentType(ContentType.Application.Json)
            setBody(SyncPushRequest(records.toMap()))
        }

    private suspend fun records(client: HttpClient, session: String): Map<String, Pair<Long, String>> {
        val response = pull(client, session)
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        return json(response.bodyAsText()).getValue("records").jsonObject.mapValues { (_, record) ->
            record.jsonObject.getValue("version").jsonPrimitive.long to record.jsonObject.getValue("body").jsonPrimitive.content
        }
    }

    private fun count(sql: String, vararg params: Any): Int = dataSource.connection.use { connection ->
        connection.prepareStatement(sql).use { statement ->
            params.forEachIndexed { i, value -> statement.setObject(i + 1, value) }
            statement.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }
    }

    @Test
    fun `the server lists its browser sign-ins`() = testApplication {
        val body = app().get("/v1/auth/providers").bodyAsText()
        val provider = json(body).getValue("providers").jsonArray.single().jsonObject
        assertEquals("fake", provider.getValue("id").jsonPrimitive.content)
        assertEquals("Fake ID", provider.getValue("name").jsonPrimitive.content)
    }

    @Test
    fun `a browser sign-in links the provider and stores only its opaque subject`() = testApplication {
        val client = app()
        val subject = "subject-$run"

        val response = signIn(client, device("phone"), subject)

        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val body = response.bodyAsText()
        assertEquals("fake", json(body).getValue("linkedAccounts").jsonArray.single().jsonPrimitive.content)
        assertEquals("no-store", response.headers["Cache-Control"])
        // The email the provider put in the ID token reaches neither the answer nor the database.
        assertTrue("learner@example.com" !in body, body)
        assertEquals(1, count("select count(*) from glosso.linked_accounts where provider = 'fake' and subject = ?", subject))
        val session = json(body).getValue("session").jsonPrimitive.content
        // Only the hash of the session is kept.
        assertEquals(0, count("select count(*) from glosso.account_sessions where token_hash = ?", session))
        assertEquals(emptyMap(), records(client, session))
    }

    @Test
    fun `only the device that started a sign-in, holding its verifier, can finish it, and once`() = testApplication {
        val client = app()
        val subject = "victim-$run"

        // A link started on the attacker's phone and opened by the victim signs nobody in elsewhere.
        assertEquals(HttpStatusCode.Unauthorized, signIn(client, device("attacker"), subject, finishDevice = device("other")).status)
        assertEquals(HttpStatusCode.Unauthorized, signIn(client, device("phone"), subject, finishVerifier = "w".repeat(43)).status)
        val code = browser(client, device("phone"), subject)
        assertEquals(HttpStatusCode.OK, finish(client, device("phone"), code).status)
        assertEquals(HttpStatusCode.Unauthorized, finish(client, device("phone"), code).status)
        assertEquals(HttpStatusCode.Unauthorized, finish(client, device("phone"), "made-up").status)
    }

    @Test
    fun `a sign-in only returns to the app or to the web app`() = testApplication {
        val client = app()
        suspend fun start(provider: String, returnTo: String, challenge: String = OidcSignIn.s256(VERIFIER)) =
            client.post("/v1/auth/oidc/$provider/start") {
                header("X-Device-Id", device("phone"))
                contentType(ContentType.Application.Json)
                setBody(OidcStartRequest(challenge, returnTo))
            }.status

        assertEquals(HttpStatusCode.OK, start("fake", "https://app.glosso.test/"))
        assertEquals(HttpStatusCode.BadRequest, start("fake", "https://evil.example/"))
        assertEquals(HttpStatusCode.BadRequest, start("fake", "https://app.glosso.test/?next=x"))
        assertEquals(HttpStatusCode.BadRequest, start("fake", "evil.app:/signin"))
        assertEquals(HttpStatusCode.BadRequest, start("nobody", OidcSignIn.APP_RETURN))
        assertEquals(HttpStatusCode.BadRequest, start("fake", OidcSignIn.APP_RETURN, challenge = "short"))
        // A callback nobody started has nowhere to go.
        assertEquals(HttpStatusCode.BadRequest, client.get("/v1/auth/oidc/fake/callback?state=unknown&code=x").status)
    }

    @Test
    fun `an ID token for another client is refused`() = testApplication {
        val client = app()
        provider.audience = "someone-else"
        try {
            val start = client.post("/v1/auth/oidc/fake/start") {
                header("X-Device-Id", device("phone"))
                contentType(ContentType.Application.Json)
                setBody(OidcStartRequest(OidcSignIn.s256(VERIFIER), "https://app.glosso.test/"))
            }
            val url = json(start.bodyAsText()).getValue("url").jsonPrimitive.content
            val callback = URI(
                java.net.http.HttpClient.newHttpClient()
                    .send(HttpRequest.newBuilder(URI("$url&as=x")).build(), BodyHandlers.discarding())
                    .headers().firstValue("Location").get(),
            )
            val back = createClient { followRedirects = false }.get("${callback.rawPath}?${callback.rawQuery}")
            assertEquals(HttpStatusCode.Found, back.status)
            assertEquals("https://app.glosso.test/?error=1", back.headers["Location"])
        } finally {
            provider.audience = provider.clientId
        }
    }

    @Test
    fun `records are stored by version and a stale write gets the current one back`() = testApplication {
        val client = app()
        val session = session(client, device("phone"), "learner-$run")

        val first = push(client, session, "course.progress" to SyncPushRecord(0, "one"))
        assertEquals(1, json(first.bodyAsText()).getValue("versions").jsonObject.getValue("course.progress").jsonPrimitive.long)
        val second = push(client, session, "course.progress" to SyncPushRecord(1, "two"), "course.review.en" to SyncPushRecord(0, "words"))
        assertEquals(2, json(second.bodyAsText()).getValue("versions").jsonObject.getValue("course.progress").jsonPrimitive.long)

        // Another device wrote meanwhile: both a stale update and a second "first" write are refused.
        for (base in listOf(1L, 0L)) {
            val stale = json(push(client, session, "course.progress" to SyncPushRecord(base, "lost")).bodyAsText())
            assertEquals(emptyMap(), stale.getValue("versions").jsonObject.toMap())
            val current = stale.getValue("conflicts").jsonObject.getValue("course.progress").jsonObject
            assertEquals(2, current.getValue("version").jsonPrimitive.long)
            assertEquals("two", current.getValue("body").jsonPrimitive.content)
        }
        assertEquals(mapOf("course.progress" to (2L to "two"), "course.review.en" to (1L to "words")), records(client, session))
    }

    @Test
    fun `sync needs a session and keeps to its limits`() = testApplication {
        val client = app()
        val session = session(client, device("phone"), "learner-$run")

        assertEquals(HttpStatusCode.Unauthorized, pull(client, null).status)
        assertEquals(HttpStatusCode.Unauthorized, pull(client, "made-up").status)
        assertEquals(HttpStatusCode.Unauthorized, push(client, "made-up", "a" to SyncPushRecord(0, "x")).status)
        // The device id alone is not a session.
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/sync") { header("X-Device-Id", device("phone")) }.status)

        assertEquals(HttpStatusCode.OK, push(client, session, "a" to SyncPushRecord(0, "x".repeat(MAX_SYNC_BODY))).status)
        assertEquals(HttpStatusCode.PayloadTooLarge, push(client, session, "b" to SyncPushRecord(0, "x".repeat(MAX_SYNC_BODY + 1))).status)
        assertEquals(HttpStatusCode.BadRequest, push(client, session, "Not A Name" to SyncPushRecord(0, "x")).status)
        assertEquals(HttpStatusCode.BadRequest, push(client, session, "a" to SyncPushRecord(-1, "x")).status)
        assertEquals(
            HttpStatusCode.BadRequest,
            push(client, session, *(1..17).map { "r$it" to SyncPushRecord(0, "x") }.toTypedArray()).status,
        )
        repeat(4) { batch ->
            push(client, session, *(1..16).map { "n$batch-$it" to SyncPushRecord(0, "x") }.toTypedArray())
        }
        assertEquals(SyncStore.MAX_RECORDS, records(client, session).size)
        assertEquals(HttpStatusCode.PayloadTooLarge, push(client, session, "one-more" to SyncPushRecord(0, "x")).status)
    }

    @Test
    fun `one account never reads or writes another's records`() = testApplication {
        val client = app()
        val ana = session(client, device("ana"), "ana-$run")
        val ben = session(client, device("ben"), "ben-$run")
        assertNotEquals(ana, ben)

        push(client, ana, "course.progress" to SyncPushRecord(0, "ana's"))
        assertEquals(emptyMap(), records(client, ben))
        // Ben's write to the same name is his own first version, not a conflict with Ana's.
        val written = json(push(client, ben, "course.progress" to SyncPushRecord(0, "ben's")).bodyAsText())
        assertEquals(1, written.getValue("versions").jsonObject.getValue("course.progress").jsonPrimitive.long)

        assertEquals(mapOf("course.progress" to (1L to "ana's")), records(client, ana))
        assertEquals(mapOf("course.progress" to (1L to "ben's")), records(client, ben))
    }

    @Test
    fun `two phones signed in to one account share its records, and both stay signed in`() = testApplication {
        val client = app()
        val subject = "learner-$run"
        val old = session(client, device("old"), subject)
        push(client, old, "course.progress" to SyncPushRecord(0, "from the old phone"))

        val new = session(client, device("new"), subject)

        assertEquals(mapOf("course.progress" to (1L to "from the old phone")), records(client, new))
        push(client, new, "course.progress" to SyncPushRecord(1, "from the new phone"))
        assertEquals(mapOf("course.progress" to (2L to "from the new phone")), records(client, old))
        // The account's row moved to the new phone, yet the old one still shows as signed in.
        val me = client.get("/v1/me") {
            header("X-Device-Id", device("old"))
            header("Authorization", "Bearer $old")
        }
        assertEquals("fake", json(me.bodyAsText()).getValue("linkedAccounts").jsonArray.single().jsonPrimitive.content)
    }

    @Test
    fun `the Android account picker and the browser sign in to the same Google account`() = testApplication {
        val client = app()
        val subject = "google-$run"
        val nonce = json(client.post("/v1/auth/google/nonce") { header("X-Device-Id", device("play")) }.bodyAsText())
            .getValue("nonce").jsonPrimitive.content
        val picker = client.post("/v1/auth/google") {
            header("X-Device-Id", device("play"))
            contentType(ContentType.Application.Json)
            setBody(GoogleSignInRequest(GoogleTokens.sign(google, subject, nonce)))
        }
        assertEquals(HttpStatusCode.OK, picker.status, picker.bodyAsText())
        // An app from before sessions reads linkedAccounts and ignores the rest.
        assertEquals("google", json(picker.bodyAsText()).getValue("linkedAccounts").jsonArray.single().jsonPrimitive.content)
        val session = json(picker.bodyAsText()).getValue("session").jsonPrimitive.content
        push(client, session, "course.progress" to SyncPushRecord(0, "picked"))
        assertEquals(mapOf("course.progress" to (1L to "picked")), records(client, session))
    }

    @Test
    fun `signing out ends one phone's session and frees the phone, not the account`() = testApplication {
        val client = app()
        val subject = "learner-$run"
        val old = session(client, device("old"), subject)
        val new = session(client, device("new"), subject)
        push(client, new, "course.progress" to SyncPushRecord(0, "kept"))

        val out = client.delete("/v1/session") {
            header("X-Device-Id", device("new"))
            header("Authorization", "Bearer $new")
        }

        assertEquals(HttpStatusCode.NoContent, out.status)
        assertEquals(HttpStatusCode.Unauthorized, pull(client, new).status)
        assertEquals(mapOf("course.progress" to (1L to "kept")), records(client, old))
        // The phone is anonymous again, so another person can sign in on it.
        val me = client.get("/v1/me") { header("X-Device-Id", device("new")) }
        assertEquals(emptyList(), json(me.bodyAsText()).getValue("linkedAccounts").jsonArray.toList())
        val other = session(client, device("new"), "someone-else-$run")
        assertEquals(emptyMap(), records(client, other))
        // And the first person signs in again to the same progress.
        assertEquals(mapOf("course.progress" to (1L to "kept")), records(client, session(client, device("third"), subject)))
    }

    @Test
    fun `deleting the account from any signed-in phone erases its sessions and synced state`() = testApplication {
        val client = app()
        val subject = "learner-$run"
        val old = session(client, device("old"), subject)
        val new = session(client, device("new"), subject)
        push(client, new, "course.progress" to SyncPushRecord(0, "to erase"))
        val bystander = session(client, device("bystander"), "bystander-$run")
        push(client, bystander, "course.progress" to SyncPushRecord(0, "untouched"))

        // The old phone no longer holds the account's row: its session is what names the account.
        val deleted = client.delete("/v1/account") {
            header("X-Device-Id", device("old"))
            header("Authorization", "Bearer $old")
        }

        assertEquals(HttpStatusCode.NoContent, deleted.status)
        assertEquals(HttpStatusCode.Unauthorized, pull(client, old).status)
        assertEquals(HttpStatusCode.Unauthorized, pull(client, new).status)
        assertEquals(0, count("select count(*) from glosso.linked_accounts where subject = ?", subject))
        assertEquals(0, count("select count(*) from glosso.sync_records where body = 'to erase'"))
        assertEquals(0, count("select count(*) from glosso.users where device_id in (?, ?)", device("old"), device("new")))
        assertEquals(mapOf("course.progress" to (1L to "untouched")), records(client, bystander))
    }

    @Test
    fun `deleting without a session erases only that device's own account`() = testApplication {
        val client = app()
        val session = session(client, device("phone"), "learner-$run")
        push(client, session, "course.progress" to SyncPushRecord(0, "mine"))

        client.delete("/v1/account") { header("X-Device-Id", device("stranger")) }
        assertEquals(mapOf("course.progress" to (1L to "mine")), records(client, session))

        client.delete("/v1/account") { header("X-Device-Id", device("phone")) }
        assertEquals(HttpStatusCode.Unauthorized, pull(client, session).status)
        assertEquals(0, count("select count(*) from glosso.sync_records where body = 'mine'"))
    }

    @Test
    fun `two accounts of one person become one, with every session and record`() = testApplication {
        val client = app()
        // The same phone signs in with Google, then with another provider that already has an account elsewhere.
        val elsewhere = session(client, device("tablet"), "fake-$run")
        push(client, elsewhere, "course.review.es" to SyncPushRecord(0, "tablet words"), "course.progress" to SyncPushRecord(0, "tablet steps"))
        val nonce = json(client.post("/v1/auth/google/nonce") { header("X-Device-Id", device("phone")) }.bodyAsText())
            .getValue("nonce").jsonPrimitive.content
        val google = json(
            client.post("/v1/auth/google") {
                header("X-Device-Id", device("phone"))
                contentType(ContentType.Application.Json)
                setBody(GoogleSignInRequest(GoogleTokens.sign(google, "google-$run", nonce)))
            }.bodyAsText(),
        ).getValue("session").jsonPrimitive.content
        push(client, google, "course.review.en" to SyncPushRecord(0, "phone words"), "course.progress" to SyncPushRecord(0, "phone steps"))

        val merged = session(client, device("phone"), "fake-$run")

        // The account signed in to keeps its own copy where both had one; the phone merges its copy in on its next sync.
        val expected = mapOf(
            "course.review.es" to (1L to "tablet words"),
            "course.review.en" to (1L to "phone words"),
            "course.progress" to (1L to "tablet steps"),
        )
        assertEquals(expected, records(client, merged))
        assertEquals(expected, records(client, google))
        assertEquals(expected, records(client, elsewhere))
    }

    @Test
    fun `without a database for sessions sign-in still works and sync is unavailable`() = testApplication {
        val client = app(withSync = false)

        val response = signIn(client, device("phone"), "learner-$run")

        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertNull(json(response.bodyAsText())["session"]?.takeIf { it.toString() != "null" })
        assertEquals(HttpStatusCode.ServiceUnavailable, pull(client, "anything").status)
        assertEquals(HttpStatusCode.ServiceUnavailable, push(client, "anything", "a" to SyncPushRecord(0, "x")).status)
    }

    @Test
    fun `without providers the list is empty and browser sign-in is unavailable`() = testApplication {
        val client = app(withOidc = false)

        assertEquals(emptyList(), json(client.get("/v1/auth/providers").bodyAsText()).getValue("providers").jsonArray.toList())
        assertEquals(
            HttpStatusCode.ServiceUnavailable,
            client.post("/v1/auth/oidc/fake/start") {
                header("X-Device-Id", device("phone"))
                contentType(ContentType.Application.Json)
                setBody(OidcStartRequest(OidcSignIn.s256(VERIFIER), OidcSignIn.APP_RETURN))
            }.status,
        )
    }

    private companion object {
        const val PUBLIC = "https://api.glosso.test"
        val VERIFIER = "v".repeat(43)

        val dataSource: DataSource by lazy { EmbeddedPostgres.builder().start().postgresDatabase.also(SchemaMigrator::migrate) }
        val provider = FakeOidcProvider()
        val oidc = OidcSignIn(
            listOf(provider.config()),
            PUBLIC,
            { it == OidcSignIn.APP_RETURN || OidcSignIn.isPageOf(it, listOf("app.glosso.test" to "https")) },
        )
        val secret = AccountSecret(ByteArray(32) { 4 })
        val google = GoogleTokens.key("google")
        val googleVerifier = NimbusGoogleIdTokenVerifier(setOf(GoogleTokens.CLIENT_ID), GoogleTokens.keys(google))
    }
}
