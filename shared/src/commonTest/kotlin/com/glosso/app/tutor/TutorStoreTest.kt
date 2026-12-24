package com.glosso.app.tutor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TutorStoreTest {

    @Test
    fun theKeyIsWrittenWrappedAndReadBackOnlyForOpenRouter() {
        val store = freshTutorStore()
        assertTrue(TutorStore.saveOwnKey(" sk-or-v1-0123456789abcdef "))
        assertTrue(TutorStore.settings.value.ownKey)
        assertEquals("sealed:sk-or-v1-0123456789abcdef", store.values["own_key"])
        assertEquals("sk-or-v1-0123456789abcdef", TutorStore.ownKey())
        assertFalse("sk-or-v1" in TutorStore.settings.value.toString(), "what the screens read never holds the key")
        TutorStore.removeOwnKey()
        assertNull(TutorStore.ownKey())
        assertFalse("own_key" in store.values)
    }

    @Test
    fun aKeyTheDeviceCannotProtectIsNotKept() {
        val store = freshTutorStore(seal = { null })
        assertFalse(TutorStore.saveOwnKey("sk-or-v1-0123456789abcdef"))
        assertFalse(TutorStore.settings.value.ownKey)
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun aKeyWrappedOnAnotherDeviceIsNoKey() {
        val store = freshTutorStore()
        store.values["own_key"] = "bytes this device cannot open"
        TutorStore.use(store, { "sealed:$it" }) { null }
        assertNull(TutorStore.ownKey())
        assertFalse(TutorStore.settings.value.ownKey)
    }

    @Test
    fun savingAKeyEndsTheSignInThatMadeIt() {
        val store = freshTutorStore()
        assertTrue(TutorStore.startSignIn("verifier-1"))
        assertEquals("verifier-1", TutorStore.signInVerifier())
        TutorStore.saveOwnKey("sk-or-v1-0123456789abcdef")
        assertNull(TutorStore.signInVerifier())
        assertFalse("sign_in_verifier" in store.values)
    }

    @Test
    fun aPassLastsThroughItsLastDayAndIsForgottenTheDayAfter() {
        val store = freshTutorStore()
        assertTrue(TutorStore.savePro("GLOSSO-1-sig", "2027-01-20"))
        assertEquals("sealed:GLOSSO-1-sig", store.values["pro_code"])
        TutorStore.today = { 20_838 } // 2027-01-20
        TutorStore.dropEndedPro()
        assertEquals("GLOSSO-1-sig", TutorStore.proCode())
        assertEquals("2027-01-20", TutorStore.settings.value.proUntil)
        TutorStore.today = { 20_839 }
        TutorStore.dropEndedPro()
        assertNull(TutorStore.proCode())
        assertNull(TutorStore.settings.value.proUntil)
    }

    @Test
    fun goalsCountForTheirUtcDayOnly() {
        freshTutorStore()
        assertEquals(0, TutorStore.goalsDone())
        assertEquals(1, TutorStore.goalsDone(nothingDue = true), "a review with nothing left to ask is a review done")
        TutorStore.stepCompleted()
        assertEquals(1, TutorStore.goalsDone())
        TutorStore.reviewFinished()
        assertEquals(2, TutorStore.goalsDone())
        assertEquals(2, TutorStore.goalsDone(nothingDue = true))
        TutorStore.today = { 20_001 }
        assertEquals(0, TutorStore.goalsDone(), "yesterday's goals earn nothing today")
    }

    @Test
    fun theChoicesSurviveARestart() {
        val store = freshTutorStore()
        TutorStore.markKnown(on = true)
        TutorStore.setVoiceOn(true)
        TutorStore.setVoice("hexgrad/kokoro-82m|bf_emma")
        TutorStore.setListener("elevenlabs/scribe-v2")
        TutorStore.use(store, { "sealed:$it" }) { it.removePrefix("sealed:") }
        assertEquals(
            TutorSettings(known = true, on = true, voiceOn = true, voiceAsked = true, voice = "hexgrad/kokoro-82m|bf_emma", listener = "elevenlabs/scribe-v2"),
            TutorStore.settings.value,
        )
    }
}
