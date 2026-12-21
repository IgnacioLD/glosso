package com.glosso.app.course

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/*
 * A course (English, "a year in Bristol"; Russian, "a year in Saint Petersburg"): the built
 * files the content pipeline publishes as assets under the content folder of the language
 * taught (course/<lang>/syllabus.json, course/<lang>/<level>/uNN.json).
 * Explanations come in the learner's language (`<lang>`); the fields named `en` hold the
 * text in the language taught whatever it is, those named `es` that learner's translation,
 * null in the English course's `en` build.
 */

/** Lenient on purpose: a field the app does not know is skipped, a null falls back to its default. */
internal val CourseJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
}

/** syllabus.json: the story and every unit's outline. */
@Serializable
data class CourseOutline(
    val language: String = "en",
    /** The language the explanations are written in. */
    val native: String = "en",
    val story: Story,
    val units: List<UnitOutline>,
) {
    /** The course's levels, easiest first: the ones its units have, nothing promised beyond them. */
    val levels: List<String> get() = units.map { it.level }.distinct()
}

@Serializable
data class Story(val title: String = "", val premise: String = "", val characters: List<Character> = emptyList())

@Serializable
data class Character(val id: String, val name: String, val role: String = "", val minor: Boolean = false)

@Serializable
data class UnitOutline(
    val id: String,
    val level: String,
    val title: String,
    @SerialName("can_do") val canDo: List<String> = emptyList(),
    /** The speaking task, as the learner reads it before the (future) tutor call. */
    val task: String = "",
    /** The grammar points the unit teaches, one a line, in the learner's language. */
    val grammar: List<String> = emptyList(),
)

/** One unit's content; docs/PEDAGOGIA.md in Glossaria explains each part. */
@Serializable
data class CourseUnit(
    val id: String,
    val focus: Focus,
    val vocab: List<Word> = emptyList(),
    val episode: Episode,
    val discover: List<Question> = emptyList(),
    val explanation: List<Block> = emptyList(),
    /** The core ladder, served to everyone. */
    val exercises: List<Exercise> = emptyList(),
    /** More of the same tags, served one at a time only after a mistake. */
    val extra: List<Exercise> = emptyList(),
    val sound: Sound,
    val rehearsal: Rehearsal,
    val library: List<Reading> = emptyList(),
    val fluency: Fluency,
    /** "<speaker>|<speed>|<text>" to the clip's asset path; see [clipKey]. */
    val clips: Map<String, String> = emptyMap(),
)

@Serializable
data class Focus(val label: String = "", val pattern: String = "")

@Serializable
data class Word(val en: String, @SerialName("es") val native: String? = null)

@Serializable
data class StoryLine(
    val speaker: String,
    val en: String? = null,
    @SerialName("es") val native: String? = null,
    val cue: String? = null,
    val model: String? = null,
    val expect: String? = null,
)

@Serializable
data class Episode(val title: String = "", val scene: String = "", val lines: List<StoryLine> = emptyList(), val questions: List<Question> = emptyList())

/** A multiple-choice question: comprehension (`q`) or discovery (`question` over `examples`). */
@Serializable
data class Question(
    val q: String? = null,
    val question: String? = null,
    val examples: List<String> = emptyList(),
    val options: List<String> = emptyList(),
    val answer: Int = 0,
    val why: String = "",
) {
    val prompt: String get() = q ?: question.orEmpty()
}

/** One piece of an explanation: text (bold and italic marks only), table, sentence blocks or a native-English contrast. */
@Serializable
data class Block(
    val type: String,
    val md: String? = null,
    val caption: String? = null,
    val head: List<String> = emptyList(),
    /** Table rows of cells; a "blocks" diagram has rows of [Piece] instead (see [blockRows]). */
    val rows: JsonArray = JsonArray(emptyList()),
    val highlight: List<List<Int>> = emptyList(),
    @SerialName("es") val native: String? = null,
    val wrong: String? = null,
    val right: String? = null,
    val why: String? = null,
) {
    fun tableRows(): List<List<String>> = rows.map { row -> (row as JsonArray).map { (it as JsonPrimitive).content } }

    fun blockRows(): List<List<Piece>> = rows.map { row ->
        (row as JsonArray).map { CourseJson.decodeFromJsonElement(Piece.serializer(), it) }
    }
}

/** A coloured block of a sentence diagram; each role has the same colour everywhere. */
@Serializable
data class Piece(val role: String, val text: String)

@Serializable
data class Exercise(
    val id: String,
    val type: String,
    val tag: String = "",
    val why: String = "",
    val prompt: String? = null,
    val audio: String? = null,
    val text: String? = null,
    @SerialName("es") val native: String? = null,
    val words: List<String> = emptyList(),
    val options: List<String> = emptyList(),
    val answer: Int? = null,
    val answers: List<String> = emptyList(),
    val voices: Int = 1,
    val expect: String? = null,
    val model: String? = null,
)

@Serializable
data class Sound(val focus: String = "", val explain: String = "", val listen: List<Listen> = emptyList(), val say: List<String> = emptyList())

/** A listening item of the sound step: how many syllables (`syllables`), or which of `options` was said (`answer`). */
@Serializable
data class Listen(
    val audio: String,
    val syllables: Int = 0,
    val prompt: String? = null,
    val options: List<String> = emptyList(),
    val answer: Int = 0,
    val why: String? = null,
)

@Serializable
data class Rehearsal(val intro: String = "", val lines: List<StoryLine> = emptyList())

@Serializable
data class Reading(val id: String, val kind: String = "", val title: String = "", val lines: List<StoryLine> = emptyList(), val glossed: Map<String, String> = emptyMap())

@Serializable
data class Fluency(val intro: String = "", val seconds: Int = 4, val items: List<FluencyItem> = emptyList())

@Serializable
data class FluencyItem(val audio: String, val accept: String = "")

internal fun parseOutline(text: String): CourseOutline = CourseJson.decodeFromString(CourseOutline.serializer(), text)

internal fun parseUnit(text: String): CourseUnit = CourseJson.decodeFromString(CourseUnit.serializer(), text)
