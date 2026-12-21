package com.glosso.app.sync

import com.glosso.app.api.ApiStatusException
import com.glosso.app.api.RecordPush
import com.glosso.app.api.RemoteRecord
import com.glosso.app.course.CourseProgressState
import com.glosso.app.course.NEVER
import com.glosso.app.course.ReviewItem
import com.glosso.app.course.WORD
import com.glosso.app.course.mergeCourseProgress
import com.glosso.app.course.mergeReview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * The sync as a learner lives it: two devices with the real course records and
 * merges, a server that stores versions as the real one does, and the network
 * coming and going.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncEngineTest {

    /** `/v1/sync` as the server implements it, plus the ways it can be absent. */
    private class Server {
        val records = HashMap<String, RemoteRecord>()
        var pulls = 0
        var pushes = 0

        /** Null answers; a status answers that; -1 is no network at all. */
        var failing: Int? = null

        /** Runs once in the middle of the next push, as another device writing at that moment would. */
        var beforePush: (() -> Unit)? = null

        private fun reach() {
            failing?.let { throw if (it == -1) RuntimeException("no network") else ApiStatusException(it) }
        }

        fun transport() = object : SyncTransport {
            override suspend fun pull(): Map<String, RemoteRecord> {
                reach()
                pulls++
                return records.toMap()
            }

            override suspend fun push(records: Map<String, RecordPush>): Map<String, RemoteRecord> {
                reach()
                pushes++
                beforePush?.also { beforePush = null }?.invoke()
                val conflicts = HashMap<String, RemoteRecord>()
                for ((name, push) in records) {
                    val current = this@Server.records[name]
                    if ((current?.version ?: 0) == push.base) this@Server.records[name] = RemoteRecord(push.base + 1, push.body)
                    else conflicts[name] = current ?: RemoteRecord(0, "")
                }
                return conflicts
            }
        }
    }

    /** One install: its own course state, stored flags and engine. */
    private class Device(private val server: Server, private val scope: TestScope) {
        var progress = CourseProgressState()
        var review = emptyList<ReviewItem>()
        var signedIn = true
        var sessionsEnded = 0
        val memory = object : SyncEngine.Memory {
            override var dirty = false
            override var savedAt = 0L
        }
        var engine = engine()

        private fun engine() = SyncEngine(
            server.transport(),
            {
                listOf(
                    CourseProgressRecord { theirs -> mergeCourseProgress(progress, theirs).also { progress = it } },
                    CourseReviewRecord("en") { theirs -> mergeReview(review, theirs).also { review = it } },
                )
            },
            memory,
            scope.backgroundScope,
            signedIn = { signedIn },
            onSessionEnded = { sessionsEnded++ },
            now = { scope.testScheduler.currentTime },
        )

        /** The app was closed and opened again: what is in memory is gone, what was stored is not. */
        fun restart() {
            engine = engine()
            engine.kick()
        }

        fun complete(step: String) {
            progress = progress.copy(done = progress.done + step)
            engine.changed()
        }

        fun answer(word: String, step: Int, at: Long, due: Long = 20_000 + step.toLong()) {
            review = review.filter { it.id != word } + ReviewItem("a1-u01", WORD, word, step, due, at = at)
            engine.changed()
        }
    }

    private suspend fun TestScope.settle() {
        advanceTimeBy(SyncEngine.DEBOUNCE_MS + 1)
        // The records hop to another dispatcher to read and write their text: real threads, real time.
        repeat(20) {
            runCurrent()
            withContext(Dispatchers.Default) { delay(5) }
        }
        runCurrent()
    }

    @Test
    fun `progress made on one device appears on the other`() = runTest {
        val server = Server()
        val phone = Device(server, this)
        val tablet = Device(server, this)

        phone.complete("a1-u01:story")
        phone.answer("tea", step = 1, at = 100)
        settle()
        tablet.engine.kick()
        settle()

        assertEquals(setOf("a1-u01:story"), tablet.progress.done)
        assertEquals(listOf("tea"), tablet.review.map { it.id })
        assertTrue(phone.engine.status.value is SyncStatus.Saved)
        assertEquals(false, phone.memory.dirty)
    }

    @Test
    fun `a run of answers is one upload and not one per tap`() = runTest {
        val server = Server()
        val phone = Device(server, this)

        repeat(12) { i ->
            phone.answer("w$i", step = 1, at = 100L + i)
            advanceTimeBy(2_000)
        }
        assertEquals(0, server.pushes)
        settle()

        assertEquals(1, server.pushes)
        assertEquals(12, phone.review.size)
    }

    @Test
    fun `signing in on a device that already has progress keeps both sides`() = runTest {
        val server = Server()
        val old = Device(server, this)
        old.progress = CourseProgressState(done = setOf("a1-u01:story", "a1-u02:story"), start = "A2", startUnit = "a2-u03")
        old.answer("tea", step = 5, at = 100, due = NEVER)
        settle()

        // The new phone was used for a while before signing in.
        val new = Device(server, this)
        new.signedIn = false
        new.progress = CourseProgressState(done = setOf("a1-u03:story"), start = "A1")
        new.complete("a1-u03:words")
        new.answer("tea", step = 1, at = 900)
        new.answer("jam", step = 1, at = 900)
        settle()
        assertEquals(1, server.pulls, "a signed-out device talks to nobody")

        new.signedIn = true
        new.memory.dirty = true
        new.engine.kick()
        settle()
        old.engine.kick()
        settle()

        val everything = setOf("a1-u01:story", "a1-u02:story", "a1-u03:story", "a1-u03:words")
        for (device in listOf(old, new)) {
            assertEquals(everything, device.progress.done)
            assertEquals("A2" to "a2-u03", device.progress.start to device.progress.startUnit)
            assertEquals(setOf("tea", "jam"), device.review.map { it.id }.toSet())
            assertTrue(device.review.first { it.id == "tea" }.retired, "known on the old phone stays known")
        }
    }

    @Test
    fun `changes made offline wait and go up when the network is back`() = runTest {
        val server = Server()
        val phone = Device(server, this)
        server.failing = -1

        phone.complete("a1-u01:story")
        settle()

        assertEquals(SyncStatus.Waiting, phone.engine.status.value)
        assertTrue(phone.memory.dirty)
        assertEquals(setOf("a1-u01:story"), phone.progress.done, "a failed sync touches nothing on the device")

        // More while offline; then the network returns and the app is told.
        phone.complete("a1-u01:words")
        server.failing = null
        phone.engine.kick()
        settle()

        assertTrue(phone.engine.status.value is SyncStatus.Saved)
        assertEquals(false, phone.memory.dirty)
        assertTrue("a1-u01:words" in server.records.getValue(CourseProgressRecord.NAME).body)
    }

    @Test
    fun `a failed sync is tried again by itself and further apart each time`() = runTest {
        val server = Server()
        val phone = Device(server, this)
        server.failing = 502

        phone.complete("a1-u01:story")
        settle()
        assertEquals(SyncStatus.Waiting, phone.engine.status.value)
        advanceTimeBy(SyncEngine.FIRST_RETRY_MS * 3 + 10)
        assertEquals(SyncStatus.Waiting, phone.engine.status.value)

        server.failing = null
        advanceTimeBy(SyncEngine.FIRST_RETRY_MS * 4)
        settle()

        assertTrue(phone.engine.status.value is SyncStatus.Saved)
        assertEquals(1, server.pushes)
    }

    @Test
    fun `changes not yet saved when the app closes go up at the next start`() = runTest {
        val server = Server()
        val phone = Device(server, this)
        server.failing = -1
        phone.complete("a1-u01:story")
        settle()
        assertTrue(phone.memory.dirty)

        server.failing = null
        phone.restart()
        settle()

        assertEquals(false, phone.memory.dirty)
        assertTrue("a1-u01:story" in server.records.getValue(CourseProgressRecord.NAME).body)
    }

    @Test
    fun `both devices change things offline and neither loses anything`() = runTest {
        val server = Server()
        val phone = Device(server, this)
        val tablet = Device(server, this)
        phone.complete("a1-u01:story")
        settle()
        tablet.engine.kick()
        settle()

        server.failing = -1
        phone.complete("a1-u02:story")
        phone.answer("tea", step = 1, at = 100)
        phone.answer("milk", step = 5, at = 110, due = NEVER)
        tablet.complete("a1-u03:story")
        tablet.answer("tea", step = 2, at = 200)
        tablet.answer("milk", step = 1, at = 210)
        settle()

        server.failing = null
        tablet.engine.kick()
        settle()
        phone.engine.kick()
        settle()
        tablet.engine.kick()
        settle()

        assertEquals(setOf("a1-u01:story", "a1-u02:story", "a1-u03:story"), phone.progress.done)
        assertEquals(phone.progress, tablet.progress)
        assertEquals(phone.review.toSet(), tablet.review.toSet())
        assertEquals(2, phone.review.first { it.id == "tea" }.step)
        assertTrue(phone.review.first { it.id == "milk" }.retired)
        // Settled: another round on either uploads nothing.
        val pushes = server.pushes
        phone.engine.kick()
        tablet.engine.kick()
        settle()
        assertEquals(pushes, server.pushes)
    }

    @Test
    fun `a write that loses a race with the other device merges again instead of overwriting`() = runTest {
        val server = Server()
        val phone = Device(server, this)
        phone.complete("a1-u01:story")
        // The tablet's upload lands between the phone's download and its upload.
        server.beforePush = {
            server.records[CourseProgressRecord.NAME] = RemoteRecord(1, """{"done":["a1-u09:story"]}""")
        }
        settle()

        assertEquals(setOf("a1-u01:story", "a1-u09:story"), phone.progress.done)
        val stored = server.records.getValue(CourseProgressRecord.NAME)
        assertEquals(2, stored.version)
        assertTrue("a1-u01:story" in stored.body && "a1-u09:story" in stored.body)
    }

    @Test
    fun `a server without sync is met with silence and is not asked again and again`() = runTest {
        for (status in listOf(404, 503)) {
            val server = Server()
            val phone = Device(server, this)
            server.failing = status

            phone.complete("a1-u01:story")
            settle()
            advanceTimeBy(SyncEngine.LAST_RETRY_MS * 3)

            assertEquals(SyncStatus.Off, phone.engine.status.value)
            assertEquals(0, phone.sessionsEnded)
            assertEquals(setOf("a1-u01:story"), phone.progress.done)
            // Kept for the day the server learns to sync.
            assertTrue(phone.memory.dirty)
        }
    }

    @Test
    fun `a session the server no longer knows signs the device out and keeps its progress`() = runTest {
        val server = Server()
        val phone = Device(server, this)
        server.failing = 401

        phone.complete("a1-u01:story")
        settle()

        assertEquals(1, phone.sessionsEnded)
        assertEquals(SyncStatus.Off, phone.engine.status.value)
        assertEquals(setOf("a1-u01:story"), phone.progress.done)
    }

    @Test
    fun `records this app does not know are left alone on the server`() = runTest {
        val server = Server()
        // A newer app keeps a level exam's results in a record of its own.
        server.records["course.exam"] = RemoteRecord(3, "B1:82")
        val phone = Device(server, this)

        phone.complete("a1-u01:story")
        settle()

        assertEquals(RemoteRecord(3, "B1:82"), server.records["course.exam"])
        assertEquals(setOf("course.exam", CourseProgressRecord.NAME), server.records.keys)
    }

    @Test
    fun `a change made while a sync is running is not forgotten`() = runTest {
        val server = Server()
        val phone = Device(server, this)
        phone.complete("a1-u01:story")
        server.beforePush = { phone.complete("a1-u01:words") }
        settle()
        settle()

        assertTrue("a1-u01:words" in server.records.getValue(CourseProgressRecord.NAME).body)
        assertEquals(false, phone.memory.dirty)
    }
}
