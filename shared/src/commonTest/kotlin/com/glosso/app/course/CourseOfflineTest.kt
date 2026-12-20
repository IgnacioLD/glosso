package com.glosso.app.course

import okio.FileSystem
import okio.Path
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CourseOfflineTest {

    private val fs = FileSystem.SYSTEM
    private val dir: Path = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "course-offline-${Random.nextLong()}").also { fs.createDirectories(it) }
    private val downloads = CourseDownloads(fs, dir)

    private fun unit(id: String, vararg clips: String) = CourseUnit(
        id = id, focus = Focus(), episode = Episode(), sound = Sound(), rehearsal = Rehearsal(), fluency = Fluency(),
        clips = clips.withIndex().associate { (i, path) -> "narrator|1|$id line $i" to path },
    )

    private fun put(path: String, text: String = "mp3") {
        val file = dir / path
        fs.createDirectories(file.parent!!)
        fs.write(file) { writeUtf8(text) }
    }

    private fun pack(level: String, vararg clips: String) = CoursePack("en", level, "v1", clips.toList())

    @Test
    fun `a level needs every clip of its units once`() {
        val units = listOf(unit("a1-u01", "course/audio/v/1/a.mp3", "course/audio/v/1/b.mp3"), unit("a1-u02", "course/audio/v/1/b.mp3", "course/audio/v/0.75/c.mp3"))
        assertEquals(listOf("course/audio/v/1/a.mp3", "course/audio/v/1/b.mp3", "course/audio/v/0.75/c.mp3"), levelClips(units))
    }

    @Test
    fun `a path that leaves the audio folder is not a clip`() {
        assertTrue(isCourseClip("course/audio/v/1/a.mp3"))
        listOf("course/audio/../../secret", "/course/audio/a.mp3", "audio/a.ogg", "course/en/A1/u01.json", "course/audio//a.mp3").forEach {
            assertFalse(isCourseClip(it), it)
        }
        assertEquals(emptyList(), levelClips(listOf(unit("a1-u01", "course/audio/../../secret"))))
    }

    @Test
    fun `a clip is found once it is whole on the device`() {
        assertNull(downloads.clip("course/audio/v/1/a.mp3"))
        put("course/audio/v/1/a.mp3.part")
        assertNull(downloads.clip("course/audio/v/1/a.mp3"))
        put("course/audio/v/1/a.mp3")
        assertEquals(dir / "course/audio/v/1/a.mp3", downloads.clip("course/audio/v/1/a.mp3"))
        put("course/audio/v/1/empty.mp3", "")
        assertNull(downloads.clip("course/audio/v/1/empty.mp3"))
        put("secret")
        assertNull(downloads.clip("course/audio/../../secret"))
    }

    @Test
    fun `a kept level is recorded with the room it takes`() {
        put("course/audio/v/1/a.mp3", "12345")
        put("course/audio/v/1/b.mp3", "123")
        val saved = downloads.save(pack("A1", "course/audio/v/1/a.mp3", "course/audio/v/1/b.mp3"))
        assertEquals(8, saved.bytes)
        assertEquals(listOf(saved), downloads.packs())
        downloads.remove(saved.key)
        assertEquals(emptyList(), downloads.packs())
    }

    @Test
    fun `removing a level frees its clips but not those another level plays`() {
        val a1 = pack("A1", "course/audio/v/1/a.mp3", "course/audio/v/1/shared.mp3")
        val a2 = pack("A2", "course/audio/v/1/shared.mp3", "course/audio/w/1/b.mp3")
        assertEquals(listOf("course/audio/v/1/a.mp3"), unusedClips(a1.clips + a2.clips, listOf(a2)))
        (a1.clips + a2.clips).forEach { put(it) }
        // A unit file lives beside the clips and is never swept.
        put("course/en/A1/u01.json")
        // A clip half fetched by a download that died goes with it.
        put("course/audio/v/1/half.mp3.part")
        put("course/audio/v/1/half.mp3.part.meta")
        // One still being fetched for a kept level stays.
        put("course/audio/w/1/b.mp3.part")

        downloads.sweep(listOf(a2))

        assertEquals(
            setOf("course/audio/v/1/shared.mp3", "course/audio/w/1/b.mp3", "course/audio/w/1/b.mp3.part", "course/en/A1/u01.json"),
            fs.listRecursively(dir).filter { fs.metadata(it).isRegularFile }.map { it.relativeTo(dir).toString() }.toSet(),
        )
    }

    @Test
    fun `removing the last level leaves no audio`() {
        put("course/audio/v/1/a.mp3")
        put("course/en/A1/u01.json")
        downloads.sweep(emptyList())
        assertFalse(fs.exists(dir / "course/audio"))
        assertTrue(fs.exists(dir / "course/en/A1/u01.json"))
    }
}
