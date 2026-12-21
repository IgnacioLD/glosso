package com.glosso.app.tutor

import com.glosso.app.PassPurchase
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TutorProTest {

    private val purchase = PassPurchase("patron_month", "token-1")
    private val redeemed = """{"code":"GLOSSO-1-sig","lastDay":"2027-01-19"}"""
    private val finished = mutableListOf<PassPurchase>()

    @Test
    fun aPaidPassIsConfirmedKeptAndOnlyThenFinished() = runTest {
        freshTutorStore()
        val outcome = TutorPro.confirm(purchase, glossoApi { json(redeemed) }) {
            assertNotNull(TutorStore.proCode(), "the code is on the device before the store may forget the purchase")
            finished += it
        }
        assertEquals(ProOutcome.ACTIVE, outcome)
        assertEquals("GLOSSO-1-sig", TutorStore.proCode())
        assertEquals("2027-01-19", TutorStore.settings.value.proUntil)
        assertEquals(listOf(purchase), finished)
    }

    @Test
    fun aPassTheServerCouldNotConfirmStaysOpenForTheNextStart() = runTest {
        freshTutorStore()
        assertEquals(ProOutcome.LATER, TutorPro.confirm(purchase, glossoApi { respondError(HttpStatusCode.BadGateway) }) { finished += it })
        assertEquals(ProOutcome.LATER, TutorPro.confirm(purchase, glossoApi { throw RuntimeException("offline") }) { finished += it })
        assertNull(TutorStore.proCode())
        assertTrue(finished.isEmpty(), "finishing it would let the store forget a paid pass")
    }

    @Test
    fun aCodeTheDeviceCannotKeepIsNotFinishedEither() = runTest {
        freshTutorStore(seal = { null })
        assertEquals(ProOutcome.LATER, TutorPro.confirm(purchase, glossoApi { json(redeemed) }) { finished += it })
        assertTrue(finished.isEmpty())
    }

    @Test
    fun anEndedPassIsFinishedSoANewOneCanBeBoughtAndAPendingOneWaits() = runTest {
        freshTutorStore()
        val expired = glossoApi { json("""{"error":"x","code":"purchase_expired"}""", HttpStatusCode.Gone) }
        assertEquals(ProOutcome.FAILED, TutorPro.confirm(purchase, expired) { finished += it })
        assertEquals(listOf(purchase), finished)
        assertNull(TutorStore.proCode())

        finished.clear()
        val pending = glossoApi { json("""{"error":"x","code":"purchase_pending"}""", HttpStatusCode.Conflict) }
        assertEquals(ProOutcome.PENDING, TutorPro.confirm(purchase, pending) { finished += it })
        val invalid = glossoApi { json("""{"error":"x","code":"purchase_invalid"}""", HttpStatusCode.Forbidden) }
        assertEquals(ProOutcome.FAILED, TutorPro.confirm(purchase, invalid) { finished += it })
        assertTrue(finished.isEmpty())
    }
}
