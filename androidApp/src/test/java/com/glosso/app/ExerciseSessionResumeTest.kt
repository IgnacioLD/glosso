package com.glosso.app

import com.glosso.engine.model.ExerciseModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExerciseSessionResumeTest {

    private val exercises = (1..4).map { ExerciseModel(id = "e$it", type = "multiple-choice", prompt = "p") }

    @Test
    fun `a resumed set skips what was settled and keeps it as progress`() {
        val session = ExerciseSession(exercises, done = setOf("e1", "e2"))

        assertEquals("e3", session.current?.id)
        assertEquals(3, session.number)
        assertEquals(0.5f, session.progress)
    }

    @Test
    fun `each exercise is reported once it settles, a retry only when it hits the limit`() {
        val settled = mutableListOf<String>()
        val session = ExerciseSession(exercises.take(2), maxAttempts = 2, onSettled = { settled += it })

        session.submit(false); session.advance() // e1 missed once: back of the queue
        session.submit(true); session.advance() // e2 right
        session.submit(false); session.advance() // e1 missed twice: settled

        assertEquals(listOf("e2", "e1"), settled)
        assertNull(session.current)
    }

    @Test
    fun `a set settled in full resumes finished`() {
        val session = ExerciseSession(exercises, done = exercises.map { it.id }.toSet())

        assertNull(session.current)
        assertEquals(1f, session.progress)
    }
}
