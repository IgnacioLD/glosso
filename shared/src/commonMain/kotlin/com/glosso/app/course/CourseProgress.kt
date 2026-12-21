package com.glosso.app.course

import com.glosso.app.platform.KeyValueStore
import com.glosso.app.platform.PlatformContext
import com.glosso.app.platform.keyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/**
 * The course steps the learner has done, kept on the device like lesson progress
 * (a small key-value file). A step stays done once done: going back over it is
 * review, not a reset.
 */
object CourseProgress {
    /** The store's file and key: keep them, or existing installs lose their progress. */
    const val FILE = "glosso_course"
    const val KEY = "done_steps"
    /** The level the learner starts the course at; absent until they are placed. */
    const val START = "start_level"
    /** The unit a jump test opened: every unit before it counts as known. */
    const val START_UNIT = "start_unit"
    /** True while the "Glosso is now a course" card waits on Today for a learner from before the course. */
    const val NEWS = "course_news"

    private var prefs: KeyValueStore? = null

    private val _done = MutableStateFlow<Set<String>>(emptySet())

    /** "<unit id>:<step>" for every step done. */
    val done: StateFlow<Set<String>> = _done.asStateFlow()

    private val _start = MutableStateFlow<String?>(null)

    /** The level the learner was placed at (A1 to C1), or null before any placement. */
    val start: StateFlow<String?> = _start.asStateFlow()

    private val _startUnit = MutableStateFlow<String?>(null)

    /** The unit a passed jump test opened, or null. */
    val startUnit: StateFlow<String?> = _startUnit.asStateFlow()

    private val _news = MutableStateFlow(false)
    val news: StateFlow<Boolean> = _news.asStateFlow()

    /** Told after the learner changed something, never after [mergeIn]: the sync listens. */
    var onChange: () -> Unit = {}

    fun init(context: PlatformContext) {
        if (prefs != null) return
        val store = keyValueStore(context, FILE)
        prefs = store
        _done.value = decodeSteps(store.getString(KEY))
        _start.value = store.getString(START)
        _startUnit.value = store.getString(START_UNIT)
        _news.value = store.getBoolean(NEWS, false)
    }

    /** Starts the course at [level]: from the level test, "from zero", or a retake. */
    fun place(level: String) {
        _start.value = level
        _startUnit.value = null
        prefs?.edit {
            putString(START, level)
            remove(START_UNIT)
        }
        onChange()
    }

    /** Opens [unit] after a passed jump test: the units before it stay there, as known. */
    fun skipTo(unit: String) {
        _startUnit.value = unit
        prefs?.edit { putString(START_UNIT, unit) }
        onChange()
    }

    /**
     * A learner who finished onboarding before the course existed has no start level:
     * place them once at the level of their old lessons and leave the news for
     * the screens that explain the change. Their lesson progress is only read. A new learner is placed by onboarding.
     */
    fun placeExistingLearner(onboarded: Boolean, lessonLevel: () -> String?) {
        if (!onboarded || _start.value != null) return
        place(levelFromLessons(lessonLevel()))
        _news.value = true
        prefs?.edit { putBoolean(NEWS, true) }
    }

    fun dismissNews() {
        _news.value = false
        prefs?.edit { putBoolean(NEWS, false) }
    }

    fun isDone(unit: String, step: String): Boolean = stepKey(unit, step) in _done.value

    fun complete(unit: String, step: String) {
        val key = stepKey(unit, step)
        if (key in _done.value) return
        val next = _done.value + key
        _done.value = next
        prefs?.edit { putString(KEY, encodeSteps(next)) }
        onChange()
    }

    /**
     * Takes in what another device of the same learner holds and answers what this one now does.
     * Nothing done is ever undone: the steps of both, and the further of the two starts.
     */
    fun mergeIn(theirs: CourseProgressState): CourseProgressState {
        val mine = CourseProgressState(_done.value, _start.value, _startUnit.value)
        val merged = mergeCourseProgress(mine, theirs)
        if (merged != mine) {
            _done.value = merged.done
            _start.value = merged.start
            _startUnit.value = merged.startUnit
            prefs?.edit {
                putString(KEY, encodeSteps(merged.done))
                merged.start?.let { putString(START, it) }
                merged.startUnit?.let { putString(START_UNIT, it) }
            }
        }
        return merged
    }
}

/** What [CourseProgress] holds, as it travels between a learner's devices. */
@Serializable
data class CourseProgressState(val done: Set<String> = emptySet(), val start: String? = null, val startUnit: String? = null)

/**
 * Two devices' course state as one. Steps done only add up. The start level is the higher of
 * the two and the start unit the later (unit ids sort in course order, "a1-u02" before
 * "a2-u01"), so a placement or a jump made on one device is never taken back by the other.
 */
fun mergeCourseProgress(a: CourseProgressState, b: CourseProgressState): CourseProgressState = CourseProgressState(
    done = a.done + b.done,
    start = listOfNotNull(a.start, b.start).maxByOrNull { COURSE_LEVELS.indexOf(it) },
    startUnit = listOfNotNull(a.startUnit, b.startUnit).maxOrNull(),
)

fun stepKey(unit: String, step: String): String = "$unit:$step"

internal fun encodeSteps(steps: Set<String>): String = steps.sorted().joinToString(",")

internal fun decodeSteps(saved: String?): Set<String> =
    saved?.split(',')?.map { it.trim() }?.filter { ':' in it }?.toSet().orEmpty()
