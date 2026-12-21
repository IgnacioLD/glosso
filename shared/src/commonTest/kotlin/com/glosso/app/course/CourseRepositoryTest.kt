package com.glosso.app.course

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.random.Random
import okio.FileSystem

class CourseRepositoryTest {

    private fun syllabus(native: String) =
        """{"language":"en","native":"$native","story":{"title":"T"},"units":[{"id":"a1-u01","level":"A1","title":"Hi"}]}"""

    @Test
    fun `the learner's language is used when it has a course`() = runTest {
        val asked = mutableListOf<String>()
        val repo = CourseRepository({ asked += it; syllabus("fr") }, null, null)
        val (language, outline) = assertNotNull(repo.outline("fr"))
        assertEquals("fr", language)
        assertEquals("fr", outline.native)
        assertEquals(listOf("course/fr/syllabus.json"), asked)
    }

    @Test
    fun `a language without a course falls back to English`() = runTest {
        val repo = CourseRepository({ if (it.startsWith("course/en/")) syllabus("en") else null }, null, null)
        assertEquals("en", repo.outline("pt")?.first)
    }

    @Test
    fun `a server from before the course has none, which is not an error`() = runTest {
        val repo = CourseRepository({ null }, null, null)
        assertNull(repo.outline("es"))
    }

    @Test
    fun `each course keeps its files apart, the English one where they always were`() = runTest {
        val fs = FileSystem.SYSTEM
        val root = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "course-cache-${Random.nextLong()}"
        fun repo(course: String) = CourseRepository({ syllabus(course) }, fs, courseFiles(root, course))
        repo("en").outline("es")
        repo("ru").outline("es")
        assertTrue(fs.exists(root / "course/es/syllabus.json"))
        assertTrue(fs.exists(root / "ru/course/es/syllabus.json"))
        assertEquals("en", parseOutline(fs.read(root / "course/es/syllabus.json") { readUtf8() }).native)
    }

    @Test
    fun `no connection and nothing kept is an error, not English`() = runTest {
        val repo = CourseRepository({ throw IllegalStateException("offline") }, null, null)
        assertFailsWith<IllegalStateException> { repo.outline("fr") }
    }

    @Test
    fun `a unit is read from its language and level folder`() = runTest {
        val asked = mutableListOf<String>()
        val repo = CourseRepository({ asked += it; null }, null, null)
        assertFailsWith<IllegalStateException> { repo.unit("es", UnitOutline("b1-u07", "B1", "x")) }
        assertEquals(listOf("course/es/B1/u07.json"), asked)
    }
}
