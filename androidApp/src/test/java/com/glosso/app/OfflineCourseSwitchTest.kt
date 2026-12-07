package com.glosso.app

import android.app.Application
import com.glosso.app.api.AssetVersionStore
import com.glosso.app.api.ContentScope
import com.glosso.app.api.GlossoApi
import com.glosso.app.download.DownloadManager
import com.glosso.engine.model.LessonModel
import com.glosso.engine.model.WordModel
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The bug this guards (2.5.6): each course has its own content version, and a
 * course switch pruned every asset folder but the new course's, so going English
 * to Russian and back wiped the English downloads. Only a newer catalogue of the
 * same course may delete a course's packs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OfflineCourseSwitchTest {

    private class Scope(override var language: String) : ContentScope {
        override val accent get() = if (language == "en") "en-GB" else language
        override val authoredAccent get() = accent
        override val uiLanguage = "en"
    }

    private class Store : AssetVersionStore {
        val versions = mutableMapOf<String, String>()
        override fun load(language: String): String? = versions[language]
        override fun save(language: String, version: String) {
            versions[language] = version
        }
    }

    private val served = mutableMapOf("en" to "en-v1", "ru" to "ru-v1")

    private fun bundle() = OfflineBundle(
        lesson = LessonModel(id = "l1", title = "Lesson", theme = "city", level = "A1"),
        words = listOf(WordModel(id = "w1", lemma = "city", audio = mapOf("en-GB-female" to "audio/city.ogg"))),
    )

    private fun api(scope: Scope): GlossoApi {
        val engine = MockEngine { request ->
            val language = request.url.parameters["language"].orEmpty()
            when {
                request.url.encodedPath == "/v1/content/manifest" -> respond(
                    """{"assetVersion":"${served[language]}"}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                request.url.encodedPath.endsWith("/audio/city.ogg") -> respond(
                    byteArrayOf(1, 2, 3),
                    headers = Headers.build {
                        append(HttpHeaders.ContentType, "application/octet-stream")
                        append(HttpHeaders.ContentLength, "3")
                    },
                )
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }
        return GlossoApi({ "http://test" }, engine, null, Store(), "", { null }, { false }, scope).also { api ->
            // As AppApi wires the process-wide client.
            api.onContentVersionChanged = { OfflineStore.setContentVersion(it) }
            api.onContentVersionSuperseded = { OfflineStore.dropVersion(it) }
        }
    }

    /** Waits for the store's background work on [version] (reload, and any pruning before it). */
    private fun settle(version: String) {
        val deadline = System.currentTimeMillis() + 5_000
        while (OfflineStore.state.value.contentVersion != version && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
    }

    private fun eventually(check: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (!check() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        return check()
    }

    @Test
    fun `switching course and back keeps the first course's downloads`() = runTest {
        OfflineStore.downloader = DownloadManager
        OfflineStore.init(RuntimeEnvironment.getApplication())
        OfflineStore.clear()
        val scope = Scope("en")
        val api = api(scope)

        api.manifest()
        settle("en-v1")
        assert(OfflineStore.download(bundle(), api))
        assertNotNull(OfflineStore.localAsset("audio/city.ogg"))

        scope.language = "ru"
        api.manifest()
        settle("ru-v1")

        scope.language = "en"
        api.manifest()
        settle("en-v1")
        assertNotNull("the English pack survives a trip to Russian", OfflineStore.localAsset("audio/city.ogg"))
    }

    @Test
    fun `a new catalogue of the same course drops the old assets`() = runTest {
        OfflineStore.downloader = DownloadManager
        OfflineStore.init(RuntimeEnvironment.getApplication())
        OfflineStore.clear()
        val scope = Scope("en")
        val api = api(scope)

        api.manifest()
        settle("en-v1")
        assert(OfflineStore.download(bundle(), api))
        val old = OfflineStore.localAsset("audio/city.ogg")!!

        served["en"] = "en-v2"
        api.manifest()
        settle("en-v2")
        assertNull("the old pack is not served", OfflineStore.localAsset("audio/city.ogg"))
        assert(eventually { !old.toFile().exists() }) { "the en-v1 assets are deleted" }
    }
}
