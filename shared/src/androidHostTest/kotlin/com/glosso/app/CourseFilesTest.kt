package com.glosso.app

import com.glosso.app.course.COURSE_STEPS
import com.glosso.app.course.CourseRepository
import com.glosso.app.course.Ladder
import com.glosso.app.course.clipKey
import com.glosso.app.course.parseOutline
import com.glosso.app.course.parseUnit
import com.glosso.app.course.sentence
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The course files as the content pipeline builds them (fixtures copied from a real build). */
class CourseFilesTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResource("/course/$name")) { name }.readText()

    @Test
    fun `a built Spanish unit parses whole`() {
        val unit = parseUnit(fixture("es-A1-u01.json"))
        assertEquals("a1-u01", unit.id)
        assertEquals(11, unit.exercises.size)
        assertTrue(unit.extra.isNotEmpty())
        assertTrue(unit.episode.lines.first().native!!.isNotBlank())
        assertEquals(setOf("text", "table", "blocks", "contrast"), unit.explanation.map { it.type }.toSet())
        unit.explanation.filter { it.type == "blocks" }.forEach { assertTrue(it.blockRows().isNotEmpty()) }
        unit.explanation.filter { it.type == "table" }.forEach { assertTrue(it.tableRows().isNotEmpty()) }
        assertTrue(unit.fluency.items.isNotEmpty())
        assertEquals(4, unit.fluency.seconds)
    }

    @Test
    fun `every clip the steps play is in the unit`() {
        val unit = parseUnit(fixture("es-A1-u01.json"))
        val keys = buildList {
            unit.episode.lines.forEach { add(clipKey(it.speaker, it.en!!)); add(clipKey(it.speaker, it.en, slow = true)) }
            unit.discover.flatMap { it.examples }.forEach { add(clipKey("narrator", it)) }
            unit.explanation.filter { it.type == "blocks" }.flatMap { it.blockRows() }.forEach { add(clipKey("narrator", sentence(it))) }
            unit.explanation.filter { it.type == "contrast" }.forEach { add(clipKey("narrator", it.right!!)) }
            (unit.exercises + unit.extra).filter { it.audio != null && it.type != "discriminate" }.forEach { add(clipKey("narrator", it.audio!!)) }
            (unit.exercises + unit.extra).filter { it.type == "discriminate" }.forEach { e ->
                (1..e.voices).forEach { add(clipKey("variety$it", e.audio!!)) }
            }
            (unit.sound.listen.map { it.audio } + unit.sound.say).forEach { t -> (1..4).forEach { add(clipKey("variety$it", t)) } }
            unit.rehearsal.lines.filter { it.speaker != "you" }.forEach { add(clipKey(it.speaker, it.en!!)) }
            unit.library.flatMap { it.lines }.forEach { add(clipKey(it.speaker, it.en!!)) }
            unit.fluency.items.forEach { add(clipKey("narrator", it.audio)) }
        }
        val missing = keys.filter { it !in unit.clips }
        assertEquals(emptyList(), missing)
        assertTrue(unit.clips.values.all { it.startsWith("course/audio/") && it.endsWith(".mp3") })
    }

    @Test
    fun `the English build has no translations and still parses`() {
        val unit = parseUnit(fixture("en-A1-u01.json"))
        assertNull(unit.vocab.first().native)
        assertNull(unit.episode.lines.first().native)
        assertTrue(unit.exercises.none { it.type == "trap" })
        assertTrue(unit.explanation.first().md!!.isNotBlank())
    }

    @Test
    fun `the syllabus names the explanations' language and every unit`() {
        val outline = parseOutline(fixture("es-syllabus.json"))
        assertEquals("es", outline.native)
        assertEquals("a1-u01", outline.units.first().id)
        assertTrue(outline.units.all { it.title.isNotBlank() && it.task.isNotBlank() && it.canDo.isNotEmpty() })
        assertTrue(outline.story.characters.any { it.id == "lucia" })
    }

    @Test
    fun `a real unit's ladder grows by one same-tag extra after a mistake`() {
        val unit = parseUnit(fixture("es-A1-u01.json"))
        val first = Ladder.of(unit)
        val after = first.answered(correct = false, extra = unit.extra)
        assertEquals(unit.exercises.size + 1, after.queue.size)
        assertEquals(first.current.tag, after.queue[1].tag)
        assertTrue(after.queue[1] in unit.extra)
        assertEquals(unit.exercises.size, first.answered(correct = true, extra = unit.extra).queue.size)
    }

    @Test
    fun `a unit seen once opens again offline`() = runBlocking {
        val dir = Files.createTempDirectory("course").toOkioPath()
        val text = fixture("es-A1-u01.json")
        var online = true
        val repo = CourseRepository({ if (online) text else throw java.io.IOException("offline") }, FileSystem.SYSTEM, dir)
        val outline = parseOutline(fixture("es-syllabus.json")).units.first()
        repo.unit("es", outline)
        online = false
        assertNotNull(repo.unit("es", outline))
        assertEquals(8, COURSE_STEPS.size)
    }

    @Test
    fun `the mission asks for the learner's own rehearsal lines, one wording each`() {
        val lines = com.glosso.app.course.missionLines(parseUnit(fixture("es-A1-u01.json")))
        assertEquals("Hi, I'm Ana. Nice to meet you.", lines.first())
        assertEquals(lines.distinct(), lines)
        assertEquals(true, lines.none { " / " in it || it.isBlank() })
    }
}
