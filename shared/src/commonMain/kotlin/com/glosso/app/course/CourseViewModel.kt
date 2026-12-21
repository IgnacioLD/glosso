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
import com.glosso.app.audio.platformRecorder
import com.glosso.app.tutor.OpenRouter
import com.glosso.app.tutor.TutorSession
import com.glosso.app.tutor.TutorStore
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import com.glosso.app.platform.ioDispatcher

/** Where the learner is inside the course. */
sealed interface CourseRoute {
    data object Map : CourseRoute
    data class Unit(val id: String) : CourseRoute
    data class Step(val id: String, val step: String) : CourseRoute
    data class Reading(val id: String, val reading: String) : CourseRoute
    data object LevelTest : CourseRoute
    /** The test that opens the shut unit [id] for a learner who knows what comes before it. */
    data class JumpTest(val id: String) : CourseRoute
    /** The unit [id] just finished: what the learner can do now, and the way on; with the [notice] on learning outside the app when it is its turn. */
    data class UnitDone(val id: String, val notice: Boolean = false) : CourseRoute
    /** The exam that closes [level] ([LevelExam]): its way in, the paper, and its result. */
    data class Exam(val level: String) : CourseRoute
    /** A session of what is due today ([CourseReview]). */
    data object Review : CourseRoute
    /** The words met so far. */
    data object Vocabulary : CourseRoute
    /** "How to really learn": what the app alone does not give. */
    data object Notice : CourseRoute
    /** The grammar reference: every rule of the course, to look up. */
    data object Grammar : CourseRoute
    /** The rule of the unit [id], opened from the reference. */
    data class Rule(val id: String) : CourseRoute
}

/** A review session: its questions once their units are loaded, the one on screen and how it was answered. */
data class ReviewSession(
    val loading: Boolean = true,
    val error: String? = null,
    val questions: List<ReviewQuestion> = emptyList(),
    val index: Int = 0,
    val right: Int = 0,
    /** How the question on screen was answered; null while it waits. */
    val correct: Boolean? = null,
) {
    val current: ReviewQuestion? get() = questions.getOrNull(index)
}

/** A jump test while it runs: its units loading, or the test itself. */
data class JumpTestState(val loading: Boolean = true, val error: String? = null, val test: JumpTest? = null)

/** The level test while it runs: its units loading, or the test itself. */
data class LevelTestState(val loading: Boolean = true, val error: String? = null, val test: LevelTest? = null)

/**
 * A level exam: its pool once the level's units are loaded, the paper while it runs, and
 * [shown], the paper whose result is on screen (the one just finished, or the latest on record).
 */
data class ExamState(
    val level: String = "",
    val loading: Boolean = true,
    val error: String? = null,
    val pool: List<TestItem> = emptyList(),
    val exam: LevelExam? = null,
    val shown: List<ExamAnswer>? = null,
) {
    /** The questions a paper of this level asks. */
    val questions: Int get() = examItems(pool, seed = 0).size
}

data class CourseState(
    /** The course on screen: the language it teaches ([courseFor]). */
    val course: String = FIRST_COURSE,
    val loading: Boolean = true,
    val error: String? = null,
    /** True when the server has no such course (an older one): the learner keeps the themed lessons. */
    val missing: Boolean = false,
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
    private var repository = courseRepository(api, files, FIRST_COURSE)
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

    /** The conversation of the mission step ([openTutor]). */
    val tutor = TutorSession(viewModelScope, api, OpenRouter(), platformRecorder(), { tutorGoalsDone(_state.value.outline?.asksWords ?: true) }, ::speakTutor, ::hushTutor)

    val done: StateFlow<Set<String>> get() = CourseProgress.done

    private val _levelTest = MutableStateFlow(LevelTestState())
    val levelTest: StateFlow<LevelTestState> = _levelTest.asStateFlow()
    private var levelTestJob: Job? = null
    private val _jumpTest = MutableStateFlow(JumpTestState())
    val jumpTest: StateFlow<JumpTestState> = _jumpTest.asStateFlow()

    private val _exam = MutableStateFlow(ExamState())
    val exam: StateFlow<ExamState> = _exam.asStateFlow()

    private val _review = MutableStateFlow(ReviewSession())
    val review: StateFlow<ReviewSession> = _review.asStateFlow()
    private var reviewJob: Job? = null

    /** True while the vocabulary screen waits for the units its words come from. */
    private val _vocabularyLoading = MutableStateFlow(false)
    val vocabularyLoading: StateFlow<Boolean> = _vocabularyLoading.asStateFlow()

    /** Units whose words were looked for once this run, so a unit without any is not read again on every load. */
    private val backlogTried = HashSet<String>()
    /** Where the notice or the grammar reference was opened from: they close back onto it. */
    private var asideBack: CourseRoute = CourseRoute.Map

    private val _grammar = MutableStateFlow<List<GrammarEntry>>(emptyList())
    val grammar: StateFlow<List<GrammarEntry>> = _grammar.asStateFlow()

    private var unitJob: Job? = null
    private var loadJob: Job? = null
    private var backlogJob: Job? = null

    init {
        CourseProgress.init(services.context)
        CourseReview.init(services.context)
        TutorStore.init(services.context)
        CourseOffline.init(files)
        engine.onScored = { feedback ->
            ProgressStore.recordDrill(feedback.score, AchievementCatalog.takeSignals(profiles.current, profiles.history.value))
        }
        viewModelScope.launch {
            contentReloadSignal(LanguagePreferences.code, UiLanguage.current).collect { load() }
        }
    }

    fun load() {
        // A target without a course keeps its lessons.
        val course = courseFor(LanguagePreferences.code.value, UiLanguage.current.value) ?: return
        if (course != _state.value.course) {
            // Another course is other units under the same ids: nothing of the old one stays on screen or lands in the new one.
            listOf(unitJob, levelTestJob, reviewJob, backlogJob).forEach { it?.cancel() }
            backlogTried.clear()
            stopAudio()
            engine.clearResult()
            repository = courseRepository(api, files, course)
            _state.value = CourseState(course = course)
        }
        CourseProgress.use(course)
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, missing = false) }
            try {
                val found = repository.outline(UiLanguage.current.value)
                if (found == null) {
                    _state.update { it.copy(loading = false, missing = true) }
                    return@launch
                }
                val (language, outline) = found
                _state.update {
                    // Another language is other text: drop the units held in the old one.
                    val units = if (language == it.language) it.units else emptyMap()
                    it.copy(loading = false, language = language, outline = outline, units = units)
                }
                CourseProgress.placeExistingLearner(OnboardingStore.done.value) {
                    existingLearnerLevel(readProgressSnapshot(keyValueStore(services.context, PROGRESS_FILE)), outline.levels)
                }
                (_state.value.route as? CourseRoute.Unit)?.id?.let(::loadUnit)
                catchUpReview(outline)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = networkOrServerError(services.connectivity)) }
                UsageEvents.appError("content_failed", "lessons", e)
            }
        }
    }

    /** Applies [change] unless the learner went to another course meanwhile: its units go by the same ids. */
    private inline fun updateIn(course: String, change: (CourseState) -> CourseState) =
        _state.update { if (it.course == course) change(it) else it }

    /** Fetches a unit's content once; the map and Today need only the outline. */
    fun loadUnit(id: String) {
        val s = _state.value
        if (id in s.units) return
        val outline = s.outline?.units?.firstOrNull { it.id == id } ?: return
        unitJob?.cancel()
        _state.update { it.copy(unitError = null) }
        unitJob = viewModelScope.launch {
            runCatching { repository.unit(s.language, outline) }
                .onSuccess { unit -> updateIn(s.course) { it.copy(units = it.units + (id to unit)) } }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    updateIn(s.course) { it.copy(unitError = networkOrServerError(services.connectivity)) }
                    UsageEvents.appError("content_failed", "lesson", e)
                }
        }
    }

    fun open(route: CourseRoute) {
        stopAudio()
        engine.clearResult()
        val from = _state.value.route
        if ((route == CourseRoute.Notice || route == CourseRoute.Grammar) && from != route && from !is CourseRoute.Rule) asideBack = from
        _state.update { it.copy(route = route) }
        when (route) {
            is CourseRoute.Unit -> loadUnit(route.id)
            is CourseRoute.Step -> loadUnit(route.id)
            is CourseRoute.Reading -> loadUnit(route.id)
            is CourseRoute.JumpTest -> startJumpTest(route.id)
            is CourseRoute.Exam -> prepareExam(route.level)
            CourseRoute.Review -> startReview()
            CourseRoute.Vocabulary -> loadVocabulary()
            CourseRoute.Grammar -> loadGrammar()
            is CourseRoute.Rule -> loadUnit(route.id)
            is CourseRoute.UnitDone, CourseRoute.LevelTest, CourseRoute.Map, CourseRoute.Notice -> Unit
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
                updateIn(ready.course) { s -> s.copy(units = s.units + units.map { (u, unit) -> u.id to unit }) }
                LevelTest(units.flatMap { (u, unit) -> testItems(u.level, unit) }, seed = Random.nextInt(), levels = outline.levels)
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
                updateIn(ready.course) { s -> s.copy(units = s.units + units.map { (u, unit) -> u.id to unit }) }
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

    /**
     * Loads every unit of [level] for its exam, the kept copy first, so a downloaded level is
     * examined offline. A level with a unit that cannot be had is not examined in part.
     */
    fun prepareExam(level: String) {
        levelTestJob?.cancel()
        _exam.value = ExamState(level)
        levelTestJob = viewModelScope.launch {
            val ready = state.first { !it.loading || it.outline != null }
            val outlines = ready.outline?.units.orEmpty().filter { it.level == level }
            val units = unitsFor(outlines.map { it.id })
            val pool = outlines.mapNotNull { units[it.id] }.flatMap { examPool(level, it) }
            _exam.value = if (units.size < outlines.size || pool.isEmpty()) {
                ExamState(level, loading = false, error = ready.error ?: networkOrServerError(services.connectivity))
            } else {
                ExamState(level, loading = false, pool = pool)
            }
        }
    }

    /** Starts a new paper over the level prepared. */
    fun startExam() = _exam.update { it.copy(exam = LevelExam(it.level, examItems(it.pool, Random.nextInt())), shown = null) }

    /** Shows the latest paper on record again. */
    fun showLatestExam() = _exam.update { s ->
        s.copy(shown = CourseProgress.exams.value[examKey(_state.value.outline?.language.orEmpty(), s.level)]?.latest)
    }

    /**
     * Answers [item]; a second tap is ignored. The last answer keeps the paper and sends what
     * was missed to the review at once, so leaving the result screen loses nothing.
     */
    fun answerExam(item: TestItem, correct: Boolean) {
        val before = _exam.value.exam?.takeIf { it.current == item } ?: return
        val exam = before.answered(correct)
        stopAudio()
        if (!exam.finished) {
            _exam.update { it.copy(exam = exam) }
            return
        }
        val language = _state.value.outline?.language.orEmpty()
        CourseProgress.recordExam(language, exam.level, exam.record)
        CourseReview.update { failedInExam(it, exam.record, _state.value.units, CourseReview.today()) }
        _exam.update { it.copy(exam = null, shown = exam.record) }
    }

    /**
     * The content of the units [ids], the kept copy first: a review must open at once and
     * offline. A unit that cannot be had is left out.
     */
    private suspend fun unitsFor(ids: Collection<String>): Map<String, CourseUnit> {
        val s = _state.value
        val outlines = s.outline?.units.orEmpty().associateBy { it.id }
        val gate = Semaphore(4)
        val loaded = coroutineScope {
            ids.distinct().filter { it !in s.units }.mapNotNull(outlines::get).map { u ->
                async {
                    try {
                        gate.withPermit { u.id to repository.unit(s.language, u, keptFirst = true) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        updateIn(s.course) { if (it.language == s.language) it.copy(units = it.units + loaded) else it }
        val units = _state.value.units
        return ids.mapNotNull { id -> units[id]?.let { id to it } }.toMap()
    }

    /**
     * Brings the review items in line with the course as loaded: those of units it no longer
     * has are dropped, and a unit finished before reviews existed gets its words scheduled,
     * [NEW_PER_DAY] a day from today.
     */
    private fun catchUpReview(outline: CourseOutline) {
        CourseReview.use(outline.language)
        CourseReview.update { dropMissingUnits(it, outline.units.mapTo(HashSet()) { u -> u.id }) }
        if (!outline.asksWords) return
        val scheduled = CourseReview.items.value.filter { it.kind == WORD }.mapTo(HashSet()) { it.unit }
        val waiting = outline.units.map { it.id }
            .filter { it !in scheduled && it !in backlogTried && unitPassed(it) { u, s -> CourseProgress.isDone(u, s) } }
        if (waiting.isEmpty()) return
        backlogTried += waiting
        backlogJob = viewModelScope.launch {
            val units = unitsFor(waiting)
            CourseReview.update { items -> waiting.mapNotNull(units::get).fold(items) { all, unit -> scheduleWords(all, unit, CourseReview.today()) } }
        }
    }

    /** Starts a session over what is due today; items whose content is gone are dropped on the way. */
    fun startReview() {
        reviewJob?.cancel()
        _review.value = ReviewSession()
        reviewJob = viewModelScope.launch {
            val ready = state.first { !it.loading || it.outline != null }
            val outline = ready.outline
            if (outline == null) {
                _review.value = ReviewSession(loading = false, error = ready.error ?: networkOrServerError(services.connectivity))
                return@launch
            }
            val levels = outline.units.associate { it.id to it.level }
            val seed = Random.nextInt()
            while (true) {
                val before = CourseReview.items.value
                val picked = sessionItems(before, CourseReview.today(), seed, outline.asksWords)
                val units = unitsFor(picked.map { it.unit })
                units.values.forEach { unit -> CourseReview.update { dropVanished(it, unit) } }
                val live = CourseReview.items.value.mapTo(HashSet()) { it.key }
                val all = _state.value.units
                val questions = picked.filter { it.key in live }.mapNotNull { item ->
                    val unit = units[item.unit] ?: return@mapNotNull null
                    val pool = all.filterKeys { levels[it] == levels[item.unit] }.values.flatMap { it.vocab }
                    question(item, unit, pool, seed + item.key.hashCode())
                }
                // Everything picked was gone from the course: pick again from what is left.
                if (questions.isEmpty() && CourseReview.items.value != before) continue
                val unreachable = questions.isEmpty() && picked.isNotEmpty()
                _review.value = ReviewSession(
                    loading = false,
                    questions = questions,
                    error = if (unreachable) networkOrServerError(services.connectivity) else null,
                )
                break
            }
        }
    }

    /** Records the answer to the question on screen; a second one is ignored. */
    fun answerReview(correct: Boolean) {
        val s = _review.value
        val q = s.current ?: return
        if (s.correct != null) return
        _review.value = s.copy(correct = correct, right = s.right + if (correct) 1 else 0)
        CourseReview.update { answered(it, q.item, correct, _state.value.units[q.item.unit], CourseReview.today()) }
        ProgressStore.recordAnswer(correct, (q as? ReviewQuestion.Grammar)?.let { skillOf(it.exercise) } ?: "VOCABULARY")
    }

    fun nextReview() {
        _review.update { it.copy(index = it.index + 1, correct = null) }
        if (_review.value.current == null) TutorStore.reviewFinished()
    }

    /** A practice answer: an exercise got wrong comes back in review. */
    fun practiceAnswered(unit: CourseUnit, exercise: Exercise, correct: Boolean) {
        if (!correct) CourseReview.update { failedInPractice(it, unit.id, exercise, CourseReview.today()) }
    }

    /** Loads the units the learner's words come from, so the vocabulary screen can show their meanings. */
    fun loadVocabulary() {
        _vocabularyLoading.value = true
        viewModelScope.launch {
            val units = unitsFor(CourseReview.items.value.filter { it.kind == WORD }.map { it.unit })
            units.values.forEach { unit -> CourseReview.update { dropVanished(it, unit) } }
            _vocabularyLoading.value = false
        }
    }

    /**
     * Builds the grammar reference: at once from the syllabus and the units in memory, then
     * again with every unit kept on the device, read in the background and not held.
     */
    private fun loadGrammar() {
        viewModelScope.launch {
            val s = state.first { !it.loading || it.outline != null }
            val outline = s.outline ?: return@launch
            _grammar.value = grammarIndex(outline, s.units)
            _grammar.value = withContext(ioDispatcher) {
                grammarIndex(outline, outline.units.mapNotNull { u -> (s.units[u.id] ?: repository.keptUnit(s.language, u))?.let { u.id to it } }.toMap())
            }
        }
    }

    fun markWordKnown(item: ReviewItem) = CourseReview.update { markKnown(it, item) }

    fun bringWordBack(item: ReviewItem) = CourseReview.update { bringBack(it, item, CourseReview.today()) }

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
            CourseRoute.Notice, CourseRoute.Grammar -> asideBack
            is CourseRoute.Rule -> CourseRoute.Grammar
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
        if (fresh) TutorStore.stepCompleted()
        val level = _state.value.outline?.units?.firstOrNull { it.id == unit }?.level.orEmpty()
        if (untouched) UsageEvents.unitStarted(unit, level)
        if (fresh) UsageEvents.courseStep(unit, step)
        val after = stepAfter(step)
        val passedNow = !wasPassed && unitPassed(unit, isDone)
        if (passedNow) _state.value.units[unit]?.let { content -> CourseReview.update { scheduleWords(it, content, CourseReview.today() + 1) } }
        open(
            when {
                // The step that completes the unit ends on its closing screen, whatever order the steps were done in.
                passedNow -> CourseRoute.UnitDone(unit, notice = noticeDue(unit, level)).also { UsageEvents.unitCompleted(unit, level) }
                after != null -> CourseRoute.Step(unit, after)
                else -> CourseRoute.Unit(unit)
            },
        )
    }

    /** The notice on learning outside the app closes the first unit a learner finishes and the last unit of each level. */
    private fun noticeDue(unit: String, level: String): Boolean {
        val lastOfLevel = _state.value.outline?.units?.lastOrNull { it.level == level }?.id == unit
        val first = !CourseReview.noticeSeen
        if (first) CourseReview.noticeShown()
        return first || lastOfLevel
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
        if (units.isNotEmpty()) CourseOffline.download(s.course, s.language, level, title, units)
    }

    fun removeLevel(level: String) = _state.value.let { CourseOffline.remove(it.course, it.language, level) }

    fun togglePiece() = piece.toggle()

    fun setPieceSlow(slow: Boolean) = piece.setSlow(slow)

    fun stopAudio() {
        piece.stop()
        engine.player.stop()
        tutor.leave()
    }

    /** Enters the conversation of [unit]'s mission, in the course and the interface language on screen. */
    fun openTutor(unit: String) = tutor.open(_state.value.course, _state.value.language, unit)

    private var tutorReply: CompletableDeferred<Unit>? = null

    /** Plays the tutor's spoken reply to its end. The player takes a file, so the reply passes through the cache folder. */
    private suspend fun speakTutor(mp3: ByteArray) {
        // shortcut: the reply is played once it has all arrived (about half a second for a line), feed the player the stream if replies get long.
        val file = files.cacheDir / "tutor-reply.mp3"
        if (withContext(ioDispatcher) { runCatching { files.fileSystem.write(file) { write(mp3) } } }.isFailure) return
        piece.stop()
        val done = CompletableDeferred<Unit>().also { tutorReply = it }
        engine.player.playFile(file.toString()) { done.complete(Unit) }
        done.await()
    }

    /** Stops the tutor's reply; the player says nothing when stopped, so the wait for it ends here. */
    private fun hushTutor() {
        engine.player.stop()
        tutorReply?.complete(Unit)
    }

    /** Records [text] of [unit], or stops and scores it, with the same engine as free practice; the unit's level lets the scorer judge how it flowed. */
    fun toggleRecord(unit: String, text: String) = engine.toggle(text, level = levelOf(unit))

    private fun levelOf(unit: String): String? = _state.value.outline?.units?.firstOrNull { it.id == unit }?.level

    /** Debug-only: scores the recording of [text] as the take, so real speech reaches the scorer without a microphone. Inert in release builds. */
    fun debugNativeTake(unit: CourseUnit, text: String) {
        if (!services.config.debug) return
        val path = unit.clips.entries.firstOrNull { it.key.endsWith("|1|$text") }?.value ?: return
        viewModelScope.launch {
            runCatching { services.onDevice.decodeToWav16k(withContext(ioDispatcher) { AssetResolver.localBytes(path) } ?: api.assetBytes(path)) }
                .getOrNull()?.let { engine.debugScoreWav(it, text, null, emptyList(), null, level = levelOf(unit.id)) }
        }
    }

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
