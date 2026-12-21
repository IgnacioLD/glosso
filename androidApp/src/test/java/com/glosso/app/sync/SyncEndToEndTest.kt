package com.glosso.app.sync

import com.glosso.app.api.ApiStatusException
import com.glosso.app.api.AppContentScope
import com.glosso.app.api.AssetVersionStore
import com.glosso.app.api.GlossoApi
import com.glosso.app.api.RecordPush
import com.glosso.app.api.RemoteRecord
import com.glosso.app.course.CourseProgressState
import com.glosso.app.course.NEVER
import com.glosso.app.course.ReviewItem
import com.glosso.app.course.WORD
import com.glosso.app.course.mergeCourseProgress
import com.glosso.app.course.mergeReview
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Two installs of the app against a real, running server: the app's own API
 * client, sync engine, records and merges, with only the screen and the stored
 * files replaced by what this test holds. Skipped unless told where the
 * server is; docs/GOOGLE-SIGNIN.md ("Verificar el progreso entre dispositivos")
 * says how to start one with a throwaway database and a local sign-in provider:
 *
 *     GLOSSO_SYNC_E2E=http://localhost:8095 GLOSSO_SYNC_E2E_PROVIDER=testid \
 *       ./gradlew :androidApp:testFdroidDebugUnitTest --tests '*SyncEndToEndTest'
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncEndToEndTest {

    private val server = System.getenv("GLOSSO_SYNC_E2E").orEmpty()
    private val provider = System.getenv("GLOSSO_SYNC_E2E_PROVIDER") ?: "testid"
    private val browser = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Later answers get later stamps even within one second of this test. */
    private var clock = 0L

    /** One install: a device id, a course of its own, and the engine the app runs. */
    private inner class Install(val name: String) {
        val deviceId = "$name-${UUID.randomUUID()}"
        var session: String? = null
        var offline = false
        var progress = CourseProgressState()
        var review = emptyList<ReviewItem>()
        var sessionEnded = false
        val api = GlossoApi({ server }, null, null, AssetVersionStore.None, "", { deviceId }, { false }, AppContentScope, session = { session })
        val memory = object : SyncEngine.Memory {
            override var dirty = false
            override var savedAt = 0L
        }
        val engine = SyncEngine(
            object : SyncTransport {
                override suspend fun pull(): Map<String, RemoteRecord> {
                    if (offline) error("offline")
                    return api.syncPull()
                }

                override suspend fun push(records: Map<String, RecordPush>): Map<String, RemoteRecord> {
                    if (offline) error("offline")
                    return api.syncPush(records).conflicts
                }
            },
            {
                listOf(
                    CourseProgressRecord { theirs -> mergeCourseProgress(progress, theirs).also { progress = it } },
                    CourseReviewRecord("en") { theirs -> mergeReview(review, theirs).also { review = it } },
                )
            },
            memory,
            scope,
            signedIn = { session != null },
            onSessionEnded = {
                session = null
                sessionEnded = true
            },
            now = System::currentTimeMillis,
        )

        /** The learner taps "Continue with ...", signs in as [person] in the browser and comes back. */
        suspend fun signIn(person: String) {
            val verifier = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "")
            val page = unhurried { api.startBrowserSignIn(provider, verifier.encodeUtf8().sha256().base64Url().trimEnd('='), APP_RETURN) }
            val code = inBrowser(page, person)
            session = unhurried { api.finishBrowserSignIn(code, verifier) }.session
            assertNotNull("$name got no session", session)
            memory.dirty = true
            synced()
        }

        fun complete(step: String) {
            progress = progress.copy(done = progress.done + step)
            engine.changed()
        }

        fun answer(word: String, step: Int, known: Boolean = false) {
            val item = ReviewItem("a1-u01", WORD, word, step, if (known) NEVER else 20_000L + step, at = System.currentTimeMillis() / 1000 + clock++)
            review = review.filter { it.id != word } + item
            engine.changed()
        }

        /** Syncs now and waits for it, as opening the app does. */
        suspend fun synced() {
            engine.kick()
            settled()
        }

        suspend fun settled() = withTimeout(20_000) {
            delay(100)
            while (engine.status.value == SyncStatus.Saving) delay(50)
        }
    }

    /** The server allows one address ten account calls a minute, and this test is several people at one address: wait and ask again. */
    private suspend fun <T> unhurried(call: suspend () -> T): T {
        repeat(30) {
            try {
                return call()
            } catch (e: ApiStatusException) {
                if (e.status != 429) throw e
                delay(3_000)
            }
        }
        return call()
    }

    /** The system browser: the provider's page, signing in as [person], and the page that hands the code back to the app. */
    private fun inBrowser(page: String, person: String): String {
        val atProvider = browser.send(HttpRequest.newBuilder(URI("$page&as=$person")).build(), BodyHandlers.discarding())
        val back = browser.send(HttpRequest.newBuilder(URI(atProvider.headers().firstValue("Location").get())).build(), BodyHandlers.ofString())
        return checkNotNull(Regex("""href="me\.shirobyte42\.glosso:/signin\?code=([^"&]+)"""").find(back.body())) { back.body() }.groupValues[1]
    }

    @Test
    fun `two installs and a stranger against a running server`() = runBlocking {
        assumeTrue("set GLOSSO_SYNC_E2E to a running server", server.isNotEmpty())
        val ana = "ana-${UUID.randomUUID().toString().take(8)}"
        val phone = Install("phone")
        val tablet = Install("tablet")

        // The server offers the browser sign-in the app will show a button for.
        assertTrue(phone.api.signInProviders().any { it.id == provider })

        // Signed out, a device with progress talks to nobody about it.
        phone.progress = CourseProgressState(setOf("a1-u01:story", "a1-u01:words"), start = "A2", startUnit = "a2-u02")
        phone.answer("tea", step = 1)
        phone.answer("milk", step = 5, known = true)
        phone.synced()
        assertEquals(SyncStatus.Off, phone.engine.status.value)

        // Sign-in on the phone: what it had goes up.
        phone.signIn(ana)
        assertTrue(phone.engine.status.value is SyncStatus.Saved)
        assertEquals(setOf("course.progress", "course.review.en"), phone.api.syncPull().keys)

        // The tablet was used before signing in: after it, both have everything and nothing went blank.
        tablet.progress = CourseProgressState(setOf("a1-u02:story"), start = "A1")
        tablet.answer("jam", step = 2)
        tablet.answer("milk", step = 1)
        tablet.signIn(ana)
        phone.synced()
        for (install in listOf(phone, tablet)) {
            assertEquals(install.name, setOf("a1-u01:story", "a1-u01:words", "a1-u02:story"), install.progress.done)
            assertEquals(install.name, "A2" to "a2-u02", install.progress.start to install.progress.startUnit)
            assertEquals(install.name, setOf("tea", "milk", "jam"), install.review.map { it.id }.toSet())
            assertTrue("${install.name}: known on the phone stays known", install.review.first { it.id == "milk" }.retired)
        }
        // Both stay signed in: the phone was not pushed out by the tablet's sign-in.
        assertEquals(listOf(provider), phone.api.me().linkedAccounts)
        assertEquals(listOf(provider), tablet.api.me().linkedAccounts)

        // Used in turn. A change is uploaded by itself once the learner pauses.
        tablet.complete("a1-u03:story")
        delay(SyncEngine.DEBOUNCE_MS + 1_500)
        tablet.settled()
        phone.synced()
        assertTrue("a1-u03:story" in phone.progress.done)
        phone.answer("tea", step = 2)
        phone.synced()
        tablet.synced()
        assertEquals(2, tablet.review.first { it.id == "tea" }.step)

        // Both offline, both busy.
        phone.offline = true
        tablet.offline = true
        phone.complete("a1-u04:story")
        phone.answer("jam", step = 5, known = true)
        tablet.complete("a1-u05:story")
        tablet.answer("jam", step = 3)
        tablet.answer("tea", step = 3)
        phone.synced()
        tablet.synced()
        assertEquals(SyncStatus.Waiting, phone.engine.status.value)
        assertEquals(SyncStatus.Waiting, tablet.engine.status.value)
        assertTrue(phone.memory.dirty && tablet.memory.dirty)

        // Back online, one after the other.
        tablet.offline = false
        tablet.synced()
        phone.offline = false
        phone.synced()
        tablet.synced()
        assertEquals(phone.progress, tablet.progress)
        assertEquals(phone.review.toSet(), tablet.review.toSet())
        assertTrue(phone.progress.done.containsAll(setOf("a1-u04:story", "a1-u05:story")))
        assertTrue(phone.review.first { it.id == "jam" }.retired)
        assertEquals(3, phone.review.first { it.id == "tea" }.step)
        assertFalse(phone.memory.dirty || tablet.memory.dirty)

        // Someone else, on their own device, sees none of it and cannot finish Ana's sign-in.
        val stranger = Install("stranger")
        stranger.signIn("ben-${UUID.randomUUID().toString().take(8)}")
        assertTrue(stranger.progress.done.isEmpty() && stranger.review.isEmpty())
        stranger.complete("b1-u01:story")
        stranger.synced()
        phone.synced()
        assertFalse("b1-u01:story" in phone.progress.done)
        val verifier = "v".repeat(64)
        val page = unhurried { phone.api.startBrowserSignIn(provider, verifier.encodeUtf8().sha256().base64Url().trimEnd('='), APP_RETURN) }
        val stolen = inBrowser(page, ana)
        delay(61_000)
        // Sent by hand: off Android, the engine's HttpURLConnection will not hand a 401 to a POST back to the app.
        val refused = browser.send(
            HttpRequest.newBuilder(URI("$server/v1/auth/oidc/finish"))
                .header("X-Device-Id", stranger.deviceId).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"$stolen","verifier":"$verifier"}""")).build(),
            BodyHandlers.discarding(),
        )
        assertEquals(401, refused.statusCode())

        // Signing out on the tablet: its progress stays, its session is dead, the phone carries on.
        val kept = tablet.progress
        val ended = checkNotNull(tablet.session)
        assertTrue(unhurried { tablet.api.signOut(ended).also { if (!it) throw ApiStatusException(429) } })
        assertEquals(401, (runCatching { tablet.api.syncPull() }.exceptionOrNull() as? ApiStatusException)?.status)
        tablet.session = null
        assertEquals(kept, tablet.progress)
        assertEquals(emptyList<String>(), tablet.api.me().linkedAccounts)
        phone.complete("a1-u06:story")
        phone.synced()
        assertTrue(phone.engine.status.value is SyncStatus.Saved)

        // Signing in again brings back what happened meanwhile.
        tablet.signIn(ana)
        assertTrue("a1-u06:story" in tablet.progress.done)

        // Deleting the account on the phone: the server forgets it, the tablet finds itself signed out, both keep their course.
        assertTrue(unhurried { phone.api.deleteAccount().also { if (!it) throw ApiStatusException(429) } })
        phone.session = null
        tablet.complete("a1-u07:story")
        tablet.synced()
        assertTrue(tablet.sessionEnded)
        assertNull(tablet.session)
        assertTrue("a1-u07:story" in tablet.progress.done && "a1-u06:story" in phone.progress.done)
        // The same person signing in afresh starts from an empty account, and the stranger's is untouched.
        val fresh = Install("fresh")
        fresh.signIn(ana)
        assertTrue(fresh.progress.done.isEmpty() && fresh.review.isEmpty())
        stranger.synced()
        assertEquals(setOf("b1-u01:story"), stranger.progress.done)
        assertTrue(stranger.engine.status.value is SyncStatus.Saved)
        scope.cancel()
        println("SYNC E2E OK person=$ana stranger=${stranger.deviceId}")
    }

    private companion object {
        const val APP_RETURN = "me.shirobyte42.glosso:/signin"
    }
}
