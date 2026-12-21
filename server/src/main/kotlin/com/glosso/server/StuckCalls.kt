package com.glosso.server

import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.CallSetup
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val logger = KotlinLogging.logger("GlossoServer")

/** Calls that started and have not sent a response yet. */
internal class StuckCalls<K : Any>(private val nowMs: () -> Long = System::currentTimeMillis) {
    class Stuck<K>(val call: K, val label: String, val ageMs: Long)

    private class Started(val label: String, val atMs: Long)

    private val started = ConcurrentHashMap<K, Started>()

    fun started(call: K, label: String) {
        started[call] = Started(label, nowMs())
    }

    fun finished(call: K) {
        started.remove(call)
    }

    /** The calls older than [olderThanMs]. Each is handed back once and then forgotten. */
    fun sweep(olderThanMs: Long): List<Stuck<K>> {
        val now = nowMs()
        return started.entries
            .filter { now - it.value.atMs >= olderThanMs }
            .mapNotNull { (call, s) -> if (started.remove(call, s)) Stuck(call, s.label, now - s.atMs) else null }
    }
}

/**
 * Diagnostic: names the calls that never reach ResponseSent. Ktor's
 * `ktor_http_server_requests_active` gauge only goes down there, and in production
 * it drifts up by tens a day (2 to 489 in 12 days) with nothing in the access log
 * to say which calls. Remove once the cause is known.
 */
internal val StuckCallLog = createApplicationPlugin("StuckCallLog") {
    val calls = StuckCalls<ApplicationCall>()
    on(CallSetup) { call ->
        // The label is taken now: the request may be gone by the time it is reported.
        calls.started(call, "${call.request.httpMethod.value} ${sanitizeLogText(call.request.path(), 200)}")
    }
    on(ResponseSent) { call -> calls.finished(call) }
    application.launch {
        while (isActive) {
            delay(60_000)
            // 15 min: longer than the slowest real request, a model download on a bad line.
            for (stuck in calls.sweep(olderThanMs = 15 * 60_000L)) {
                val job = stuck.call.coroutineContext[Job]
                val state = when {
                    job == null -> "none"
                    job.isCancelled -> "cancelled"
                    job.isCompleted -> "completed"
                    else -> "active"
                }
                logger.warn {
                    "Call never finished: ${stuck.label} age=${stuck.ageMs / 1000}s job=$state " +
                        "committed=${stuck.call.response.isCommitted} status=${stuck.call.response.status()?.value}"
                }
            }
        }
    }
}
