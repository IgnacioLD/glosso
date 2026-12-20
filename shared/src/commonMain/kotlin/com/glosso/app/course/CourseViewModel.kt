package com.glosso.app.course

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.glosso.app.AchievementCatalog
import com.glosso.app.AppServices
import com.glosso.app.AssetResolver
import com.glosso.app.AttemptState
import com.glosso.app.LanguagePreferences
import com.glosso.app.LocalAppServices
import com.glosso.app.PracticeEngine
import com.glosso.app.ProfileStore
import com.glosso.app.ProgressStore
import com.glosso.app.UiLanguage
import com.glosso.app.UsageEvents
import com.glosso.app.appApi
import com.glosso.app.audio.PieceState
import com.glosso.app.audio.PiecePlayer
import com.glosso.app.audio.SLOW_RATE
import com.glosso.app.contentReloadSignal
import com.glosso.app.networkOrServerError
import com.glosso.app.platform.appFiles
import com.glosso.app.OnboardingStore
import com.glosso.app.PROGRESS_FILE
import com.glosso.app.platform.keyValueStore
import com.glosso.app.readProgressSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where the learner is inside the course. */
sealed interface CourseRoute {
    data object Map : CourseRoute
    data class Unit(val id: String) : CourseRoute
    data class Step(val id: String, val step: String) : CourseRoute
    data class Reading(val id: String, val reading: String) : CourseRoute
    data object LevelTest : CourseRoute
    /** The test that opens the shut unit [id] for a learner who knows what comes before it. */
    data class JumpTest(val id: String) : CourseRoute
    /** The unit [id] just finished: what the learner can do now, and the way on. */
    data class UnitDone(val id: String) : CourseRoute
    /** A short quiz over units already passed. */
    data object Review : CourseRoute
}

/** A jump test while it runs: its units loading, or the test itself. */
data class JumpTestState(val loading: Boolean = true, val error: String? = null, val test: JumpTest? = null)

/** The level test while it runs: its units loading, or the test itself. */
data class LevelTestState(val loading: Boolean = true, val error: String? = null, val test: LevelTest? = null)

data class CourseState(
    val loading: Boolean = true,
    val error: String? = null,
    /** The course folder in use: the interface language, or English when it has none. */
    val language: String = FALLBACK_LANGUAGE,
    val outline: CourseOutline? = null,
    val units: Map<String, CourseUnit> = emptyMap(),
    val unitError: String? = null,
    val route: CourseRoute = CourseRoute.Map,
)

/** The course of the Lessons tab: its map, the open unit or step, its audio and the spoken takes. */
class CourseViewModel(private val services: AppServices) : ViewModel() {

    private val api = appApi
    private val profiles = ProfileStore.get(services.context)
    private val files = appFiles(services.context)
    private val repository = courseRepository(api, files)
    private val engine = PracticeEngine(
        api,
        viewModelScope,
        services.context,
        profiles,
        services.onDevice,
        exerciseKind = "course",
        screen = "lesson",
        debugTools = services.config.debug,
    )
    private val piece = PiecePlayer(engine.player, { PIECE_VOICE }) { AssetResolver.audio(it, api) }

    val attempt: StateFlow<AttemptState> = engine.state
    val level: StateFlow<Float> = engine.level
    val playing: StateFlow<Boolean> = engine.playing
    val loadingAudio: StateFlow<Boolean> = engine.loading
    val pieceState: StateFlow<PieceState> = piece.state

    private val _state = MutableStateFlow(CourseState())
    val state: StateFlow<CourseState> = _state.asStateFlow()

    val done: StateFlow<Set<String>> get() = CourseProgress.done

    private val _levelTest = MutableStateFlow(LevelTestState())
    val levelTest: StateFlow<LevelTestState> = _levelTest.asStateFlow()
    private var levelTestJob: Job? = null
    private val _jumpTest = MutableStateFlow(JumpTestState())
    val jumpTest: StateFlow<JumpTestState> = _jumpTest.asStateFlow()

    private var unitJob: Job? = null

    init {
        CourseProgress.init(services.context)
        CourseOffline.init(files)
        CourseProgress.placeExistingLearner(OnboardingStore.done.value) {
            existingLearnerLevel(readProgressSnapshot(keyValueStore(services.context, PROGRESS_FILE)))
        }
        engine.onScored = { feedback ->
            ProgressStore.recordDrill(feedback.score, AchievementCatalog.takeSignals(profiles.current, profiles.history.value))
        }
        viewModelScope.launch {
            contentReloadSignal(LanguagePreferences.code, UiLanguage.current).collect { load() }
        }
    }

    fun load() {
        // Only English is a course; other targets keep their lessons.
        if (LanguagePreferences.code.value != "en") return
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            runCatching { repository.outline(UiLanguage.current.value) }
                .onSuccess { (language, outline) ->
                    _state.update {
                        // Another language is other text: drop the units held in the old one.
                        val units = if (language == it.language) it.units else emptyMap()
                        it.copy(loading = false, language = language, outline = outline, units = units)
                    }
                    (_state.value.route as? CourseRoute.Unit)?.id?.let(::loadUnit)
                }
                .onFailure { e ->
                    _state.update { it.copy(loading = false, error = networkOrServerError(services.connectivity)) }
                    UsageEvents.appError("content_failed", "lessons", e)
                }
        }
    }

    /** Fetches a unit's content once; the map and Today need only the outline. */
    fun loadUnit(id: String) {
        val s = _state.value
        if (id in s.units) return
        val outline = s.outline?.units?.firstOrNull { it.id == id } ?: return
        unitJob?.cancel()
        _state.update { it.copy(unitError = null) }
        unitJob = viewModelScope.launch {
            runCatching { repository.unit(s.language, outline) }
                .onSuccess { unit -> _state.update { it.copy(units = it.units + (id to unit)) } }
                .onFailure { e ->
                    _state.update { it.copy(unitError = networkOrServerError(services.connectivity)) }
                    UsageEvents.appError("content_failed", "lesson", e)
                }
        }
    }

    fun open(route: CourseRoute) {
        stopAudio()
        engine.clearResult()
        _state.update { it.copy(route = route) }
        when (route) {
            is CourseRoute.Unit -> loadUnit(route.id)
            is CourseRoute.Step -> loadUnit(route.id)
            is CourseRoute.Reading -> loadUnit(route.id)
            is CourseRoute.JumpTest -> startJumpTest(route.id)
            CourseRoute.Review -> startReview()
            is CourseRoute.UnitDone, CourseRoute.LevelTest, CourseRoute.Map -> Unit
        }
    }

    /**
     * Starts a new level test: fetches the units that lend it their exercises
     * ([levelTestUnits]) and builds the test over them. Waits for the course outline
     * when it is still loading, as on the last onboarding page.
     */
    fun startLevelTest() {
        levelTestJob?.cancel()
        _levelTest.value = LevelTestState()
        levelTestJob = viewModelScope.launch {
            runCatching {
                val ready = state.first { !it.loading || it.outline != null }
                val outline = ready.outline ?: error(ready.error ?: "No course")
                val sources = levelTestUnits(outline.units)
                val units = coroutineScope {
                    sources.map { u -> async { u to (ready.units[u.id] ?: repository.unit(ready.language, u)) } }.awaitAll()
                }
                _state.update { s -> s.copy(units = s.units + units.map { (u, unit) -> u.id to unit }) }
                LevelTest(units.flatMap { (u, unit) -> testItems(u.level, unit) }, seed = Random.nextInt())
            }
                .onSuccess { test -> _levelTest.value = LevelTestState(loading = false, test = test) }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    _levelTest.value = LevelTestState(loading = false, error = networkOrServerError(services.connectivity))
                    UsageEvents.appError("content_failed", "lessons", e)
                }
        }
    }

    /** Answers [item]; a second tap on an item already answered is ignored. */
    fun answerLevelTest(item: TestItem, correct: Boolean) {
        _levelTest.update { s -> if (s.test?.current != item) s else s.copy(test = s.test.answered(correct)) }
        stopAudio()
    }

    /**
     * Starts the jump test towards the shut unit [target]: fetches a sample of the units
     * it would skip ([jumpTestUnits]) and builds the test over their exercises.
     */
    fun startJumpTest(target: String) {
        levelTestJob?.cancel()
        _jumpTest.value = JumpTestState()
        levelTestJob = viewModelScope.launch {
            runCatching {
                val ready = state.first { !it.loading || it.outline != null }
                val outline = ready.outline ?: error(ready.error ?: "No course")
                val isDone = { u: String, s: String -> CourseProgress.isDone(u, s) }
                val states = unitStates(outline.units, isDone, CourseProgress.start.value, CourseProgress.startUnit.value)
                val stretches = jumpStretches(unitsToJump(states, target, isDone))
                val units = coroutineScope {
                    stretches.flatMap(::jumpTestUnits).map { u -> async { u to (ready.units[u.id] ?: repository.unit(ready.language, u)) } }.awaitAll()
                }.toMap()
                _state.update { s -> s.copy(units = s.units + units.map { (u, unit) -> u.id to unit }) }
                // A stretch with nothing to ask is left out: it cannot be failed.
                val asked = stretches.map { stretch ->
                    JumpStretch(stretch.first().level, stretch.first().id, jumpTestUnits(stretch).flatMap { u -> testItems(u.level, units.getValue(u)) })
                }.filter { it.total > 0 }
                check(asked.isNotEmpty()) { "No questions for a jump to $target" }
                JumpTest(target, asked, seed = Random.nextInt())
            }
                .onSuccess { test -> _jumpTest.value = JumpTestState(loading = false, test = test) }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    _jumpTest.value = JumpTestState(loading = false, error = networkOrServerError(services.connectivity))
                    UsageEvents.appError("content_failed", "lessons", e)
                }
        }
    }

    /** Starts a review: a few questions from units already passed, kept ones first in line when offline. */
    fun startReview() {
        levelTestJob?.cancel()
        _jumpTest.value = JumpTestState()
        levelTestJob = viewModelScope.launch {
            runCatching {
                val ready = state.first { !it.loading || it.outline != null }
                val outline = ready.outline ?: error(ready.error ?: "No course")
                val seed = Random.nextInt()
                val sources = reviewUnits(outline.units, { u, s -> CourseProgress.isDone(u, s) }, seed)
                val units = coroutineScope {
                    sources.map { u -> async { u to (ready.units[u.id] ?: repository.unit(ready.language, u)) } }.awaitAll()
                }
                _state.update { s -> s.copy(units = s.units + units.map { (u, unit) -> u.id to unit }) }
                val pool = units.flatMap { (u, unit) -> testItems(u.level, unit) }
                check(pool.isNotEmpty()) { "Nothing to review" }
                JumpTest(REVIEW, listOf(JumpStretch("", "", pool, REVIEW_QUESTIONS)), seed)
            }
                .onSuccess { test -> _jumpTest.value = JumpTestState(loading = false, test = test) }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    _jumpTest.value = JumpTestState(loading = false, error = networkOrServerError(services.connectivity))
                    UsageEvents.appError("content_failed", "lessons", e)
                }
        }
    }

    /** Answers [item]; a second tap is ignored. What the test opens is opened at once, so leaving the result screen loses nothing. */
    fun answerJumpTest(item: TestItem, correct: Boolean) {
        _jumpTest.update { s -> if (s.test?.current != item) s else s.copy(test = s.test.answered(correct)) }
        _jumpTest.value.test?.reached?.let { CourseProgress.skipTo(it) }
        stopAudio()
    }

    /** Plays the clip of a test item. */
    fun playTestItem(item: TestItem) {
        val unit = _state.value.units[item.unitId] ?: return
        item.exercise.audio?.let { play(unit, "narrator", it) }
    }

    /** One level up: a step or reading to its unit, a unit to the map. */
    fun back() = open(
        when (val r = _state.value.route) {
            is CourseRoute.Step -> CourseRoute.Unit(r.id)
            is CourseRoute.Reading -> CourseRoute.Unit(r.id)
            is CourseRoute.JumpTest -> CourseRoute.Unit(r.id)
            is CourseRoute.UnitDone -> CourseRoute.Unit(r.id)
            else -> CourseRoute.Map
        },
    )

    /** Marks [step] done and moves on to the unit's next core step, or back to the unit after the last or after an extra. */
    fun finishStep(unit: String, step: String) {
        val isDone = { u: String, s: String -> CourseProgress.isDone(u, s) }
        val wasPassed = unitPassed(unit, isDone)
        val untouched = COURSE_STEPS.none { isDone(unit, it) }
        val fresh = !isDone(unit, step)
        CourseProgress.complete(unit, step)
        val level = _state.value.outline?.units?.firstOrNull { it.id == unit }?.level.orEmpty()
        if (untouched) UsageEvents.unitStarted(unit, level)
        if (fresh) UsageEvents.courseStep(unit, step)
        val after = stepAfter(step)
        open(
            when {
                // The step that completes the unit ends on its closing screen, whatever order the steps were done in.
                !wasPassed && unitPassed(unit, isDone) -> CourseRoute.UnitDone(unit).also { UsageEvents.unitCompleted(unit, level) }
                after != null -> CourseRoute.Step(unit, after)
                else -> CourseRoute.Unit(unit)
            },
        )
    }

    /** Plays one course clip; a text without a recorded clip stays silent rather than speaking with another voice. */
    fun play(unit: CourseUnit, speaker: String, text: String, slow: Boolean = false) {
        val recordedSlow = if (slow) unit.clips[clipKey(speaker, text, slow = true)] else null
        val path = recordedSlow ?: unit.clips[clipKey(speaker, text)] ?: return
        piece.stop()
        // Only episodes are recorded slow; any other clip slows by rate, as Glosso's drills do.
        engine.play(AssetResolver.audio(path, api), if (slow && recordedSlow == null) SLOW_RATE else 1f)
        UsageEvents.audioPlayed("line", slow)
    }

    /** Loads a sequence of lines (an episode, a reading) to play one after another with [togglePiece]. */
    fun loadPiece(unit: CourseUnit, lines: List<StoryLine>) {
        piece.load(
            lines.map { line ->
                val text = line.en.orEmpty()
                buildMap {
                    unit.clips[clipKey(line.speaker, text)]?.let { put(PIECE_VOICE, it) }
                    unit.clips[clipKey(line.speaker, text, slow = true)]?.let { put("$PIECE_VOICE:slow", it) }
                }
            },
        )
    }

    /** Downloads every unit and clip of [level]; [title] names it in the download notification. */
    fun downloadLevel(level: String, title: String) {
        val s = _state.value
        val units = s.outline?.units?.filter { it.level == level }.orEmpty()
        if (units.isNotEmpty()) CourseOffline.download(s.language, level, title, units)
    }

    fun removeLevel(level: String) = CourseOffline.remove(_state.value.language, level)

    fun togglePiece() = piece.toggle()

    fun setPieceSlow(slow: Boolean) = piece.setSlow(slow)

    fun stopAudio() {
        piece.stop()
        engine.player.stop()
    }

    /** Records [text], or stops and scores it, with the same engine as free practice. */
    fun toggleRecord(text: String) = engine.toggle(text)

    fun playTake() = engine.playTake()

    fun clearTake() = engine.clearResult()

    fun downloadOnDeviceModel() = engine.downloadOnDeviceModel()

    override fun onCleared() {
        piece.clear()
        engine.release()
    }

    private companion object {
        /** A course line has one voice, its speaker's: the piece needs only a name for it. */
        const val PIECE_VOICE = "course"
    }
}

@Composable
fun courseViewModel(): CourseViewModel {
    val services = LocalAppServices.current
    return viewModel { CourseViewModel(services) }
}
