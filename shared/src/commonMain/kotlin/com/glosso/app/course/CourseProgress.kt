package com.glosso.app.course

import com.glosso.app.platform.KeyValueStore
import com.glosso.app.platform.PlatformContext
import com.glosso.app.platform.keyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    /** Starts the course at [level]: from the level test, "from zero", or a retake. */
    fun place(level: String) {
        _start.value = level
        _startUnit.value = null
        prefs?.edit {
            putString(key(START), level)
            remove(key(START_UNIT))
        }
    }

    /** Opens [unit] after a passed jump test: the units before it stay there, as known. */
    fun skipTo(unit: String) {
        _startUnit.value = unit
        prefs?.edit { putString(key(START_UNIT), unit) }
    }

    /**
     * A learner who finished onboarding before the course existed has no start level:
     * place them once at the level of their old lessons and leave the news for
     * the screens that explain the change. Their lesson progress is only read. A new learner is placed by onboarding.
     * [level] is that level as one of the course's own.
     */
    fun placeExistingLearner(onboarded: Boolean, level: () -> String) {
        if (!onboarded || _start.value != null) return
        place(level())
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
    }
}

fun stepKey(unit: String, step: String): String = "$unit:$step"

internal fun encodeSteps(steps: Set<String>): String = steps.sorted().joinToString(",")

internal fun decodeSteps(saved: String?): Set<String> =
    saved?.split(',')?.map { it.trim() }?.filter { ':' in it }?.toSet().orEmpty()
