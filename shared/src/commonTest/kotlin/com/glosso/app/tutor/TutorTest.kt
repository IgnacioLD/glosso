package com.glosso.app.tutor

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TutorTest {
    @Test
    fun theTutorMovesTheStartAtMostOneLevel() {
        assertEquals("B2", refinedLevel("B1", "B2"))
        assertEquals("B2", refinedLevel("B1", "C1"), "two up is one up")
        assertEquals("A2", refinedLevel("B1", "A1"), "two down is one down")
        assertEquals("B1", refinedLevel("B1", "B1"))
        assertEquals("B1", refinedLevel("B1", null), "no verdict keeps the test's level")
        assertEquals("B1", refinedLevel("B1", "C2"), "an unknown level is no verdict")
    }

    @Test
    fun theLevelFitPointsOneLevelAwayWithinTheCourse() {
        assertEquals("B2", tutorLevel("B1", "too_easy"))
        assertEquals("A2", tutorLevel("B1", "too_hard"))
        assertEquals("B1", tutorLevel("B1", "right"))
        assertEquals("A1", tutorLevel("A1", "too_hard"))
        assertEquals("C1", tutorLevel("C1", "too_easy"))
        assertNull(tutorLevel("B1", ""))
        assertNull(tutorLevel("B1", "maybe"))
    }

    @Test
    fun readsTheServerEvents() {
        assertEquals(ServerEvent.Ready, parseEvent("""{"type":"session_ready","call_id":"c"}"""))
        val audio = assertIs<ServerEvent.Audio>(parseEvent("""{"type":"audio_output","audio":"${Base64.encode(byteArrayOf(1, 2, 3, 4))}"}"""))
        assertContentEquals(byteArrayOf(1, 2, 3, 4), audio.pcm)
        assertEquals(ServerEvent.ClearAudio, parseEvent("""{"type":"audio_output_clear"}"""))
        assertEquals(ServerEvent.TurnStarted(tutor = true), parseEvent("""{"type":"turn_started","role":"assistant"}"""))
        assertEquals(ServerEvent.TurnEnded(tutor = false, text = "hello"), parseEvent("""{"type":"turn_ended","role":"user","text":"  hello "}"""))
        assertEquals(ServerEvent.Error(fatal = true, message = "x"), parseEvent("""{"type":"error","fatal":true,"message":"x"}"""))
        assertEquals(ServerEvent.Other, parseEvent("""{"type":"something_new","x":1}"""))
        assertEquals(ServerEvent.Other, parseEvent("not json"))
        assertEquals(ServerEvent.Other, parseEvent("""{"type":"audio_output","audio":"%%%"}"""), "broken audio is skipped")
    }

    @Test
    fun theReportArrivesAsAnObjectOrAString() {
        val call = assertIs<ServerEvent.ToolCall>(parseEvent(
            """{"type":"client_tool_call","tool_call_id":"t1","tool_name":"tutor_report","expects_response":true,"parameters":"{\"level_fit\":\"too_easy\"}"}""",
        ))
        assertEquals("too_easy", call.parameters.text("level_fit"))
        assertTrue(call.expectsResponse)
        val inline = assertIs<ServerEvent.ToolCall>(parseEvent(
            """{"type":"client_tool_call","tool_call_id":"t2","tool_name":"tutor_report","parameters":{"level_fit":"right"}}""",
        ))
        assertEquals("right", inline.parameters.text("level_fit"))
        val broken = assertIs<ServerEvent.ToolCall>(parseEvent("""{"type":"client_tool_call","tool_call_id":"t3","tool_name":"x","parameters":"not json"}"""))
        assertTrue(broken.parameters.isEmpty())
    }

    @Test
    fun theClientMessagesAreTheProtocolsOwn() {
        assertTrue(""""input_format":"pcm_16000"""" in SESSION_CREATE)
        assertEquals("""{"type":"audio_input","audio":"AQI="}""", audioInput(byteArrayOf(1, 2)))
        assertEquals("""{"type":"client_tool_result","tool_call_id":"t1","result":"saved"}""", toolResult("t1"))
    }
}
