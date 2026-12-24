package com.glosso.server.tutor

import java.sql.Connection
import java.sql.Statement
import java.time.Instant
import javax.sql.DataSource
import kotlinx.serialization.Serializable

/** `POST /v1/tutor/report`: one text of the tutor that a learner flagged, and why. Nothing else of the conversation. */
@Serializable
data class TutorReportRequest(val course: String, val unit: String, val text: String, val reason: String) {
    val valid: Boolean
        get() = text.isNotBlank() && text.length <= MAX_TEXT && reason in REASONS && ID.matches(course) && ID.matches(unit)

    companion object {
        const val MAX_TEXT = 2000
        val REASONS = setOf("offensive", "wrong", "other")
        private val ID = Regex("[A-Za-z0-9-]{1,32}")
    }
}

data class TutorReport(val receivedAt: Instant, val course: String, val unit: String, val reason: String, val text: String)

/** The flagged texts, without who sent them, for [KEEP_DAYS] days. */
class TutorReports(private val dataSource: DataSource) {

    fun ensureSchema(statement: Statement) {
        statement.execute(
            """
            create table if not exists glosso.tutor_reports (
                id bigserial primary key,
                course text not null,
                unit text not null,
                reason text not null,
                body text not null,
                received_at timestamptz not null default now()
            )
            """.trimIndent(),
        )
        statement.execute("create index if not exists tutor_reports_received_at on glosso.tutor_reports (received_at desc)")
    }

    fun insert(report: TutorReportRequest) {
        dataSource.connection.use { connection ->
            connection.prepareStatement("insert into glosso.tutor_reports (course, unit, reason, body) values (?, ?, ?, ?)").use {
                it.setString(1, report.course)
                it.setString(2, report.unit)
                it.setString(3, report.reason)
                // Postgres text cannot hold a NUL.
                it.setString(4, report.text.trim().replace("\u0000", ""))
                it.executeUpdate()
            }
        }
    }

    /** The newest [limit] reports. */
    fun list(limit: Int = 500): List<TutorReport> = dataSource.connection.use { connection ->
        connection.prepareStatement(
            "select received_at, course, unit, reason, body from glosso.tutor_reports order by received_at desc, id desc limit ?",
        ).use { statement ->
            statement.setInt(1, limit)
            statement.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(TutorReport(rs.getTimestamp(1).toInstant(), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)))
                }
            }
        }
    }

    fun purge(connection: Connection): Int =
        connection.prepareStatement("delete from glosso.tutor_reports where received_at < now() - make_interval(days => ?)").use {
            it.setInt(1, KEEP_DAYS)
            it.executeUpdate()
        }

    companion object {
        /** The privacy policy promises this number. */
        const val KEEP_DAYS = 90
    }
}
