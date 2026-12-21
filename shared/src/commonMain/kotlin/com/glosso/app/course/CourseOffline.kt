package com.glosso.app.course

import com.glosso.app.OfflineStore
import com.glosso.app.api.GlossoApi
import com.glosso.app.api.downloadToPath
import com.glosso.app.appApi
import com.glosso.app.download.DownloadFailure
import com.glosso.app.download.DownloadFile
import com.glosso.app.download.DownloadIds
import com.glosso.app.download.DownloadItem
import com.glosso.app.download.DownloadKind
import com.glosso.app.download.DownloadPriority
import com.glosso.app.download.DownloadStatus
import com.glosso.app.platform.AppFiles
import com.glosso.app.platform.ioDispatcher
import com.glosso.app.platform.logWarning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import okio.FileSystem
import okio.Path

private const val CLIP_FOLDER = "course/audio/"

/** A level kept on the device: the clips it holds, so removing it frees exactly those no other level plays. */
@Serializable
data class CoursePack(
    val language: String,
    val level: String,
    /** The content version it was fetched for; under another one the course may name clips it does not hold. */
    val version: String,
    val clips: List<String>,
    val bytes: Long = 0,
    /** The course it belongs to; a record from before there were several is the first one's. */
    val course: String = FIRST_COURSE,
) {
    val key: String get() = packKey(course, language, level)
}

/** A level is kept per course and per language it is explained in: its units are other files in each. */
fun packKey(course: String, language: String, level: String): String =
    if (course == FIRST_COURSE) "$language-$level" else "$course-$language-$level"

/** A clip path comes from a served file: one that would leave the audio folder is never read or written. */
fun isCourseClip(path: String): Boolean = path.startsWith(CLIP_FOLDER) && path.split('/').none { it == ".." || it.isEmpty() }

/** Every file the units of a level play, once: a line said in two units is one clip. */
fun levelClips(units: Collection<CourseUnit>): List<String> = units.flatMap { it.clips.values }.distinct().filter(::isCourseClip)

/** The clips among [held] that no level in [kept] plays: what a removal, a cancelled download or an update frees. */
fun unusedClips(held: Collection<String>, kept: Collection<CoursePack>): List<String> {
    val used = kept.flatMapTo(HashSet()) { it.clips }
    return held.filter { it !in used }
}

/**
 * The downloaded levels on disk, in the folder [CourseRepository] keeps the unit files in: clips under
 * their asset path, one record per level in `packs/`. A clip's path is the hash of its audio, so the
 * folder needs no version: a clip that changes gets another path, which is not here until fetched.
 */
class CourseDownloads(private val fileSystem: FileSystem, private val dir: Path) {

    fun target(path: String): Path = dir / path

    /** The downloaded file of the clip [path], or null when it is not held. */
    fun clip(path: String): Path? =
        if (isCourseClip(path)) target(path).takeIf { size(it) > 0 } else null

    fun packs(): List<CoursePack> = fileSystem.listOrNull(dir / PACKS).orEmpty().mapNotNull { file ->
        runCatching { CourseJson.decodeFromString(CoursePack.serializer(), fileSystem.read(file) { readUtf8() }) }.getOrNull()
    }

    /** Records [pack] with the room its clips take. */
    fun save(pack: CoursePack): CoursePack {
        val measured = pack.copy(bytes = pack.clips.sumOf { size(target(it)) })
        fileSystem.createDirectories(dir / PACKS)
        fileSystem.write(record(pack.key)) { writeUtf8(CourseJson.encodeToString(CoursePack.serializer(), measured)) }
        return measured
    }

    fun remove(key: String) {
        runCatching { fileSystem.delete(record(key)) }
    }

    /** Deletes every clip, whole or half fetched, that no level in [kept] plays. */
    fun sweep(kept: Collection<CoursePack>) {
        val audio = dir / CLIP_FOLDER
        if (kept.all { it.clips.isEmpty() }) {
            runCatching { fileSystem.deleteRecursively(audio) }
            return
        }
        val files = runCatching { fileSystem.listRecursively(audio).filter { fileSystem.metadataOrNull(it)?.isRegularFile == true }.toList() }
            .getOrDefault(emptyList())
        // A half fetched clip is "<clip>.part" and "<clip>.part.meta": it goes or stays with its clip.
        val byClip = files.groupBy { it.relativeTo(dir).toString().substringBefore(".part") }
        unusedClips(byClip.keys, kept).forEach { clip -> byClip.getValue(clip).forEach { runCatching { fileSystem.delete(it) } } }
    }

    private fun record(key: String): Path = dir / PACKS / "$key.json"

    private fun size(path: Path): Long = runCatching { fileSystem.metadataOrNull(path)?.size }.getOrNull() ?: 0L

    private companion object {
        const val PACKS = "packs"
    }
}

data class CourseOfflineState(
    /** The levels on the device, by [packKey]. */
    val packs: Map<String, CoursePack> = emptyMap(),
    /** Levels whose unit files are being fetched, before their clips join the download queue. */
    val preparing: Set<String> = emptySet(),
    /** Why a level's download could not start. */
    val failures: Map<String, DownloadFailure> = emptyMap(),
)

/**
 * The levels of the course the learner downloaded: every unit file and every clip of a level, so
 * it opens and plays with no connection. The clips go through the app's download queue like a
 * lesson's files, so the Wi-Fi rule, pause, cancel and the notification are the same.
 */
object CourseOffline {

    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val mutex = Mutex()
    private var files: CourseDownloads? = null
    private var appFiles: AppFiles? = null

    /** Levels in the queue, as they will be recorded once every clip has landed. */
    private var pending = mapOf<String, CoursePack>()
    private val watchers = mutableMapOf<String, Job>()

    private val _state = MutableStateFlow(CourseOfflineState())
    val state: StateFlow<CourseOfflineState> = _state.asStateFlow()

    fun init(appFiles: AppFiles, api: GlossoApi = appApi) {
        if (files != null) return
        val held = CourseDownloads(appFiles.fileSystem, courseDir(appFiles))
        files = held
        this.appFiles = appFiles
        scope.launch {
            mutex.withLock {
                _state.update { s -> s.copy(packs = held.packs().associateBy { it.key }) }
                // A download the app died in left clips no record names.
                sweep()
            }
        }
    }

    /** The downloaded file of the clip [path], or null: the caller then plays it from the server. */
    fun localClip(path: String?): Path? = path?.let { files?.clip(it) }

    /** Fetches the unit files of [units], one level of [course] as explained in [language], and queues every clip they play. */
    fun download(course: String, language: String, level: String, title: String, units: List<UnitOutline>, api: GlossoApi = appApi) {
        val held = files ?: return
        val source = courseRepository(api, appFiles ?: return, course)
        val key = packKey(course, language, level)
        if (key in _state.value.preparing) return
        _state.update { it.copy(preparing = it.preparing + key, failures = it.failures - key) }
        val id = DownloadIds.course(key)
        watchers.remove(key)?.cancel()
        watchers[key] = scope.launch {
            try {
                api.ensureAssetVersion()
                val clips = levelClips(coroutineScope { units.map { async { source.unit(language, it) } }.awaitAll() })
                mutex.withLock { pending = pending + (key to CoursePack(language, level, api.contentVersion, clips, course = course)) }
                val queued = clips.map { path ->
                    val url = api.assetUrl(path, course)
                    val target = held.target(path)
                    DownloadFile(url = url, target = target) { report -> api.downloadToPath(url, target, onProgress = report) }
                }
                OfflineStore.downloader.enqueue(DownloadItem(id, DownloadKind.COURSE, title, DownloadPriority.NORMAL, queued))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarning("GlossoCourse", "download $key could not start", e)
                _state.update { it.copy(failures = it.failures + (key to DownloadFailure.of(e.toString()))) }
                return@launch
            } finally {
                _state.update { it.copy(preparing = it.preparing - key) }
            }
            // A paused or failed item can still be resumed: only its end for good settles what is kept.
            val ended = OfflineStore.downloader.state.first { s ->
                s.item(id).let { it == null || it.status == DownloadStatus.DONE || it.status == DownloadStatus.CANCELLED }
            }
            if (ended.item(id)?.status != DownloadStatus.DONE) {
                mutex.withLock {
                    pending = pending - key
                    sweep()
                }
            }
        }
    }

    /** Called by the download queue when every clip of the item [id] has landed: the level is recorded as kept. */
    suspend fun commit(id: String) = mutex.withLock {
        val key = DownloadIds.courseKeyOf(id)
        val pack = pending[key] ?: return@withLock
        val saved = files?.save(pack) ?: return@withLock
        pending = pending - key
        _state.update { it.copy(packs = it.packs + (key to saved)) }
        // An update replaced an older record: the clips only it named go.
        sweep()
    }

    /** Frees the level: its clips, except those another kept level plays. Its unit files stay, as for any unit opened once. */
    fun remove(course: String, language: String, level: String) {
        val key = packKey(course, language, level)
        scope.launch {
            mutex.withLock {
                files?.remove(key)
                _state.update { it.copy(packs = it.packs - key) }
                sweep()
            }
        }
    }

    private fun sweep() {
        files?.sweep(_state.value.packs.values + pending.values)
    }
}
