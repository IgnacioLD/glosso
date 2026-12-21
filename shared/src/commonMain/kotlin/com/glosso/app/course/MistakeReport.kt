package com.glosso.app.course

/*
 * "Report a mistake": a message the learner sends from their own email app. Nothing here
 * talks to a server; the app only composes the text, and what is in it is what is sent.
 */

/** Where mistake reports go. */
const val REPORT_ADDRESS = "error@glossostudio.com"

/** The longest piece of content quoted in a report: enough to find it, short enough for a mail link. */
private const val QUOTE_LIMIT = 600

/**
 * The thing a learner reports: where it is ([unit], [step], [item]: an exercise id, a question
 * number, a word), what it [shown], and when it was answered what they [given] and what was [expected].
 */
data class ReportItem(
    val unit: String?,
    val step: String,
    val item: String? = null,
    val shown: String = "",
    val given: String? = null,
    val expected: String? = null,
)

/** What the build and the course add to every report. */
data class ReportContext(
    /** The language the course teaches, and the one its explanations are written in. */
    val course: String,
    val explanations: String,
    val uiLanguage: String,
    val version: String,
    val flavor: String,
)

data class MistakeReport(val subject: String, val body: String) {
    /** The link that opens the learner's email app on the message. */
    val mailto: String get() = "mailto:$REPORT_ADDRESS?subject=${mailEncode(subject)}&body=${mailEncode(body)}"

    /** The message as plain text, for a learner with no email app to paste. */
    val text: String get() = "$REPORT_ADDRESS\n$subject\n\n$body"
}

/**
 * The message for [item]: a subject that names it, then one line on what is sent ([privacy]),
 * what we need to find it, and [prompt] over the empty line the learner writes on.
 * [privacy] and [prompt] come in the learner's language; the labels are ours to read.
 */
fun mistakeReport(item: ReportItem, context: ReportContext, privacy: String, prompt: String): MistakeReport {
    val where = listOfNotNull(item.unit, item.step, item.item).joinToString(" ")
    fun quote(text: String) = text.trim().replace(Regex("\\s*\\n\\s*"), " / ").let { if (it.length > QUOTE_LIMIT) it.take(QUOTE_LIMIT) + "..." else it }
    val lines = listOfNotNull(
        "Course: ${context.course} (explanations: ${context.explanations})",
        "Interface: ${context.uiLanguage}",
        item.unit?.let { "Unit: $it" },
        "Step: ${item.step}",
        item.item?.let { "Item: $it" },
        item.shown.takeIf { it.isNotBlank() }?.let { "Shown: ${quote(it)}" },
        item.given?.takeIf { it.isNotBlank() }?.let { "Answer given: ${quote(it)}" },
        item.expected?.takeIf { it.isNotBlank() }?.let { "Answer expected: ${quote(it)}" },
        "App: ${context.version} (${context.flavor})",
    )
    return MistakeReport("Glosso mistake: $where", "$privacy\n\n${lines.joinToString("\n")}\n\n$prompt\n\n")
}

/** What an exercise shows, in one string: its prompt, sentence, translation and what it plays. */
fun shownOf(e: Exercise): String = listOfNotNull(e.prompt, e.text, e.native, e.audio?.let { "(audio) $it" }).joinToString("\n")

/** The answer an exercise expects: its first accepted answer, or the option that is right. */
fun expectedOf(e: Exercise): String? = e.answers.firstOrNull() ?: e.answer?.let(e.options::getOrNull)

/** An explanation as a report quotes it: each block numbered, with its kind and how it starts. */
fun blocksOf(blocks: List<Block>): String = blocks.mapIndexed { i, block ->
    "${i + 1} ${block.type}: " + explanationText(listOf(block)).replace('\n', ' ').take(60)
}.joinToString("\n")

/** Percent-encoding for a mail link (RFC 6068): UTF-8 bytes, a line break as CR LF. */
internal fun mailEncode(text: String): String = buildString {
    for (byte in text.replace("\r\n", "\n").replace("\n", "\r\n").encodeToByteArray()) {
        val c = byte.toInt().toChar()
        if (byte >= 0 && (c.isLetterOrDigit() || c in "-._~")) append(c)
        else append('%').append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
    }
}
