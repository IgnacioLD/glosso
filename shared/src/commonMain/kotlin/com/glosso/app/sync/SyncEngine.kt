package com.glosso.app.sync

import com.glosso.app.api.ApiStatusException
import com.glosso.app.api.RecordPush
import com.glosso.app.api.RemoteRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * One piece of the learner's state that follows them across devices, under a
 * [name] of its own on the server. To sync something new (a level exam's
 * results), write one of these and add it to [courseRecords].
 */
interface SyncRecord {
    /** Names the state and its format: a format an older app could not merge gets a new name. */
    val name: String

    /**
     * Merges what the server holds ([remote], null when it has none) into this
     * device's own and answers the result as it goes to the server, "" for
     * nothing. The merge must give the same answer on every device whatever
     * the order, and write the same state always as the same text.
     */
    suspend fun absorb(remote: String?): String
}

/** The server side of a sync; the app's is [com.glosso.app.api.GlossoApi]. */
interface SyncTransport {
    suspend fun pull(): Map<String, RemoteRecord>

    /** Answers the records that had changed on the server meanwhile. */
    suspend fun push(records: Map<String, RecordPush>): Map<String, RemoteRecord>
}

sealed interface SyncStatus {
    /** Not signed in, or the server does not sync: nothing to say. */
    data object Off : SyncStatus

    data object Saving : SyncStatus

    /** Everything on this device is on the server, since [at] (epoch milliseconds). */
    data class Saved(val at: Long) : SyncStatus

    /** There are changes the server has not got yet; they go when it can be reached. */
    data object Waiting : SyncStatus
}

/**
 * Keeps this device's records and the server's the same. Each round pulls,
 * lets every record merge, and pushes back what the merge changed; a push
 * that lost a race with another device simply goes round again. There is no
 * list of pending changes to lose: what is not yet on the server is the local
 * state itself, plus one stored flag saying so ([Memory.dirty]).
 *
 * Nothing here is awaited by a lesson: [changed] returns at once and all the
 * work happens on [scope].
 */
class SyncEngine(
    private val transport: SyncTransport,
    /** The records to sync, given the names the server already holds. */
    private val records: (remote: Set<String>) -> List<SyncRecord>,
    private val memory: Memory,
    private val scope: CoroutineScope,
    private val signedIn: () -> Boolean,
    /** The server no longer knows the session: signed out or the account was deleted elsewhere. */
    private val onSessionEnded: () -> Unit,
    private val now: () -> Long,
) {
    /** What must outlive the process. */
    interface Memory {
        /** True while this device holds changes the server may not have. */
        var dirty: Boolean
        var savedAt: Long
    }

    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Off)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private var waiting: Job? = null
    private var running = false
    private var changes = 0
    private var retry = FIRST_RETRY_MS

    /** The learner changed something: sync once they pause, so a run of answers is one upload. */
    fun changed() {
        if (!signedIn()) return
        changes++
        memory.dirty = true
        if (!running) schedule(DEBOUNCE_MS)
    }

    /** App start, sign-in, or the network is back: sync now. */
    fun kick() {
        if (!signedIn()) {
            waiting?.cancel()
            _status.value = SyncStatus.Off
            return
        }
        if (!running) schedule(0)
    }

    private fun schedule(delayMs: Long) {
        waiting?.cancel()
        waiting = scope.launch {
            delay(delayMs)
            waiting = null
            round()
        }
    }

    private suspend fun round() {
        if (running || !signedIn()) return
        running = true
        val seen = changes
        _status.value = SyncStatus.Saving
        val failure = try {
            exchange()
            null
        } catch (e: CancellationException) {
            running = false
            throw e
        } catch (e: Exception) {
            e
        }
        running = false
        when {
            failure == null -> {
                retry = FIRST_RETRY_MS
                if (changes == seen) memory.dirty = false
                memory.savedAt = now()
                _status.value = SyncStatus.Saved(memory.savedAt)
                if (changes != seen) schedule(DEBOUNCE_MS)
            }
            failure is ApiStatusException && failure.status == 401 -> {
                _status.value = SyncStatus.Off
                onSessionEnded()
            }
            // A server without sync (an older one, or one with no database): as if there were none. Asked again at the next start.
            failure is ApiStatusException && failure.status in NO_SYNC -> _status.value = SyncStatus.Off
            else -> {
                _status.value = if (memory.dirty) SyncStatus.Waiting else SyncStatus.Saved(memory.savedAt)
                schedule(retry)
                retry = (retry * 2).coerceAtMost(LAST_RETRY_MS)
            }
        }
    }

    private suspend fun exchange() {
        var remote = transport.pull()
        repeat(MAX_ROUNDS) {
            val push = HashMap<String, RecordPush>()
            for (record in records(remote.keys)) {
                val theirs = remote[record.name]
                val merged = record.absorb(theirs?.body)
                if (merged.isNotEmpty() && merged != theirs?.body) push[record.name] = RecordPush(theirs?.version ?: 0, merged)
            }
            if (push.isEmpty()) return
            val conflicts = transport.push(push)
            if (conflicts.isEmpty()) return
            remote = remote + conflicts
        }
        error("another device kept writing")
    }

    companion object {
        /** A pause this long ends a run of answers. */
        const val DEBOUNCE_MS = 5_000L
        const val FIRST_RETRY_MS = 30_000L
        const val LAST_RETRY_MS = 15 * 60_000L
        private const val MAX_ROUNDS = 4
        private val NO_SYNC = setOf(404, 405, 501, 503)
    }
}
