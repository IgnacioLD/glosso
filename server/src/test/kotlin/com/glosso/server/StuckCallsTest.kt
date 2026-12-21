package com.glosso.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StuckCallsTest {

    @Test
    fun onlyOldUnfinishedCallsAreReportedAndOnlyOnce() {
        var now = 0L
        val calls = StuckCalls<String>(nowMs = { now })
        calls.started("answered", "GET /health")
        calls.started("stuck", "GET /v1/me")
        calls.finished("answered")
        now = 9_000
        calls.started("young", "GET /v1/config")
        now = 10_000

        val stuck = calls.sweep(olderThanMs = 5_000)

        assertEquals(listOf("stuck"), stuck.map { it.call })
        assertEquals("GET /v1/me", stuck.single().label)
        assertEquals(10_000, stuck.single().ageMs)
        assertTrue(calls.sweep(olderThanMs = 5_000).isEmpty())
    }
}
