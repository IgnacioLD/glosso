package com.glosso.app.course

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MistakeReportTest {

    private val context = ReportContext(course = "en", explanations = "es", uiLanguage = "es", version = "2.6.0", flavor = "fdroid")
    private val gap = Exercise("e12", "gap", tag = "be", text = "I ___ from Valencia.", answers = listOf("am", "'m"))

    @Test
    fun `a report names the item and carries what finds it, then the line to write on`() {
        val item = ReportItem("a1-u01", "practice", gap.id, shownOf(gap), given = "is", expected = expectedOf(gap))
        val report = mistakeReport(item, context, privacy = "Solo se envía esto.", prompt = "¿Qué está mal?")
        assertEquals("Glosso mistake: a1-u01 practice e12", report.subject)
        assertEquals(
            """
            Solo se envía esto.

            Course: en (explanations: es)
            Interface: es
            Unit: a1-u01
            Step: practice
            Item: e12
            Shown: I ___ from Valencia.
            Answer given: is
            Answer expected: am
            App: 2.6.0 (fdroid)

            ¿Qué está mal?


            """.trimIndent(),
            report.body,
        )
    }

    @Test
    fun `what was not answered or has no unit is left out, and long text is cut`() {
        val report = mistakeReport(ReportItem(null, "level test", shown = "x".repeat(2000), given = " "), context, "p", "q")
        assertEquals("Glosso mistake: level test", report.subject)
        assertFalse("Unit:" in report.body || "Item:" in report.body || "Answer" in report.body)
        assertTrue(report.body.length < 1200)
        assertTrue("Shown: " + "x".repeat(900) + "..." in report.body)
    }

    @Test
    fun `the mail link goes to the one address and survives accents, spaces and line breaks`() {
        val report = MistakeReport("Glosso mistake: a1-u01", "¿Qué?\nI'm & you = 100%")
        assertEquals(
            "mailto:error@glossostudio.com?subject=Glosso%20mistake%3A%20a1-u01&body=%C2%BFQu%C3%A9%3F%0D%0AI%27m%20%26%20you%20%3D%20100%25",
            report.mailto,
        )
        assertTrue(report.text.startsWith("$REPORT_ADDRESS\nGlosso mistake: a1-u01\n\n"))
    }

    @Test
    fun `an exercise and an explanation are quoted by what they show`() {
        val choice = Exercise("e1", "interpret", audio = "Hi, I'm Tom.", prompt = "Who is it?", options = listOf("Tom", "Sam"), answer = 0)
        assertEquals("Who is it?\n(audio) Hi, I'm Tom.", shownOf(choice))
        assertEquals("Tom", expectedOf(choice))
        assertEquals("am", expectedOf(gap))
        val blocks = listOf(Block("text", md = "Use **am** with I."), Block("contrast", wrong = "I from Spain.", right = "I'm from Spain."))
        assertEquals("1 text: Use am with I.\n2 contrast: I from Spain. I'm from Spain.", blocksOf(blocks))
    }
}
