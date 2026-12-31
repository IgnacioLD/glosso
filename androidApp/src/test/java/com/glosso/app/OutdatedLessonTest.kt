package com.glosso.app

import android.app.Application
import com.glosso.app.api.AssetVersionStore
import com.glosso.app.api.GlossoApi
import com.glosso.app.download.DownloadManager
import com.glosso.app.platform.Connectivity
import com.glosso.app.platform.platformConnectivity
import com.glosso.engine.model.DialogueModel
import com.glosso.engine.model.DialogueTurn
import com.glosso.engine.model.LessonModel
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A lesson downloaded before a course update opens with the text of the course as
 * it is now, and with the downloaded one only when the new one cannot be fetched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OutdatedLessonTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val lesson = LessonModel(id = "l1", title = "Lesson", theme = "city", level = "A1", dialogueId = "d1")

    @Volatile
    private var version = "v1"

    @Volatile
    private var online = true

    private val lessonRequests = AtomicInteger()

    private val engine = MockEngine { request ->
        if ("d1" in request.url.toString()) lessonRequests.incrementAndGet()
        if (!online) throw IOException("no network")
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        when {
            request.url.encodedPath == "/v1/content/manifest" -> respond("""{"assetVersion":"$version"}""", headers = json)
            "d1" in request.url.toString() ->
                respond("""[{"id":"d1","title":"Text $version","turns":[{"speaker":"A","text":"Text $version"}]}]""", headers = json)
            else -> respond("[]", HttpStatusCode.OK, json)
        }
    }

    /** The process-wide profile belongs to the tests that check its file. */
    private object NoPrefs : ProfilePrefs {
        override fun getString(key: String): String? = null
        override fun putString(key: String, value: String) = Unit
    }

    private lateinit var api: GlossoApi

    /** A real thread, not a test scheduler: the client waits between its network retries. */
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private fun pack(text: String) = OfflineBundle(
        lesson = lesson,
        dialogue = DialogueModel(id = "d1", title = text, turns = listOf(DialogueTurn(speaker = "A", text = text))),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        OfflineStore.downloader = DownloadManager
        OfflineStore.init(app)
        val versions = object : AssetVersionStore {
            override fun load(language: String): String? = null
            override fun save(language: String, version: String) = Unit
        }
        api = GlossoApi(baseUrl = "http://test", engine = engine, contentCache = null, versionStore = versions)
        api.onContentVersionChanged = { OfflineStore.setContentVersion(it) }
        runBlocking {
            OfflineStore.clear()
            api.manifest()
            assertTrue(OfflineStore.download(pack("Text v1"), api))
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        main.close()
    }

    private fun updateCourse() = runBlocking {
        version = "v2"
        api.manifest()
        assertEquals("v2", api.contentVersion)
    }

    /** Opens the lesson and returns the state once it shows its text or an error. */
    private fun open(knownOffline: Boolean = false): LessonState {
        val connectivity = object : Connectivity by platformConnectivity(app) {
            override fun isOnline() = !knownOffline
        }
        val services = AppServices(app, AppConfig(), connectivity, NoOnDeviceScoring, DownloadManager)
        val vm = LessonViewModel(services, api, ProfileStore.fromPrefs(NoPrefs))
        vm.openLesson(lesson, startStep = LessonStep.BASE)
        return runBlocking { withTimeout(30_000) { vm.state.first { it.active != null && !it.opening && (it.dialogue != null || it.lessonError != null) } } }
    }

    @Test
    fun `a pack of an older version is not the downloaded lesson any more but can still be read`() = runBlocking {
        assertNotNull(OfflineStore.bundle("l1"))
        updateCourse()
        assertNull(OfflineStore.bundle("l1"))
        assertEquals("Text v1", OfflineStore.outdatedBundle("l1")?.dialogue?.title)

        assertTrue(OfflineStore.download(pack("Text v2"), api))
        assertEquals("Text v2", OfflineStore.bundle("l1")?.dialogue?.title)
    }

    @Test
    fun `a pack of the current version opens without the network`() {
        online = false
        val state = open()
        assertEquals("Text v1", state.dialogue?.title)
        assertTrue(state.offlineActive)
    }

    @Test
    fun `after a course update the lesson opens with the new text`() {
        updateCourse()
        val state = open()
        assertEquals("Text v2", state.dialogue?.title)
        assertFalse(state.offlineActive)
    }

    @Test
    fun `after a course update and with no network the downloaded text opens at once`() {
        updateCourse()
        online = false
        lessonRequests.set(0)
        val state = open(knownOffline = true)
        assertEquals("Text v1", state.dialogue?.title)
        assertFalse(state.offlineActive)
        assertEquals("nothing is asked for, so there are no retries to wait for", 0, lessonRequests.get())
    }

    @Test
    fun `after a course update the downloaded text opens when the server does not answer`() {
        updateCourse()
        online = false
        val state = open()
        assertEquals("Text v1", state.dialogue?.title)
        assertNull(state.lessonError)
        assertFalse("an outdated pack is offered for download again", state.offlineActive)
    }
}
