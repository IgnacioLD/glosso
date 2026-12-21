package com.glosso.app.course

import com.glosso.app.platform.KeyValueStore
import com.glosso.app.platform.PlatformContext
import com.glosso.app.platform.keyValueStore
import com.glosso.app.platform.todayEpochDay
import com.glosso.engine.lesson.RecallScheduler
import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/*
 * Spaced review of the course. Two things come back: every word of a unit the learner
 * finished, and each exercise they got wrong in practice. Both climb the ladder of the old
 * lessons' recall ([RecallScheduler]: 1, 3, 7, 16 and 35 days after each right answer; a wrong
 * one starts again tomorrow). A word recalled past the last rung is known and stops coming
 * back. A failed exercise leaves after [GRAMMAR_STEPS] right answers in a row, and each time
 * it is failed again another exercise of the same grammar point joins it. New words enter
 * [NEW_PER_DAY] a day, in course order. Pure: days in, days out, no clock, no content fetch.
 */

const val WORD = 'w'
const val GRAMMAR = 'g'

/** How many words start their review on one day: a unit brings up to ninety. */
const val NEW_PER_DAY = 10

/** The items of one session: a few minutes. */
const val SESSION_SIZE = 15

/** Right answers in a row after which a failed exercise stops coming back. */
const val GRAMMAR_STEPS = 3

/** From this rung a word is asked the hard way: its meaning is shown and the learner types it. */
const val PRODUCE_STEP = 2

/** From this rung a word counts as known: it was recalled after a week away. */
const val KNOWN_STEP = 3

/** The due day of a word that no longer comes back. */
const val NEVER = 99_999L

/** One thing that comes back: a word of [unit] ([id] is the word) or one of its exercises ([id] is the exercise's). */
data class ReviewItem(
    val unit: String,
    val kind: Char,
    val id: String,
    /** How many rungs of [RecallScheduler.LADDER] it has passed. */
    val step: Int = 0,
    /** Epoch day it is next asked on. */
    val due: Long,
    /** How many times it was answered wrong. */
    val lapses: Int = 0,
    /** Epoch second it last changed on a device, for the sync between devices; 0 from before there was one. */
    val at: Long = 0,
    /** Epoch second it last came back from being retired: a later mark as known elsewhere still wins, an older one does not. */
    val back: Long = 0,
) {
    val key: String get() = "$unit\t$kind\t$id"
    val retired: Boolean get() = due >= NEVER
}

/** Whether the course has meanings to ask words by: the build written in the language it teaches has none. */
val CourseOutline.asksWords: Boolean get() = native != language

enum class WordState { NEW, LEARNING, KNOWN }

/** New until answered once, known once recalled after a week away or marked so by the learner. */
val ReviewItem.state: WordState
    get() = when {
        retired || step >= KNOWN_STEP -> WordState.KNOWN
        step == 0 && lapses == 0 -> WordState.NEW
        else -> WordState.LEARNING
    }

/** An exercise review can ask: answered on screen and checked by the app, with nothing to listen to. */
fun reviewable(e: Exercise): Boolean = e.audio == null && when (kindOf(e)) {
    ExerciseKind.CHOICE -> e.options.size > 1 && e.answer != null
    ExerciseKind.WRITTEN -> e.answers.isNotEmpty()
    ExerciseKind.ORDER -> e.words.isNotEmpty() && e.answers.isNotEmpty()
    ExerciseKind.SPOKEN -> false
}

private fun List<ReviewItem>.replaced(old: ReviewItem, new: ReviewItem?): List<ReviewItem> =
    mapNotNull { if (it.key == old.key) new else it }

/**
 * [items] with the words of [unit] that are not there yet, the first ones due on [from] and
 * [perDay] a day after that, after the new words already waiting. Only a word with a meaning
 * can be asked, and a word another unit already brought is not asked twice.
 */
fun scheduleWords(items: List<ReviewItem>, unit: CourseUnit, from: Long, perDay: Int = NEW_PER_DAY): List<ReviewItem> {
    val have = items.filter { it.kind == WORD }.mapTo(HashSet()) { it.id.lowercase() }
    val fresh = unit.vocab.filter { !it.native.isNullOrBlank() && it.en.isNotBlank() && '\n' !in it.en && have.add(it.en.lowercase()) }
    if (fresh.isEmpty()) return items
    val load = HashMap<Long, Int>()
    items.forEach { if (it.kind == WORD && it.state == WordState.NEW && it.due >= from) load[it.due] = (load[it.due] ?: 0) + 1 }
    var day = from
    return items + fresh.map { word ->
        while ((load[day] ?: 0) >= perDay) day++
        load[day] = (load[day] ?: 0) + 1
        ReviewItem(unit.id, WORD, word.en, due = day)
    }
}

/** [items] without those of [unit] whose word or exercise its content no longer has. An empty unit file drops nothing. */
fun dropVanished(items: List<ReviewItem>, unit: CourseUnit): List<ReviewItem> {
    if (unit.vocab.isEmpty() && unit.exercises.isEmpty()) return items
    val words = unit.vocab.mapTo(HashSet()) { it.en }
    val exercises = (unit.exercises + unit.extra).filter(::reviewable).mapTo(HashSet()) { it.id }
    return items.filter { it.unit != unit.id || it.id in if (it.kind == WORD) words else exercises }
}

/** [items] without those of units the course no longer has. */
fun dropMissingUnits(items: List<ReviewItem>, units: Set<String>): List<ReviewItem> =
    if (units.isEmpty()) items else items.filter { it.unit in units }

/** [items] after [exercise] of [unit] was got wrong in practice: it is asked again tomorrow. */
fun failedInPractice(items: List<ReviewItem>, unit: String, exercise: Exercise, today: Long): List<ReviewItem> {
    if (!reviewable(exercise)) return items
    val old = items.firstOrNull { it.unit == unit && it.kind == GRAMMAR && it.id == exercise.id }
        ?: return items + ReviewItem(unit, GRAMMAR, exercise.id, due = today + 1, lapses = 1)
    return items.replaced(old, old.copy(step = 0, due = today + 1, lapses = old.lapses + 1))
}

/**
 * [items] after [item] was answered in a review on [today]. [unit] is its unit's content,
 * where a failed exercise finds another one of its grammar point.
 */
fun answered(items: List<ReviewItem>, item: ReviewItem, correct: Boolean, unit: CourseUnit?, today: Long): List<ReviewItem> {
    val stored = items.firstOrNull { it.key == item.key } ?: return items
    val (step, due) = RecallScheduler.climb(stored.step, correct, today)
    if (!correct) {
        val failed = items.replaced(stored, stored.copy(step = step, due = due, lapses = stored.lapses + 1))
        val all = unit?.let { it.exercises + it.extra }.orEmpty()
        val tag = all.firstOrNull { it.id == stored.id }?.tag?.takeIf { stored.kind == GRAMMAR && it.isNotBlank() } ?: return failed
        val asked = failed.filter { it.unit == stored.unit && it.kind == GRAMMAR }.mapTo(HashSet()) { it.id }
        val more = all.firstOrNull { it.tag == tag && it.id !in asked && reviewable(it) } ?: return failed
        return failed + ReviewItem(stored.unit, GRAMMAR, more.id, due = today + 1)
    }
    return when {
        // Kept, retired, so a device that has not heard yet does not bring it back.
        stored.kind == GRAMMAR && step >= GRAMMAR_STEPS -> items.replaced(stored, stored.copy(step = step, due = NEVER))
        // Recalled once more from the top rung: known for good.
        stored.kind == WORD && stored.step >= RecallScheduler.LADDER.size -> items.replaced(stored, stored.copy(due = NEVER))
        else -> items.replaced(stored, stored.copy(step = step, due = due))
    }
}

/** The learner says they know this word: it stops coming back. */
fun markKnown(items: List<ReviewItem>, item: ReviewItem): List<ReviewItem> =
    items.replaced(item, item.copy(step = RecallScheduler.LADDER.size, due = NEVER))

/** The learner wants this word again: it starts over, due today. */
fun bringBack(items: List<ReviewItem>, item: ReviewItem, today: Long): List<ReviewItem> =
    items.replaced(item, item.copy(step = 0, due = today))

/** What is due on [today], the longest overdue first, then the most missed. Without [words] when the course has no meanings to ask them by. */
fun dueItems(items: List<ReviewItem>, today: Long, words: Boolean = true): List<ReviewItem> =
    items.filter { it.due <= today && (words || it.kind != WORD) }
        .sortedWith(compareBy<ReviewItem> { it.due }.thenByDescending { it.lapses }.thenBy { it.key })

/** The day the next items come, when nothing is due on [today]; null when nothing is scheduled at all. */
fun nextDue(items: List<ReviewItem>, today: Long, words: Boolean = true): Long? =
    items.filter { !it.retired && it.due > today && (words || it.kind != WORD) }.minOfOrNull { it.due }

/** One session: the first [size] due items, mixed so words and grammar alternate by chance. */
fun sessionItems(items: List<ReviewItem>, today: Long, seed: Int, words: Boolean = true, size: Int = SESSION_SIZE): List<ReviewItem> =
    dueItems(items, today, words).take(size).shuffled(Random(seed))

sealed interface ReviewQuestion {
    val item: ReviewItem

    /** See the word, choose its meaning. */
    data class Recognise(override val item: ReviewItem, val word: String, val options: List<String>, val answer: Int) : ReviewQuestion

    /** See the meaning, type the word; [accepted] holds every word of the level with that meaning. */
    data class Produce(override val item: ReviewItem, val meaning: String, val accepted: List<String>) : ReviewQuestion

    /** One of the course's own written exercises. */
    data class Grammar(override val item: ReviewItem, val exercise: Exercise) : ReviewQuestion
}

/** A word the learner can be asked to type: a pattern ("I work as a..."), a list ("cow, cows") or a long phrase is only recognised. */
fun producible(word: String): Boolean =
    word.none { it in ",/(…" } && "..." !in word && word.trim().split(' ').size <= 4

/**
 * How [item] is asked, from [unit]'s content and [pool], the words of the units of its level
 * at hand. Null when it cannot be asked: its content is gone, or the word has no meaning or
 * no other meaning to tell it from.
 */
fun question(item: ReviewItem, unit: CourseUnit, pool: List<Word>, seed: Int): ReviewQuestion? {
    if (item.kind == GRAMMAR) {
        return (unit.exercises + unit.extra).firstOrNull { it.id == item.id && reviewable(it) }?.let { ReviewQuestion.Grammar(item, it) }
    }
    val word = unit.vocab.firstOrNull { it.en == item.id } ?: return null
    val meaning = word.native?.takeIf { it.isNotBlank() } ?: return null
    val level = unit.vocab + pool
    if (item.step >= PRODUCE_STEP && producible(word.en)) {
        return ReviewQuestion.Produce(item, meaning, level.filter { it.native == meaning }.map { it.en }.distinct())
    }
    val others = level.filter { it.en != word.en }.mapNotNull { it.native }.filter { it.isNotBlank() && it != meaning }
        .distinct().shuffled(Random(seed)).take(3)
    if (others.isEmpty()) return null
    val options = (others + meaning).shuffled(Random(seed + 1))
    return ReviewQuestion.Recognise(item, word.en, options, options.indexOf(meaning))
}

data class WordCount(val met: Int, val known: Int)

/** The words met and known per level, for the levels that have any; [levelOf] gives a unit's level. */
fun wordCounts(items: List<ReviewItem>, levelOf: (unit: String) -> String?): Map<String, WordCount> =
    items.filter { it.kind == WORD }.groupBy { levelOf(it.unit) }.entries
        .mapNotNull { (level, words) -> level?.let { it to WordCount(words.size, words.count { w -> w.state == WordState.KNOWN }) } }
        // CEFR names sort as they rank.
        .sortedBy { it.first }.toMap()

/** Whether a word or its meaning holds what the learner typed in the search box; accents and case do not count. */
fun wordMatches(word: String, meaning: String?, query: String): Boolean {
    val q = normalizeAnswer(query)
    return q.isEmpty() || q in normalizeAnswer(word) || q in normalizeAnswer(meaning.orEmpty())
}

/**
 * One item a line, the word last because it may hold anything but a line break; no tabs, the store writes each as five characters.
 * The sync stamps ride with the lapses ("2,<at>,<back>") so a line from before them still reads. A line that does not read is left out.
 */
internal fun encodeReview(items: List<ReviewItem>): String =
    items.joinToString("\n") {
        val stamps = if (it.at == 0L && it.back == 0L) "" else ",${it.at},${it.back}"
        "${it.unit}|${it.kind}|${it.step}|${it.due}|${it.lapses}$stamps|${it.id}"
    }

internal fun decodeReview(saved: String?): List<ReviewItem> = saved.orEmpty().lineSequence().mapNotNull { line ->
    val p = line.split('|', limit = 6)
    if (p.size < 6 || p[1].length != 1) return@mapNotNull null
    val counts = p[4].split(',')
    ReviewItem(
        p[0], p[1][0], p[5], p[2].toIntOrNull() ?: return@mapNotNull null, p[3].toLongOrNull() ?: return@mapNotNull null,
        counts[0].toIntOrNull() ?: 0, counts.getOrNull(1)?.toLongOrNull() ?: 0, counts.getOrNull(2)?.toLongOrNull() ?: 0,
    )
}.toList()

/**
 * Which copy of one item stands when two devices hold it. A copy brought back from retired
 * after the other was retired wins; otherwise a retired one does (a word marked known on one
 * device stays known whatever the other answered meanwhile); otherwise the one that changed
 * last. An order, so merging is the same whichever device does it and in whatever sequence.
 */
internal val reviewPrecedence: Comparator<ReviewItem> =
    compareBy<ReviewItem> { if (it.retired) it.at else it.back }.thenBy { it.retired }.thenBy { it.at }
        .thenBy { it.step }.thenBy { it.lapses }.thenBy { it.due }

/** [mine] and [theirs] as one: every item either has, each in the copy that takes precedence; mine keep their place, theirs follow. */
fun mergeReview(mine: List<ReviewItem>, theirs: List<ReviewItem>): List<ReviewItem> {
    if (theirs.isEmpty()) return mine
    val other = theirs.associateByTo(LinkedHashMap()) { it.key }
    val merged = mine.map { item -> other.remove(item.key)?.let { maxOf(item, it, reviewPrecedence) } ?: item }
    return merged + other.values
}

/**
 * The learner's review items, kept on the device like [CourseProgress] in a small file of its
 * own, one entry per course language: unit ids repeat from one course to the next.
 */
object CourseReview {
    /** The store's file and keys: keep them, or existing installs lose their reviews. */
    const val FILE = "glosso_course_review"
    const val ITEMS = "items_"
    /** The course languages that have items here, comma separated: a key-value store cannot list its keys. */
    const val LANGUAGES = "languages"
    /** True once the "how to really learn" notice has been shown at the end of a unit. */
    const val NOTICE = "notice_seen"

    /** The day it is; a test sets another one. */
    var today: () -> Long = ::todayEpochDay

    /** The second it is, stamped on what changes. */
    var now: () -> Long = { Clock.System.now().epochSeconds }

    /** Told after the learner changed something, never after [mergeIn]: the sync listens. */
    var onChange: () -> Unit = {}

    private var prefs: KeyValueStore? = null
    private var language: String? = null

    private val _items = MutableStateFlow<List<ReviewItem>>(emptyList())
    val items: StateFlow<List<ReviewItem>> = _items.asStateFlow()

    fun init(context: PlatformContext) {
        if (prefs == null) prefs = keyValueStore(context, FILE)
    }

    /** Switches to the items of the course that teaches [language]. */
    fun use(language: String) {
        if (language == this.language) return
        this.language = language
        _items.value = decodeReview(prefs?.getString(ITEMS + language))
        // Items from before the list of languages existed: listed now, so the sync finds them.
        if (_items.value.isNotEmpty() && language !in listed()) {
            write(language, _items.value)
            onChange()
        }
    }

    fun update(change: (List<ReviewItem>) -> List<ReviewItem>) {
        val language = language ?: return
        val before = _items.value
        val changed = change(before)
        if (changed == before) return
        val old = before.associateBy { it.key }
        val stamp = now()
        val next = changed.map { item ->
            val was = old[item.key]
            if (was == item) item else item.copy(at = stamp, back = if (was?.retired == true && !item.retired) stamp else item.back)
        }
        write(language, next)
        onChange()
    }

    /** Every course language with items here. */
    val languages: Set<String> get() = listed() + listOfNotNull(language)

    private fun listed(): Set<String> = prefs?.getString(LANGUAGES).orEmpty().split(',').filter { it.isNotEmpty() }.toSet()

    fun stored(language: String): List<ReviewItem> =
        if (language == this.language) _items.value else decodeReview(prefs?.getString(ITEMS + language))

    /** Takes in another device's items of [language] ([mergeReview]) and answers what this device now holds. */
    fun mergeIn(language: String, theirs: List<ReviewItem>): List<ReviewItem> {
        val mine = stored(language)
        val merged = mergeReview(mine, theirs)
        if (merged != mine) write(language, merged)
        return merged
    }

    private fun write(language: String, items: List<ReviewItem>) {
        if (language == this.language) _items.value = items
        val listed = listed()
        prefs?.edit {
            putString(ITEMS + language, encodeReview(items))
            if (language !in listed) putString(LANGUAGES, (listed + language).sorted().joinToString(","))
        }
    }

    val noticeSeen: Boolean get() = prefs?.getBoolean(NOTICE, false) ?: false

    fun noticeShown() {
        prefs?.edit { putBoolean(NOTICE, true) }
    }
}
