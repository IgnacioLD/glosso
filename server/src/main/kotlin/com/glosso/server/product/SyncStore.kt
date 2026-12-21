package com.glosso.server.product

import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** One synced record of an account: a body only the apps read, and the version it is at. */
data class SyncRecord(val version: Long, val body: String)

/** The outcome of [SyncStore.put]. */
sealed interface SyncPut {
    data class Stored(val version: Long) : SyncPut

    /** The record moved on since the caller read it; [current] is what to merge with. */
    data class Conflict(val current: SyncRecord) : SyncPut

    /** The account already holds [SyncStore.MAX_RECORDS] records. */
    data object TooMany : SyncPut
}

/**
 * Sessions of signed-in devices and the state they sync, keyed by the account
 * (`glosso.users.id`). A session is looked up by the SHA-256 of its token, so
 * the database never holds anything a device could sign in with.
 */
interface SyncStore {
    fun createSession(tokenHash: String, userId: UUID, now: Instant)

    /** The account of a live session, or null. */
    fun sessionUser(tokenHash: String): UUID?

    fun deleteSession(tokenHash: String)

    /**
     * Takes [deviceId] off the account when it is the device the account's row
     * is on, so a signed-out phone is an anonymous install again and can sign
     * in as someone else. The account and its other devices are untouched.
     */
    fun detachDevice(userId: UUID, deviceId: String)

    fun records(userId: UUID): Map<String, SyncRecord>

    /**
     * Writes [body] as the next version of [name] when the stored version is
     * still [base] (0 for a record that does not exist yet).
     */
    fun put(userId: UUID, name: String, base: Long, body: String, now: Instant): SyncPut

    /** Erases the account and everything hanging from it; false when there was none. */
    fun deleteAccount(userId: UUID): Boolean

    companion object {
        /** Room for every course language and the records still to come. */
        const val MAX_RECORDS = 64
    }
}

/** PostgreSQL [SyncStore]: raw JDBC on the control plane's pool, like [JdbcAccountStore]. */
class JdbcSyncStore(private val dataSource: DataSource) : SyncStore {

    override fun createSession(tokenHash: String, userId: UUID, now: Instant) {
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "insert into glosso.account_sessions (token_hash, user_id, created_at) values (?, ?, ?)",
            ).use { statement ->
                statement.setString(1, tokenHash)
                statement.setObject(2, userId)
                statement.setTimestamp(3, Timestamp.from(now))
                statement.executeUpdate()
            }
        }
    }

    override fun sessionUser(tokenHash: String): UUID? =
        dataSource.connection.use { connection ->
            connection.prepareStatement("select user_id from glosso.account_sessions where token_hash = ?").use { statement ->
                statement.setString(1, tokenHash)
                statement.executeQuery().use { rs -> if (rs.next()) rs.getObject(1, UUID::class.java) else null }
            }
        }

    override fun deleteSession(tokenHash: String) {
        dataSource.connection.use { connection ->
            connection.prepareStatement("delete from glosso.account_sessions where token_hash = ?").use { statement ->
                statement.setString(1, tokenHash)
                statement.executeUpdate()
            }
        }
    }

    override fun detachDevice(userId: UUID, deviceId: String) {
        dataSource.connection.use { connection ->
            connection.prepareStatement("update glosso.users set device_id = null where id = ? and device_id = ?").use { statement ->
                statement.setObject(1, userId)
                statement.setString(2, deviceId)
                statement.executeUpdate()
            }
        }
    }

    override fun records(userId: UUID): Map<String, SyncRecord> =
        dataSource.connection.use { connection ->
            connection.prepareStatement("select name, version, body from glosso.sync_records where user_id = ?").use { statement ->
                statement.setObject(1, userId)
                statement.executeQuery().use { rs ->
                    buildMap { while (rs.next()) put(rs.getString(1), SyncRecord(rs.getLong(2), rs.getString(3))) }
                }
            }
        }

    override fun put(userId: UUID, name: String, base: Long, body: String, now: Instant): SyncPut =
        dataSource.connection.use { connection ->
            val stored = if (base == 0L) {
                val count = connection.prepareStatement("select count(*) from glosso.sync_records where user_id = ?").use { statement ->
                    statement.setObject(1, userId)
                    statement.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
                }
                if (count >= SyncStore.MAX_RECORDS) return@use SyncPut.TooMany
                connection.prepareStatement(
                    """
                    insert into glosso.sync_records (user_id, name, version, body, updated_at)
                    values (?, ?, 1, ?, ?)
                    on conflict (user_id, name) do nothing
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, userId)
                    statement.setString(2, name)
                    statement.setString(3, body)
                    statement.setTimestamp(4, Timestamp.from(now))
                    statement.executeUpdate() > 0
                }
            } else {
                connection.prepareStatement(
                    """
                    update glosso.sync_records set version = version + 1, body = ?, updated_at = ?
                    where user_id = ? and name = ? and version = ?
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, body)
                    statement.setTimestamp(2, Timestamp.from(now))
                    statement.setObject(3, userId)
                    statement.setString(4, name)
                    statement.setLong(5, base)
                    statement.executeUpdate() > 0
                }
            }
            if (stored) return@use SyncPut.Stored(base + 1)
            val current = connection.prepareStatement(
                "select version, body from glosso.sync_records where user_id = ? and name = ?",
            ).use { statement ->
                statement.setObject(1, userId)
                statement.setString(2, name)
                statement.executeQuery().use { rs -> if (rs.next()) SyncRecord(rs.getLong(1), rs.getString(2)) else null }
            }
            // Gone since the caller read it: an empty record at version 0 is what there is to merge with.
            SyncPut.Conflict(current ?: SyncRecord(0, ""))
        }

    // Sessions, records, links and profiles all cascade from the user.
    override fun deleteAccount(userId: UUID): Boolean =
        dataSource.connection.use { connection ->
            connection.prepareStatement("delete from glosso.users where id = ?").use { statement ->
                statement.setObject(1, userId)
                statement.executeUpdate() > 0
            }
        }
}
