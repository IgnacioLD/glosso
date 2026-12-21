package com.glosso.app.course

import com.glosso.app.api.GlossoApi
import com.glosso.app.platform.AppFiles
import com.glosso.app.platform.ioDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path

/**
 * Loads the course files. Each file is asked from the server first, so a new
 * build of the course shows up at once, and kept on the device, so a unit seen
 * once opens again offline. [fetch] answers null when the server has no such
 * file: that is how a language without a course is told apart from no network.
 */
class CourseRepository(
    private val fetch: suspend (path: String) -> String?,
    private val fileSystem: FileSystem?,
    private val dir: Path?,
) {
    /**
     * The course for [uiLanguage], or the English one when that language has none; with the folder it came from.
     * Null when the server has neither: an older one, from before this course.
     */
    suspend fun outline(uiLanguage: String): Pair<String, CourseOutline>? {
        var failure: Throwable? = null
        for (language in courseLanguages(uiLanguage)) {
            val text = try {
                read("course/$language/syllabus.json")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline with nothing kept for this language: a kept fallback still beats an error.
                failure = failure ?: e
                continue
            } ?: continue
            return language to parseOutline(text)
        }
        failure?.let { throw it }
        return null
    }

    /** [keptFirst] takes the copy on the device when there is one, without asking the server: for a review, which must open at once. */
    suspend fun unit(language: String, outline: UnitOutline, keptFirst: Boolean = false): CourseUnit {
        val path = "course/$language/${unitFile(outline)}"
        val text = (if (keptFirst) kept(path) else null) ?: read(path) ?: throw IllegalStateException("Missing $path")
        return parseUnit(text)
    }

    /** The copy of a unit on the device, or null: the server is never asked. */
    suspend fun keptUnit(language: String, outline: UnitOutline): CourseUnit? = withContext(ioDispatcher) {
        kept("course/$language/${unitFile(outline)}")?.let { runCatching { parseUnit(it) }.getOrNull() }
    }

    /** The server's copy (kept for later), the kept copy when the server cannot be reached, or null on a 404. */
    private suspend fun read(path: String): String? {
        val fresh = try {
            fetch(path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return kept(path) ?: throw e
        }
        if (fresh != null) keep(path, fresh)
        return fresh
    }

    private suspend fun kept(path: String): String? {
        val fs = fileSystem ?: return null
        val file = dir?.resolve(path) ?: return null
        return withContext(ioDispatcher) { runCatching { fs.read(file) { readUtf8() } }.getOrNull() }
    }

    private suspend fun keep(path: String, text: String) {
        val fs = fileSystem ?: return
        val file = dir?.resolve(path) ?: return
        withContext(ioDispatcher) {
            runCatching {
                file.parent?.let { fs.createDirectories(it) }
                fs.write(file) { writeUtf8(text) }
            }
        }
    }
}

/** Where the courses are kept on the device: the unit files read so far and the levels downloaded ([CourseDownloads]). */
fun courseDir(files: AppFiles): Path = files.noBackupDir / "course-cache"

/** Where [course] keeps its unit files under [root]: the first course where they always were, another in a folder of its own. */
fun courseFiles(root: Path, course: String): Path = if (course == FIRST_COURSE) root else root / course

/** The files of [course], read from its content folder on the server and kept apart from the other courses': unit ids repeat from one to the next. */
fun courseRepository(api: GlossoApi, files: AppFiles, course: String): CourseRepository =
    CourseRepository({ api.assetTextOrNull(it, language = course) }, files.fileSystem, courseFiles(courseDir(files), course))
