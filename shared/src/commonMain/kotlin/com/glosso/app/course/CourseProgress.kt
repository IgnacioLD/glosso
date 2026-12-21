package com.glosso.app.course

import com.glosso.app.platform.KeyValueStore
import com.glosso.app.platform.PlatformContext
import com.glosso.app.platform.keyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlin.time.Clock

/**
 * The course steps the learner has done, kept on the device like lesson progress
 * (a small key-value file). A step stays done once done: going back over it is
 * review, not a reset. Each course has its own steps, start and news ([use]): unit
 * ids repeat from one course to the next.
 */
object CourseProgress {
    /** The store's file and keys: keep them, or existing installs lose their progress. Another course's are these with its name ([courseKey]). */
    const val FILE = "glosso_course"
    const val KEY = "done_steps"
    /** The level the learner starts the course at; absent until they are placed. */
    const val START = "start_level"
    /** The unit a jump test opened: every unit before it counts as known. */
    const val START_UNIT = "start_unit"
    /** Epoch second the learner last chose where to start (a placement, a retake, a jump): between devices the latest choice stands. */
    const val PLACED_AT = "placed_at"
    /** True while the "Glosso is now a course" card waits on Today for a learner from before the course. */
    const val NEWS = "course_news"

    /** Every level exam on record ([encodeExams]), of every course: an [examKey] names its language. */
    const val EXAMS = "exams"

    private var prefs: KeyValueStore? = null
    private var course = FIRST_COURSE

    private val _done = MutableStateFlow<Set<String>>(emptySet())

    /** "<unit id>:<step>" for every step done. */
    val done: StateFlow<Set<String>> = _done.asStateFlow()

    private val _start = MutableStateFlow<String?>(null)

    /** The level the learner was placed at, or null before any placement. */
    val start: StateFlow<String?> = _start.asStateFlow()

    private val _startUnit = MutableStateFlow<String?>(null)

    /** The unit a passed jump test opened, or null. */
    val startUnit: StateFlow<String?> = _startUnit.asStateFlow()

    private val _news = MutableStateFlow(false)
    val news: StateFlow<Boolean> = _news.asStateFlow()

    private val _exams = MutableStateFlow<Map<String, ExamRecord>>(emptyMap())

    /** The level exams taken, by [examKey]. */
    val exams: StateFlow<Map<String, ExamRecord>> = _exams.asStateFlow()

    /** Told after the learner changed something, never after [mergeIn]: the sync listens. */
    var onChange: () -> Unit = {}

    /** The second it is, stamped on a placement. */
    var now: () -> Long = { Clock.System.now().epochSeconds }

    private var placedAt = 0L

    fun init(context: PlatformContext) {
        if (prefs != null) return
        val store = keyValueStore(context, FILE)
        prefs = store
        _exams.value = decodeExams(store.getString(EXAMS))
        read(store)
    }

    /** Switches to the progress of [course]. */
    fun use(course: String) {
        if (course == this.course) return
        this.course = course
        prefs?.let(::read)
    }

    private fun read(store: KeyValueStore) {
        _done.value = decodeSteps(store.getString(key(KEY)))
        _start.value = store.getString(key(START))
        _startUnit.value = store.getString(key(START_UNIT))
        placedAt = store.getString(key(PLACED_AT))?.toLongOrNull() ?: 0
        _news.value = store.getBoolean(key(NEWS), false)
    }

    private fun key(name: String): String = courseKey(name, course)

    /** Keeps a finished paper of the [level] exam as the latest, and as the best when it is. */
    fun recordExam(language: String, level: String, answers: List<ExamAnswer>) {
        val key = examKey(language, level)
        val next = _exams.value + (key to recorded(_exams.value[key], answers))
        _exams.value = next
        prefs?.edit { putString(EXAMS, encodeExams(next)) }
    }

    /**
     * Starts the course at [level]: from the level test, "from zero", or a retake.
     * Not [chosen] when the app fills in a start nobody picked: that one yields to any the learner made on another device.
     */
    fun place(level: String, chosen: Boolean = true) {
        _start.value = level
        _startUnit.value = null
        placedAt = if (chosen) now() else 0
        prefs?.edit {
            putString(key(START), level)
            remove(key(START_UNIT))
            putString(key(PLACED_AT), placedAt.toString())
        }
        onChange()
    }

    /** Opens [unit] after a passed jump test: the units before it stay there, as known. */
    fun skipTo(unit: String) {
        _startUnit.value = unit
        placedAt = now()
        prefs?.edit {
            putString(key(START_UNIT), unit)
            putString(key(PLACED_AT), placedAt.toString())
        }
        onChange()
    }

    /**
     * A learner who finished onboarding before the course existed has no start level:
     * place them once at the level of their old lessons and leave the news for
     * the screens that explain the change. Their lesson progress is only read. A new learner is placed by onboarding.
     * [level] is that level as one of the course's own.
     */
    fun placeExistingLearner(onboarded: Boolean, level: () -> String) {
        if (!onboarded || _start.value != null) return
        place(level(), chosen = false)
        _news.value = true
        prefs?.edit { putBoolean(key(NEWS), true) }
    }

    fun dismissNews() {
        _news.value = false
        prefs?.edit { putBoolean(key(NEWS), false) }
    }

    fun isDone(unit: String, step: String): Boolean = stepKey(unit, step) in _done.value

    fun complete(unit: String, step: String) {
        val key = stepKey(unit, step)
        if (key in _done.value) return
        val next = _done.value + key
        _done.value = next
        prefs?.edit { putString(key(KEY), encodeSteps(next)) }
        onChange()
    }

    /**
     * Takes in what another device of the same learner holds of [course] and answers what this one now does:
     * the steps of both, and the start chosen last ([mergeCourseProgress]). A course that is not the one
     * in use is merged in the store alone.
     */
    fun mergeIn(theirs: CourseProgressState, course: String = this.course): CourseProgressState {
        val store = prefs
        fun k(name: String) = courseKey(name, course)
        val mine = if (course == this.course || store == null) {
            CourseProgressState(_done.value, _start.value, _startUnit.value, placedAt)
        } else {
            CourseProgressState(
                decodeSteps(store.getString(k(KEY))), store.getString(k(START)), store.getString(k(START_UNIT)),
                store.getString(k(PLACED_AT))?.toLongOrNull() ?: 0,
            )
        }
        val merged = mergeCourseProgress(mine, theirs)
        if (merged != mine) {
            if (course == this.course) {
                _done.value = merged.done
                _start.value = merged.start
                _startUnit.value = merged.startUnit
                placedAt = merged.placedAt
            }
            store?.edit {
                putString(k(KEY), encodeSteps(merged.done))
                merged.start?.let { putString(k(START), it) } ?: remove(k(START))
                merged.startUnit?.let { putString(k(START_UNIT), it) } ?: remove(k(START_UNIT))
                putString(k(PLACED_AT), merged.placedAt.toString())
            }
        }
        return merged
    }
}

/** What [CourseProgress] holds, as it travels between a learner's devices; [placedAt] is 0 in a record from before it existed. */
@Serializable
data class CourseProgressState(
    val done: Set<String> = emptySet(),
    val start: String? = null,
    val startUnit: String? = null,
    val placedAt: Long = 0,
)

/** Which start stands: the one chosen last; between two of the same second, or of none, the further one, so every device picks the same. */
private val placement: Comparator<CourseProgressState> =
    compareBy<CourseProgressState> { it.placedAt }.thenBy { it.start.orEmpty() }.thenBy { it.startUnit.orEmpty() }

/**
 * Two devices' course state as one. Steps done only add up. The start level and unit go
 * together and are those the learner chose last, so a retake stands on every device even
 * when it places them lower; a start nobody chose (no time) yields to any that was.
 */
fun mergeCourseProgress(a: CourseProgressState, b: CourseProgressState): CourseProgressState =
    maxOf(a, b, placement).copy(done = a.done + b.done)

fun stepKey(unit: String, step: String): String = "$unit:$step"

internal fun encodeSteps(steps: Set<String>): String = steps.sorted().joinToString(",")

internal fun decodeSteps(saved: String?): Set<String> =
    saved?.split(',')?.map { it.trim() }?.filter { ':' in it }?.toSet().orEmpty()
