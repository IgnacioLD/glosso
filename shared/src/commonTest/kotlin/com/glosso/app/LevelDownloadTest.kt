package com.glosso.app

import com.glosso.engine.model.LessonModel
import kotlin.test.Test
import kotlin.test.assertEquals

class LevelDownloadTest {
    private fun lesson(id: String, level: String) = LessonModel(id = id, title = id, level = level)

    @Test
    fun theTappedLessonComesFirstThenTheRestOfItsLevelNotYetDownloaded() {
        val all = listOf(lesson("a1", "A1"), lesson("a2", "A1"), lesson("b1", "B1"), lesson("a3", "A1"))
        val picked = levelToDownload(all[1], all, downloaded = setOf("a3"))
        assertEquals(listOf("a2", "a1"), picked.map { it.id })
    }

    @Test
    fun aFullyDownloadedLevelLeavesNothing() {
        val all = listOf(lesson("a1", "A1"), lesson("a2", "A1"))
        assertEquals(emptyList(), levelToDownload(all[0], all, downloaded = setOf("a1", "a2")))
    }
}
