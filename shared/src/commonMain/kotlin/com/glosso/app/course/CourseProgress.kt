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
 * review, not a reset.
 */
object CourseProgress {
    /** The store's file and key: keep them, or existing installs lose their progress. */
    const val FILE = "glosso_course"
    const val KEY = "done_steps"

    private var prefs: KeyValueStore? = null

    private val _done = MutableStateFlow<Set<String>>(emptySet())

    /** "<unit id>:<step>" for every step done. */
    val done: StateFlow<Set<String>> = _done.asStateFlow()

    fun init(context: PlatformContext) {
        if (prefs != null) return
        val store = keyValueStore(context, FILE)
        prefs = store
        _done.value = decodeSteps(store.getString(KEY))
    }

    fun isDone(unit: String, step: String): Boolean = stepKey(unit, step) in _done.value

    fun complete(unit: String, step: String) {
        val key = stepKey(unit, step)
        if (key in _done.value) return
        val next = _done.value + key
        _done.value = next
        prefs?.edit { putString(KEY, encodeSteps(next)) }
    }
}

fun stepKey(unit: String, step: String): String = "$unit:$step"

internal fun encodeSteps(steps: Set<String>): String = steps.sorted().joinToString(",")

internal fun decodeSteps(saved: String?): Set<String> =
    saved?.split(',')?.map { it.trim() }?.filter { ':' in it }?.toSet().orEmpty()
