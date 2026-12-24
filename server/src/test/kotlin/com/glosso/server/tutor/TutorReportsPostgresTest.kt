package com.glosso.server.tutor

import com.glosso.server.analytics.AnalyticsStore
import com.glosso.server.module
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TutorReportsPostgresTest {

    private lateinit var postgres: EmbeddedPostgres
    private lateinit var store: AnalyticsStore

    @BeforeTest
    fun start() {
        postgres = EmbeddedPostgres.builder().start()
        store = AnalyticsStore(HikariDataSource(HikariConfig().apply { jdbcUrl = postgres.getJdbcUrl("postgres", "postgres"); maximumPoolSize = 2 }))
        store.ensureSchema()
    }

    @AfterTest
    fun stop() {
        store.close()
        postgres.close()
    }

    private fun ApplicationTestBuilder.app(analytics: AnalyticsStore?) =
        application { module(Files.createTempDirectory("glosso-reports").toFile(), "admin-secret", analytics) }

    private suspend fun ApplicationTestBuilder.report(body: String) = client.post("/v1/tutor/report") {
        contentType(ContentType.Application.Json)
        header("X-Device-Id", "device-1")
        setBody(body)
    }.status

    @Test
    fun `a report is kept without who sent it, shown to the owner only and escaped`() = testApplication {
        app(store)
        assertEquals(HttpStatusCode.Accepted, report("""{"course":"en","unit":"a1-u01","text":"<b>Hi</b>","reason":"offensive"}"""))
        assertEquals(HttpStatusCode.BadRequest, report("""{"course":"en","unit":"a1-u01","text":"Hi","reason":"boring"}"""))
        assertEquals(HttpStatusCode.BadRequest, report("""{"course":"en","unit":"a1-u01","text":" ","reason":"other"}"""))
        assertEquals("<b>Hi</b>", store.tutorReports.list().single().text)

        assertEquals(HttpStatusCode.Unauthorized, client.get("/admin/tutor-reports").status)
        val page = client.get("/admin/tutor-reports") { header("Authorization", "Bearer admin-secret") }.bodyAsText()
        assertTrue("&lt;b&gt;Hi" in page)
        assertFalse("device-1" in page)
    }

    @Test
    fun `reports are erased after ninety days, whatever the analytics window is`() {
        store.tutorReports.insert(TutorReportRequest("en", "a1-u01", "old", "wrong"))
        postgres.postgresDatabase.connection.use { it.createStatement().execute("update glosso.tutor_reports set received_at = now() - interval '91 days'") }
        store.tutorReports.insert(TutorReportRequest("en", "a1-u01", "new", "wrong"))
        store.purgeOlderThan(180)
        assertEquals(listOf("new"), store.tutorReports.list().map { it.text })
    }

    @Test
    fun `without a database the learner is told it was not sent`() = testApplication {
        app(null)
        assertEquals(HttpStatusCode.ServiceUnavailable, report("""{"course":"en","unit":"a1-u01","text":"Hi","reason":"other"}"""))
    }
}
