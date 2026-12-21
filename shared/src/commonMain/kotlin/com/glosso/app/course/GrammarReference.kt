package com.glosso.app.course

/*
 * The grammar reference: every rule of the course to look up, whether its unit was reached
 * or not. The syllabus names each unit's rules, so the list needs no unit file; a search also
 * reads the explanation of every unit kept on the device, and only the syllabus lines of the
 * rest, which the screen says. Pure: what to search is built once, a search is a scan of it.
 */

/**
 * One unit's rules as the reference lists them. [lines] are its grammar points, the first
 * one its title; [full] says its explanation was at hand and is searched too.
 */
data class GrammarEntry(val unit: UnitOutline, val number: Int, val lines: List<String>, val full: Boolean, private val haystack: String) {
    val title: String get() = lines.firstOrNull() ?: unit.title

    /** Every word of [query] is somewhere in the rule; case, accents and punctuation do not count. */
    fun matches(query: String): Boolean = normalizeAnswer(query).split(' ').all { it in haystack }
}

/** Everything a learner reads in an explanation, as plain text. */
fun explanationText(blocks: List<Block>): String = blocks.joinToString("\n") { block ->
    val rows = runCatching {
        if (block.type == "blocks") block.blockRows().map(::sentence) else block.tableRows().flatten()
    }.getOrDefault(emptyList())
    (listOfNotNull(block.md?.replace("*", ""), block.caption, block.native, block.wrong, block.right, block.why) + block.head + rows).joinToString("\n")
}

/**
 * The reference over the course [outline]: one entry per unit that names a rule, in course
 * order. [kept] holds the units whose content is at hand, by id.
 */
fun grammarIndex(outline: CourseOutline, kept: Map<String, CourseUnit>): List<GrammarEntry> {
    val numbers = HashMap<String, Int>()
    return outline.units.mapNotNull { unit ->
        val number = (numbers[unit.level] ?: 0) + 1
        numbers[unit.level] = number
        val content = kept[unit.id]
        val label = content?.focus?.label?.takeIf { it.isNotBlank() }
        // The unit's own label restates the syllabus lines: it is listed only when there are none, and searched always.
        val lines = unit.grammar.ifEmpty { listOfNotNull(label) }
        if (lines.isEmpty()) return@mapNotNull null
        val text = (lines + listOfNotNull(label, unit.title, content?.let { explanationText(it.explanation) })).joinToString("\n")
        GrammarEntry(unit, number, lines, content != null, normalizeAnswer(text))
    }
}

fun searchGrammar(entries: List<GrammarEntry>, query: String): List<GrammarEntry> =
    if (query.isBlank()) entries else entries.filter { it.matches(query) }
