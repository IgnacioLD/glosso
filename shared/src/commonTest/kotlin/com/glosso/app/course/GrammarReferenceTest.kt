package com.glosso.app.course

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GrammarReferenceTest {

    private val explanation = parseUnit(
        """{"id":"a1-u01","focus":{"label":"to be: I am, you are"},"episode":{},"sound":{},"rehearsal":{},"fluency":{},
        "explanation":[
          {"type":"text","md":"En inglés, **ser** y **estar** son un solo verbo: **be**."},
          {"type":"table","caption":"El verbo be","head":["Forma larga","Forma corta"],"rows":[["I am","I'm"],["you are","you're"]]},
          {"type":"blocks","caption":"La pregunta","rows":[[{"role":"verb","text":"Are"},{"role":"subject","text":"you"},{"role":"rest","text":"from Leeds?"}]]},
          {"type":"contrast","es":"Soy de España.","wrong":"I from Spain.","right":"I'm from Spain.","why":"Falta el verbo."}
        ]}""",
    )

    private val outline = CourseOutline(
        story = Story(),
        units = listOf(
            UnitOutline("a1-u01", "A1", "Hola, soy Lucía", grammar = listOf("to be: I am, you are", "Preguntas con What y Where")),
            UnitOutline("a1-u02", "A1", "Mi familia", grammar = listOf("Posesivos: my, your, his, her")),
            UnitOutline("a2-u01", "A2", "El trabajo", grammar = listOf("Present simple")),
            UnitOutline("a2-u02", "A2", "Sin gramática"),
        ),
    )

    @Test
    fun `an explanation is searched in everything it shows`() {
        val text = explanationText(explanation.explanation)
        listOf("ser y estar son", "Forma corta", "you're", "Are you from Leeds?", "Soy de España.", "I from Spain.", "Falta el verbo.", "La pregunta")
            .forEach { assertTrue(it in text, it) }
        assertFalse("*" in text)
        assertEquals("", explanationText(listOf(Block("table", rows = JsonArray(emptyList())))))
    }

    @Test
    fun `every unit that names a rule is listed, numbered within its level`() {
        val index = grammarIndex(outline, emptyMap())
        assertEquals(listOf("a1-u01", "a1-u02", "a2-u01"), index.map { it.unit.id })
        assertEquals(listOf(1, 2, 1), index.map { it.number })
        assertEquals("to be: I am, you are", index[0].title)
        assertTrue(index.none { it.full })
    }

    @Test
    fun `a unit not on the device is found by its syllabus lines only`() {
        val index = grammarIndex(outline, emptyMap())
        assertEquals(listOf("a1-u01"), searchGrammar(index, "preguntas what").map { it.unit.id })
        assertEquals(listOf("a1-u01"), searchGrammar(index, "LUCIA").map { it.unit.id })
        assertTrue(searchGrammar(index, "estar").isEmpty())
        assertEquals(index, searchGrammar(index, "  "))
    }

    @Test
    fun `a unit on the device is found by its explanation, in either language`() {
        val index = grammarIndex(outline, mapOf("a1-u01" to explanation))
        assertTrue(index[0].full)
        assertFalse(index[1].full)
        assertEquals(listOf("a1-u01"), searchGrammar(index, "estar").map { it.unit.id })
        assertEquals(listOf("a1-u01"), searchGrammar(index, "espana from spain").map { it.unit.id })
        assertEquals(listOf("a1-u01"), searchGrammar(index, "you're").map { it.unit.id })
        assertTrue(searchGrammar(index, "estar posesivos").isEmpty())
        assertEquals(listOf("to be: I am, you are", "Preguntas con What y Where"), index[0].lines)
    }

    @Test
    fun `the reference never asks the server for a unit`() = runTest {
        val asked = mutableListOf<String>()
        val repo = CourseRepository({ asked += it; null }, null, null)
        assertNull(repo.keptUnit("es", outline.units.first()))
        assertTrue(asked.isEmpty())
    }
}
