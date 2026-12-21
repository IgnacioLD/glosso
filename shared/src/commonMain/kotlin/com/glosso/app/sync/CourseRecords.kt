package com.glosso.app.sync

import com.glosso.app.course.COURSES
import com.glosso.app.course.CourseProgress
import com.glosso.app.course.FIRST_COURSE
import com.glosso.app.course.CourseReview
import com.glosso.app.course.ReviewItem
import com.glosso.app.course.CourseProgressState
import com.glosso.app.course.decodeReview
import com.glosso.app.course.encodeReview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private val SyncJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * The steps done of one course and where the learner starts it; [mergeIn] is this device's [CourseProgress.mergeIn].
 * Unit ids repeat from one course to the next, so each course is its own record: the first keeps the name it always had.
 */
class CourseProgressRecord(course: String = FIRST_COURSE, private val mergeIn: (CourseProgressState) -> CourseProgressState) : SyncRecord {
    override val name = if (course == FIRST_COURSE) NAME else "$NAME.$course"

    override suspend fun absorb(remote: String?): String {
        val theirs = remote?.let { runCatching { SyncJson.decodeFromString<CourseProgressState>(it) }.getOrNull() } ?: CourseProgressState()
        val merged = mergeIn(theirs)
        if (merged == CourseProgressState()) return ""
        // Sorted, so the same state is the same text on every device.
        return SyncJson.encodeToString(merged.copy(done = merged.done.sorted().toSet()))
    }

    companion object {
        const val NAME = "course.progress"
    }
}

/** The review schedule and the vocabulary states of one course language; [mergeIn] is this device's [CourseReview.mergeIn]. */
class CourseReviewRecord(language: String, private val mergeIn: (List<ReviewItem>) -> List<ReviewItem>) : SyncRecord {
    override val name = PREFIX + language

    override suspend fun absorb(remote: String?): String {
        // Some thousands of lines: read and written off the thread the lessons draw on.
        val theirs = withContext(Dispatchers.Default) { decodeReview(remote) }
        val merged = mergeIn(theirs)
        return withContext(Dispatchers.Default) { encodeReview(merged.sortedBy { it.key }) }
    }

    companion object {
        const val PREFIX = "course.review."
    }
}

/** Everything of the course that syncs: this device's languages and those the server already has. */
fun courseRecords(remote: Set<String>): List<SyncRecord> {
    val languages = CourseReview.languages + remote.filter { it.startsWith(CourseReviewRecord.PREFIX) }.map { it.removePrefix(CourseReviewRecord.PREFIX) }
    return COURSES.sorted().map { course -> CourseProgressRecord(course) { CourseProgress.mergeIn(it, course) } } +
        languages.sorted().map { language -> CourseReviewRecord(language) { CourseReview.mergeIn(language, it) } }
}
