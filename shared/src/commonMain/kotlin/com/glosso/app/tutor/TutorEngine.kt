package com.glosso.app.tutor

import com.glosso.app.api.GlossoApi
import com.glosso.app.course.COURSE_LEVELS
import com.glosso.app.platform.PlatformContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/*
 * The tutor the learner talks to after the level test. Two engines are planned and
 * the learner will pick one: the cloud tutor (Cartesia, [CloudTutor], the only one
 * so far) and an on-device one made of free software. Everything the course does
 * with a tutor goes through [TutorEngine], so adding the second is one more class.
 */

enum class CallStage { Connecting, Live, Ended }

data class CallState(
    val stage: CallStage = CallStage.Connecting,
    val tutorSpeaking: Boolean = false,
    /** Seconds until the call's hard limit, once it is live. */
    val secondsLeft: Int? = null,
    /** The tutor's verdict on the start level: `too_easy`, `right` or `too_hard`; null without one. */
    val levelFit: String? = null,
    /** The call could not start or broke off. */
    val failed: Boolean = false,
)

/** A placement conversation in progress. */
interface PlacementCall {
    val state: StateFlow<CallState>
    fun hangUp()
}

interface TutorEngine {
    /** Whether a placement call can be offered now (the engine is there and, for the cloud, the server allows one). */
    suspend fun placementAvailable(): Boolean

    /** Starts a placement conversation that begins at [level], the question test's result. */
    fun startPlacement(level: String, scope: CoroutineScope): PlacementCall
}

/** The cloud tutor: Cartesia Managed Agents through the Glosso server (`/v1/tutor/placement`). */
class CloudTutor(private val api: GlossoApi, private val context: PlatformContext) : TutorEngine {
    override suspend fun placementAvailable(): Boolean {
        if (!tutorCallsSupported) return false
        return try {
            api.tutorPlacementAvailable()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override fun startPlacement(level: String, scope: CoroutineScope): PlacementCall =
        CloudPlacementCall(level, { api.tutorPlacement(level) }, { callAudio(context) }, callSocketClient(), scope)
}

/**
 * The level the course starts at after the conversation: the tutor's, but never
 * more than one level away from [testLevel], which stays when the tutor gave none.
 */
fun refinedLevel(testLevel: String, tutorLevel: String?): String {
    val test = COURSE_LEVELS.indexOf(testLevel)
    val tutor = COURSE_LEVELS.indexOf(tutorLevel)
    if (test < 0 || tutor < 0) return testLevel
    return COURSE_LEVELS[tutor.coerceIn(test - 1, test + 1)]
}

/** The level the tutor's [levelFit] for a call that started at [level] points to, or null for none. */
fun tutorLevel(level: String, levelFit: String?): String? {
    val i = COURSE_LEVELS.indexOf(level)
    if (i < 0) return null
    val step = when (levelFit) {
        "too_easy" -> 1
        "right" -> 0
        "too_hard" -> -1
        else -> return null
    }
    return COURSE_LEVELS[(i + step).coerceIn(0, COURSE_LEVELS.lastIndex)]
}
