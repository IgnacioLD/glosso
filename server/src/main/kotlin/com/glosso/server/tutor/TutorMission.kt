package com.glosso.server.tutor

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.Locale

/** What the tutor needs from one course unit; read from the built course files, never from the client. */
data class Mission(
    val courseLanguage: String,
    val nativeLanguage: String,
    val level: String,
    val title: String,
    val task: String,
    val canDo: List<String>,
    val grammar: List<String>,
    val chunks: List<String>,
    val vocab: List<String>,
    val rehearsal: List<String>,
)

/** `GET /v1/tutor/prompt`: the tutor's instructions for an app that calls a model with the learner's own key. */
@Serializable
data class TutorPrompt(
    val system: String,
    /** The user message that makes the tutor open the scene, before the learner has said anything. */
    val opening: String,
    /** Sent as one more system message on the tutor's last turn. */
    val closing: String,
    val maxTurns: Int,
    val maxMessageChars: Int,
    val maxOutputTokens: Int,
)

const val OPENING_CUE = "(The learner has just arrived. Start the scene.)"
const val CLOSING_CUE = "This is your last turn: close the conversation now, as described under Ending."

private val COURSE = Regex("^[a-z]{2,3}$")
private val NATIVE = Regex("^[a-z]{2,3}(-[A-Za-z]{2,4})?$")
private val UNIT = Regex("^[a-z][0-9]-u[0-9]{2}$")
private const val MAX_VOCAB = 60
private const val MAX_REHEARSAL = 12

private val lenient = Json { ignoreUnknownKeys = true }

/**
 * The mission of [unitId] in the course that teaches [course] to speakers of [native]
 * (`content/<course>/course/<native>/` under the assets), or null when there is none.
 * The ids are checked against fixed patterns, so they cannot name a path outside the course.
 */
fun loadMission(assetsDir: File, course: String, native: String, unitId: String): Mission? {
    if (!COURSE.matches(course) || !NATIVE.matches(native) || !UNIT.matches(unitId)) return null
    val dir = File(assetsDir, "content/$course/course/$native")
    val syllabus = readObject(File(dir, "syllabus.json")) ?: return null
    val outline = (syllabus["units"] as? JsonArray)?.filterIsInstance<JsonObject>()
        ?.firstOrNull { it.string("id") == unitId } ?: return null
    val level = outline.string("level")?.takeIf { Regex("^[A-C][12]$").matches(it) } ?: return null
    val task = outline.string("task")?.takeIf { it.isNotBlank() } ?: return null
    val unit = readObject(File(dir, "$level/${unitId.substringAfter('-')}.json"))
    // The course files name the learned language's text `en` whatever the language is.
    val rehearsal = ((unit?.get("rehearsal") as? JsonObject)?.get("lines") as? JsonArray).orEmpty()
        .filterIsInstance<JsonObject>().take(MAX_REHEARSAL).mapNotNull { line ->
            val text = line.string("en") ?: line.string("model") ?: return@mapNotNull null
            (if (line.string("speaker") == "you") "Learner: " else "Partner: ") + text
        }
    return Mission(
        courseLanguage = languageName(syllabus.string("language") ?: course),
        nativeLanguage = languageName(native),
        level = level,
        title = outline.string("title").orEmpty(),
        task = task,
        canDo = outline.strings("can_do"),
        grammar = outline.strings("grammar").ifEmpty {
            listOfNotNull((unit?.get("focus") as? JsonObject)?.string("label"))
        },
        chunks = outline.strings("chunks"),
        vocab = (unit?.get("vocab") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .mapNotNull { it.string("en") }.take(MAX_VOCAB),
        rehearsal = rehearsal,
    )
}

/** The system prompt (resources/tutor/chat.md) for [mission]; the same text for the server's own calls and for `GET /v1/tutor/prompt`. */
fun tutorSystemPrompt(mission: Mission, maxTurns: Int): String = mapOf(
    "course_language" to mission.courseLanguage,
    "native_language" to mission.nativeLanguage,
    "level" to mission.level,
    "title" to mission.title,
    "task" to mission.task,
    "can_do" to mission.canDo.joinToString("\n") { "- $it" }.ifEmpty { "- the task above" },
    "grammar" to mission.grammar.joinToString("; ").ifEmpty { "(none listed)" },
    "chunks" to mission.chunks.joinToString("; ").ifEmpty { "(none listed)" },
    "vocab" to mission.vocab.joinToString(", ").ifEmpty { "(none listed)" },
    "rehearsal" to mission.rehearsal.joinToString("\n").ifEmpty { "(none)" },
    "max_turns" to maxTurns.toString(),
).entries.fold(TEMPLATE) { text, (key, value) -> text.replace("{{$key}}", value) }

private val TEMPLATE: String by lazy {
    Mission::class.java.getResource("/tutor/chat.md")!!.readText()
}

/** "es" to "Spanish": the prompt names languages in English, the language it is written in. */
private fun languageName(code: String): String =
    Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifBlank { code }

private fun readObject(file: File): JsonObject? =
    if (file.isFile) runCatching { lenient.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull() else null

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
