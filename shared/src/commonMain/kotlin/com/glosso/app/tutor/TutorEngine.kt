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
    /** The level the tutor found (A1 to C1); null until its report arrives, or when it had none. */
    val tutorLevel: String? = null,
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

    /**
     * Starts a placement conversation that begins at [level], the question test's result,
     * after a test where the learner skipped [skipped] of [asked] questions.
     */
    fun startPlacement(level: String, skipped: Int, asked: Int, scope: CoroutineScope): PlacementCall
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

    override fun startPlacement(level: String, skipped: Int, asked: Int, scope: CoroutineScope): PlacementCall =
        CloudPlacementCall(level, { api.tutorPlacement(level, skipped, asked) }, { callAudio(context) }, callSocketClient(), scope)
}

/** Whether a test where the learner skipped [skipped] of [asked] questions says too little to hold the tutor back. */
fun testUnreliable(skipped: Int, asked: Int): Boolean = asked == 0 || skipped * 2 >= asked

/**
 * The level the course starts at after the conversation: the tutor's, at most two
 * levels above [testLevel] and one below; the tutor's as it is when the test
 * [unreliable]; [testLevel] when the tutor gave none.
 */
fun refinedLevel(testLevel: String, tutorLevel: String?, unreliable: Boolean = false): String {
    val test = COURSE_LEVELS.indexOf(testLevel)
    val tutor = COURSE_LEVELS.indexOf(tutorLevel)
    if (tutor < 0) return testLevel
    if (unreliable || test < 0) return COURSE_LEVELS[tutor]
    return COURSE_LEVELS[tutor.coerceIn(test - 1, test + 2)]
}

private val STATED_LEVEL = Regex("""^\s*LEVEL\s*:\s*(A1|A2|B1|B2|C1|C2)\b""", RegexOption.IGNORE_CASE)

/**
 * The level in a `tutor_report`: the one its summary states ("LEVEL: B2. ..."), C2
 * read as C1, the course's top; else the one its [levelFit] points to from [level].
 */
fun reportedLevel(level: String, summary: String, levelFit: String?): String? =
    STATED_LEVEL.find(summary)?.groupValues?.get(1)?.uppercase()?.let { if (it == "C2") "C1" else it }
        ?: tutorLevel(level, levelFit)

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
