package com.glosso.app.course

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.glosso.app.Eyebrow
import com.glosso.app.GlossoTag
import com.glosso.app.LessonHeroSurface
import com.glosso.app.LessonHeroTitle
import com.glosso.app.NotEvaluatedCard
import com.glosso.app.OnDeviceModelOffer
import com.glosso.app.LocalAppConfig
import com.glosso.app.PrimaryButton
import com.glosso.app.ProgressStore
import com.glosso.app.QuietTextButton
import com.glosso.app.RecordingDeck
import com.glosso.app.ResultCard
import com.glosso.app.SecondaryButton
import com.glosso.app.WordChip
import com.glosso.app.cardBorder
import com.glosso.app.deckState
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Space
import com.glosso.app.audio.PieceStatus
import com.glosso.app.platform.PlatformBackHandler
import com.glosso.app.resources.*
import com.glosso.app.tutor.TutorSession
import com.glosso.app.tutor.TutorSettingsScreen
import com.glosso.app.tutor.TutorStage
import com.glosso.app.tutor.TutorUi
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** One step of a unit; finishing it marks it done and moves on to the next step. */
@Composable
internal fun StepScreen(vm: CourseViewModel, course: CourseOutline, state: UnitState, unit: CourseUnit, step: String) {
    val eyebrow = stringResource(Res.string.course_unit_step, state.number, stepName(step))
    val back = { vm.back() }
    val finish = { vm.finishStep(unit.id, step) }
    val names = course.story.characters.associate { it.id to it.name.substringBefore(' ') }
    key(unit.id, step) {
        when (step) {
            "episode" -> EpisodeStep(vm, unit, names, eyebrow, back, finish)
            "discover" -> QuestionsStep(unit.id, step, eyebrow, unit.discover, back, finish) { vm.play(unit, NARRATOR, it) }
            "explanation" -> CourseScaffold(eyebrow, null, back, bottom = {
                CourseActions {
                    PrimaryButton(stringResource(Res.string.course_got_it), onClick = finish)
                    QuietTextButton(stringResource(Res.string.grammar_all), onClick = { vm.open(CourseRoute.Grammar) }, modifier = Modifier.fillMaxWidth())
                }
            }, report = ReportItem(unit.id, step, shown = blocksOf(unit.explanation))) {
                unit.explanation.forEach { block -> ExplanationBlock(block) { vm.play(unit, NARRATOR, it) } }
            }
            "practice" -> PracticeStep(vm, unit, eyebrow, back, finish)
            "sound" -> SoundStep(vm, unit, eyebrow, back, finish)
            "rehearsal" -> RehearsalStep(vm, unit, names, eyebrow, back, finish)
            "task" -> TaskStep(vm, unit, state.unit, eyebrow, back, finish)
            "fluency" -> FluencyStep(vm, unit, eyebrow, back, finish)
        }
    }
}

internal const val NARRATOR = "narrator"

/** A speaker's first name for the line's label; the narrator has none. */
private fun nameOf(names: Map<String, String>, speaker: String): String? =
    if (speaker == NARRATOR) null else names[speaker] ?: speaker.replaceFirstChar { it.uppercase() }

/** Listen first (text hidden), then read along, then answer questions about what happened. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EpisodeStep(vm: CourseViewModel, unit: CourseUnit, names: Map<String, String>, eyebrow: String, back: () -> Unit, finish: () -> Unit) {
    var showText by remember { mutableStateOf(false) }
    var showNative by remember { mutableStateOf(false) }
    var slow by remember { mutableStateOf(true) }
    var questions by remember { mutableStateOf(false) }
    val piece by vm.pieceState.collectAsState()
    val done by vm.done.collectAsState()
    // The questions come after the listening: they are the main action only once the
    // episode was heard to the end, now or on an earlier visit. Before that they stay
    // one quiet tap away, for a learner who heard it elsewhere.
    var heard by rememberSaveable(unit.id) { mutableStateOf(stepKey(unit.id, "episode") in done) }
    // Only an ending played on this screen counts: the player may still hold another piece's.
    var played by remember { mutableStateOf(false) }
    LaunchedEffect(piece.status, piece.finished) {
        if (piece.status == PieceStatus.PLAYING) played = true
        if (piece.finished && played) heard = true
    }
    val lines = unit.episode.lines
    val focus = remember(unit.id) { runCatching { Regex(unit.focus.pattern, RegexOption.IGNORE_CASE) }.getOrNull() }
    LaunchedEffect(unit.id) { vm.loadPiece(unit, lines) }
    LaunchedEffect(slow) { vm.setPieceSlow(slow) }
    if (questions) {
        QuestionsStep(unit.id, "episode", eyebrow, unit.episode.questions, { questions = false }, finish) { vm.play(unit, NARRATOR, it) }
        return
    }
    CourseScaffold(eyebrow, null, back, bottom = {
        val toQuestions = {
            vm.stopAudio()
            if (unit.episode.questions.isEmpty()) finish() else questions = true
        }
        CourseActions {
            if (heard) {
                PrimaryButton(stringResource(Res.string.course_questions), onClick = toQuestions)
            } else {
                QuietTextButton(
                    text = stringResource(Res.string.course_episode_heard),
                    onClick = toQuestions,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }) {
        LessonHeroSurface(
            kicker = stringResource(Res.string.course_episode_kicker),
            tags = { GlossoTag(stringResource(Res.string.course_episode_lines, lines.size)) },
        ) {
            // The scene sets up the listening, so it is shown whole.
            LessonHeroTitle(unit.episode.title, unit.episode.scene, objectiveLines = Int.MAX_VALUE)
            Spacer(Modifier.height(Space.x20))
            PrimaryButton(
                text = stringResource(
                    when (piece.status) {
                        PieceStatus.PLAYING, PieceStatus.LOADING -> Res.string.course_pause
                        PieceStatus.PAUSED -> Res.string.course_resume
                        PieceStatus.IDLE -> if (heard) Res.string.course_play_again else Res.string.course_play_episode
                    },
                ),
                onClick = { vm.togglePiece() },
            )
        }
        if (!showText) Note(stringResource(Res.string.course_episode_first))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.x8), verticalArrangement = Arrangement.spacedBy(Space.x8)) {
            Toggle(stringResource(Res.string.course_toggle_text), showText) { showText = it }
            if (lines.any { !it.native.isNullOrBlank() }) {
                Toggle(stringResource(Res.string.course_toggle_translation), showNative) { showNative = it; if (it) showText = true }
            }
            Toggle(stringResource(Res.string.course_toggle_slow), slow) { slow = it }
        }
        Column(verticalArrangement = Arrangement.spacedBy(Space.x4)) {
            lines.forEachIndexed { i, line ->
                SpokenLine(
                    speaker = nameOf(names, line.speaker),
                    english = line.en.orEmpty(),
                    native = line.native,
                    showText = showText,
                    showNative = showNative,
                    highlight = focus,
                    current = piece.isActive && piece.currentParagraph == i,
                ) { vm.play(unit, line.speaker, line.en.orEmpty(), slow) }
            }
        }
        if (showText && unit.focus.label.isNotBlank()) {
            Text(
                stringResource(Res.string.course_episode_focus, unit.focus.label),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Multiple-choice questions one at a time, each with the reason for its answer. */
@Composable
private fun QuestionsStep(unit: String, step: String, eyebrow: String, items: List<Question>, back: () -> Unit, finish: () -> Unit, play: (String) -> Unit) {
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { finish() }
        return
    }
    var index by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf<Int?>(null) }
    val q = items[index]
    val last = index == items.lastIndex
    CourseScaffold(eyebrow, index / items.size.toFloat(), back, bottom = {
        CourseActions {
            PrimaryButton(
                stringResource(if (last) Res.string.course_finish else Res.string.course_next),
                onClick = { if (last) finish() else { index++; picked = null } },
                enabled = picked != null,
            )
        }
    }, report = ReportItem(unit, step, "question ${index + 1}", (q.examples + q.prompt).joinToString("\n"), picked?.let(q.options::getOrNull), q.options.getOrNull(q.answer))) {
        q.examples.forEach { example ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayButton(onClick = { play(example) })
                Text(example, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        Text(q.prompt, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        Options(q.options, picked, q.answer) { picked = it }
        picked?.let { Verdict(it == q.answer, q.why) }
    }
}

@Composable
internal fun kindLabel(type: String): String = stringResource(
    when (type) {
        "interpret" -> Res.string.course_kind_interpret
        "discriminate" -> Res.string.course_kind_discriminate
        "dictation" -> Res.string.course_kind_dictation
        "order" -> Res.string.course_kind_order
        "gap" -> Res.string.course_kind_gap
        "transform" -> Res.string.course_kind_transform
        "find_error" -> Res.string.course_kind_find_error
        "trap" -> Res.string.course_kind_trap
        "shadow" -> Res.string.course_kind_shadow
        else -> Res.string.course_kind_speak
    },
)

@Composable
internal fun defaultPrompt(type: String): String? = when (type) {
    "dictation" -> Res.string.course_prompt_dictation
    "order" -> Res.string.course_prompt_order
    "gap" -> Res.string.course_prompt_gap
    "find_error" -> Res.string.course_prompt_find_error
    "trap" -> courseText(currentCourse(), Res.string.course_prompt_trap, Res.string.course_prompt_trap_ru)
    "shadow" -> Res.string.course_prompt_shadow
    "transform" -> Res.string.course_prompt_transform
    else -> null
}?.let { stringResource(it) }

internal val GAP = Regex("_{2,}")

/**
 * The exercise ladder, one at a time: the core items, and after a mistake one more
 * of the same kind from `extra` ([Ladder]). Shadowing is scored by Glosso's engine;
 * an open spoken answer is compared with the model by the learner.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PracticeStep(vm: CourseViewModel, unit: CourseUnit, eyebrow: String, back: () -> Unit, finish: () -> Unit) {
    var ladder by remember(unit.id) { mutableStateOf(Ladder.of(unit)) }
    if (ladder.queue.isEmpty()) {
        LaunchedEffect(Unit) { finish() }
        return
    }
    val e = ladder.current
    val kind = kindOf(e)
    val core = remember(unit.id) { unit.exercises.map { it.id }.toSet() }
    var picked by remember(ladder.index) { mutableStateOf<Int?>(null) }
    var typed by remember(ladder.index) { mutableStateOf("") }
    var built by remember(ladder.index) { mutableStateOf(listOf<Int>()) }
    var checked by remember(ladder.index) { mutableStateOf<Boolean?>(null) }
    var replays by remember(ladder.index) { mutableIntStateOf(0) }
    val attempt by vm.attempt.collectAsState()
    val focusManager = LocalFocusManager.current
    val speaker = { if (e.type == "discriminate") "variety${replays % e.voices.coerceAtLeast(1) + 1}" else NARRATOR }
    fun listen() {
        e.audio?.let { vm.play(unit, speaker(), it) }
        replays++
    }
    LaunchedEffect(ladder.index) {
        vm.clearTake()
        if (e.audio != null && (kind == ExerciseKind.CHOICE || kind == ExerciseKind.SPOKEN || e.type == "dictation")) listen()
    }
    fun grade(correct: Boolean) {
        checked = correct
        ProgressStore.recordAnswer(correct, skillOf(e))
        vm.practiceAnswered(unit, e, correct)
        ladder = ladder.answered(correct, unit.extra)
    }
    fun check() = when (kind) {
        ExerciseKind.CHOICE -> Unit
        ExerciseKind.WRITTEN -> { focusManager.clearFocus(); grade(matches(typed, e.answers)) }
        ExerciseKind.ORDER -> grade(matches(built.joinToString(" ") { e.words[it] }, e.answers))
        ExerciseKind.SPOKEN -> checked = true
    }
    val next = {
        if (ladder.last) finish() else { ladder = ladder.advanced() }
    }
    val nextLabel = stringResource(if (ladder.last && checked != null) Res.string.course_finish else Res.string.course_next)
    val shadowing = e.type == "shadow" && e.audio != null
    CourseScaffold(eyebrow, ladder.index / ladder.queue.size.toFloat(), back, bottom = {
        if (shadowing) {
            val level = vm.level.collectAsState()
            val playing by vm.playing.collectAsState()
            val loading by vm.loadingAudio.collectAsState()
            RecordingDeck(
                state = deckState(attempt, mapOf("normal" to e.audio.orEmpty()), playing, loading),
                level = { level.value },
                onToggle = { vm.toggleRecord(unit.id, e.audio.orEmpty()) },
                onPlay = { slow -> vm.play(unit, NARRATOR, e.audio.orEmpty(), slow) },
                onPlayTake = { vm.playTake() },
                action = { PrimaryButton(nextLabel, onClick = next) },
            )
        } else {
            CourseActions {
                if (checked == null && kind != ExerciseKind.CHOICE) {
                    PrimaryButton(
                        stringResource(if (kind == ExerciseKind.SPOKEN) Res.string.course_said_it else Res.string.course_check),
                        onClick = ::check,
                        enabled = kind == ExerciseKind.SPOKEN || (kind == ExerciseKind.WRITTEN && typed.isNotBlank()) ||
                            (kind == ExerciseKind.ORDER && built.size == e.words.size),
                    )
                } else {
                    PrimaryButton(nextLabel, onClick = next, enabled = checked != null)
                }
            }
        }
    }, report = ReportItem(
        unit.id, "practice", e.id, shownOf(e),
        given = picked?.let(e.options::getOrNull) ?: typed.ifBlank { built.joinToString(" ") { e.words[it] } },
        expected = expectedOf(e),
    )) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(kindLabel(e.type), Modifier.weight(1f))
            if (e.id !in core) GlossoTag(stringResource(Res.string.course_one_more))
        }
        (e.prompt ?: defaultPrompt(e.type))?.let {
            Text(it, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        if (e.audio != null && !shadowing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayButton(onClick = { listen() })
                Text(
                    stringResource(if (e.type == "discriminate" && e.voices > 1) Res.string.course_voices_hint else Res.string.course_listen_again),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (shadowing) {
            Text(e.audio.orEmpty(), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        }
        e.text?.let { text ->
            // A gap fills in as the learner types: the answer is read inside its sentence.
            val gap = GAP.find(text)?.takeIf { e.type == "gap" && typed.isNotBlank() }
            val ink = when (checked) {
                true -> GlossoColors.success
                false -> GlossoColors.danger
                null -> GlossoColors.accentText
            }
            Text(
                if (gap == null) AnnotatedString(text) else buildAnnotatedString {
                    append(text.substring(0, gap.range.first))
                    withStyle(SpanStyle(color = ink, textDecoration = TextDecoration.Underline)) { append(typed.trim()) }
                    append(text.substring(gap.range.last + 1))
                },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        e.native?.let { Text(it, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface) }
        when (kind) {
            ExerciseKind.CHOICE -> Options(e.options, picked, e.answer ?: 0) { picked = it; grade(it == e.answer) }
            ExerciseKind.WRITTEN -> AnswerField(typed, { typed = it }, checked = checked, onSubmit = { if (typed.isNotBlank() && checked == null) check() })
            ExerciseKind.ORDER -> OrderBoard(e.words, e.answers, built, enabled = checked == null, correct = checked) { built = it }
            ExerciseKind.SPOKEN -> if (shadowing) {
                Note(stringResource(Res.string.course_shadow_note))
                TakeResult(vm, unit, e.audio.orEmpty())
            } else {
                Note(stringResource(Res.string.course_speak_note))
                if (checked == true && e.model != null) {
                    Text(
                        stringResource(Res.string.course_for_example, e.model),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(stringResource(Res.string.course_compare_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        checked?.let { ok ->
            if (kind == ExerciseKind.SPOKEN) {
                if (e.why.isNotBlank()) Text(e.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Verdict(ok, e.why, if (kind == ExerciseKind.CHOICE) null else e.answers.firstOrNull())
            }
        }
    }
}

/**
 * Tap words to build the sentence; tap a placed word to take it back. Words are
 * kept by position, so a sentence that uses a word twice still works.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OrderBoard(words: List<String>, answers: List<String>, built: List<Int>, enabled: Boolean, correct: Boolean?, onChange: (List<Int>) -> Unit) {
    val offered = remember(words) { scrambledOrder(words, answers) }
    val edge = when (correct) {
        true -> GlossoColors.success
        false -> GlossoColors.danger
        null -> MaterialTheme.colorScheme.outline
    }
    // Words of a sentence of the course (English, Russian) go left to right in every interface language.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.x16)) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f),
                shape = RoundedCornerShape(Radius.m),
                border = BorderStroke(if (correct == null) 1.dp else 2.dp, edge),
                modifier = Modifier.fillMaxWidth(),
            ) {
                FlowRow(
                    Modifier.fillMaxWidth().padding(Space.x12),
                    horizontalArrangement = Arrangement.spacedBy(Space.x8),
                    verticalArrangement = Arrangement.spacedBy(Space.x8),
                ) {
                    if (built.isEmpty()) {
                        Text(
                            stringResource(Res.string.course_order_hint),
                            // As tall as a word chip, so the tray keeps its height when the first word lands.
                            Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    built.forEach { i -> WordChip(text = words[i], enabled = enabled, placed = true, onClick = { onChange(built - i) }) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.x8), verticalArrangement = Arrangement.spacedBy(Space.x8)) {
                offered.filter { it !in built }.forEach { i ->
                    WordChip(text = words[i], enabled = enabled, onClick = { onChange(built + i) })
                }
            }
        }
    }
}

/**
 * The outcome of the last take of [text]: Glosso's score with how the sentence flowed under it,
 * "could not judge it", or the offer of offline scoring.
 */
@Composable
private fun TakeResult(vm: CourseViewModel, unit: CourseUnit, text: String) {
    val attempt by vm.attempt.collectAsState()
    val result = attempt.result
    when {
        attempt.offlineNoModel -> OnDeviceModelOffer(onDownload = { vm.downloadOnDeviceModel() })
        attempt.notEvaluated -> NotEvaluatedCard(tooLong = attempt.tooLong)
        result != null -> ResultCard(result, note = fluencyText(result))
        // An emulator's microphone is silent: the sentence's own recording stands in for the learner.
        LocalAppConfig.current.debugUi && !attempt.scoring ->
            QuietTextButton(text = "Test: the recording as my take", onClick = { vm.debugNativeTake(unit, text) })
    }
}

/** Hear the contrast in several voices first, then say it and get Glosso's score. */
@Composable
private fun SoundStep(vm: CourseViewModel, unit: CourseUnit, eyebrow: String, back: () -> Unit, finish: () -> Unit) {
    var index by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf<Int?>(null) }
    var voice by remember { mutableIntStateOf(0) }
    val listen = unit.sound.listen
    val saying = index >= listen.size
    fun hear(text: String) {
        vm.play(unit, "variety${voice % 4 + 1}", text)
        voice++
    }
    LaunchedEffect(index) { if (!saying) hear(listen[index].audio) }
    var chosen by remember { mutableStateOf(unit.sound.say.firstOrNull()) }
    LaunchedEffect(chosen) { vm.clearTake() }
    val attempt by vm.attempt.collectAsState()
    CourseScaffold(eyebrow, index / (listen.size + 1f), back, bottom = {
        val say = chosen
        if (saying && say != null) {
            val level = vm.level.collectAsState()
            val playing by vm.playing.collectAsState()
            val loading by vm.loadingAudio.collectAsState()
            RecordingDeck(
                state = deckState(attempt, mapOf("normal" to say), playing, loading),
                level = { level.value },
                onToggle = { vm.toggleRecord(unit.id, say) },
                onPlay = { slow -> vm.play(unit, "variety${voice % 4 + 1}", say, slow) },
                onPlayTake = { vm.playTake() },
                action = { PrimaryButton(stringResource(Res.string.course_finish), onClick = finish) },
            )
        } else {
            CourseActions {
                PrimaryButton(
                    stringResource(if (saying) Res.string.course_finish else Res.string.course_next),
                    onClick = { if (saying) finish() else { index++; picked = null } },
                    enabled = saying || picked != null,
                )
            }
        }
    }, report = listen.getOrNull(index)?.let { item ->
        val options = item.options.ifEmpty { listOf("1", "2", "3") }
        val answer = if (item.options.isEmpty()) item.syllables - 1 else item.answer
        ReportItem(unit.id, "sound", "listen ${index + 1}", "(audio) ${item.audio}", picked?.let(options::getOrNull), options.getOrNull(answer))
    }) {
        Text(unit.sound.focus, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        if (index == 0 || saying) Note(unit.sound.explain)
        if (!saying) {
            val item = listen[index]
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayButton(onClick = { hear(item.audio) })
                Text(
                    item.prompt ?: stringResource(Res.string.course_syllables_prompt),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (item.options.isNotEmpty()) {
                Options(item.options, picked, item.answer) { picked = it }
                picked?.let { Verdict(it == item.answer, item.why ?: stringResource(Res.string.course_heard, item.audio)) }
            } else {
                Options(listOf("1", "2", "3"), picked, item.syllables - 1) { picked = it }
                picked?.let { Verdict(it == item.syllables - 1, stringResource(Res.string.course_syllables_answer, item.audio, item.syllables)) }
            }
        } else {
            Text(stringResource(Res.string.course_say_now), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            unit.sound.say.forEach { text ->
                val selected = chosen == text
                Surface(
                    onClick = { chosen = text; hear(text) },
                    color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(Radius.m),
                    border = if (selected) BorderStroke(1.5.dp, GlossoColors.accentText) else cardBorder(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) {
                    Box(Modifier.padding(horizontal = Space.x16, vertical = Space.x12), contentAlignment = Alignment.CenterStart) {
                        Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
            chosen?.let { TakeResult(vm, unit, it) }
        }
    }
}

/** A guided dialogue where the learner plays themselves: the bridge to the conversation. */
@Composable
private fun RehearsalStep(vm: CourseViewModel, unit: CourseUnit, names: Map<String, String>, eyebrow: String, back: () -> Unit, finish: () -> Unit) {
    val lines = unit.rehearsal.lines
    if (lines.isEmpty()) {
        LaunchedEffect(Unit) { finish() }
        return
    }
    var index by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    val line = lines[index]
    LaunchedEffect(index) { if (line.speaker != "you") vm.play(unit, line.speaker, line.en.orEmpty()) }
    val last = index == lines.lastIndex
    CourseScaffold(eyebrow, index / lines.size.toFloat(), back, bottom = {
        CourseActions {
            PrimaryButton(
                stringResource(if (last) Res.string.course_finish else Res.string.course_next),
                onClick = { if (last) finish() else { index++; revealed = false } },
            )
        }
    }, follow = index) {
        Note(unit.rehearsal.intro)
        lines.take(index + 1).forEachIndexed { i, l ->
            if (l.speaker == "you") {
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(Radius.l),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(Space.x16), verticalArrangement = Arrangement.spacedBy(Space.x8)) {
                        Eyebrow(stringResource(Res.string.course_you))
                        Text(l.cue.orEmpty(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                        if (i < index || revealed) {
                            l.model?.let {
                                Text(stringResource(Res.string.course_for_example, it), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                            }
                        } else {
                            QuietTextButton(stringResource(Res.string.course_show_example), onClick = { revealed = true })
                        }
                    }
                }
            } else {
                SpokenLine(nameOf(names, l.speaker), l.en.orEmpty(), null, showText = true, showNative = false, highlight = null) {
                    vm.play(unit, l.speaker, l.en.orEmpty())
                }
            }
        }
        if (index == lines.lastIndex) {
            Text(stringResource(Res.string.course_compare_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The unit's speaking task: a conversation with the tutor when the server has one for this
 * learner today ([TutorChatStep]), and otherwise the recorded mission, as before the tutor existed.
 */
@Composable
private fun TaskStep(vm: CourseViewModel, unit: CourseUnit, outline: UnitOutline, eyebrow: String, back: () -> Unit, finish: () -> Unit) {
    val ui by vm.tutor.ui.collectAsState()
    var options by rememberSaveable { mutableStateOf(false) }
    // Coming back from the options asks again: a key added or a pass bought changes who answers.
    LaunchedEffect(options) { if (!options) vm.openTutor(unit.id) }
    if (options) {
        PlatformBackHandler { options = false }
        TutorSettingsScreen(onBack = { options = false })
        return
    }
    when (ui.stage) {
        TutorStage.CHECKING -> TutorChecking(outline, eyebrow, back)
        TutorStage.CHOICE -> TutorChoice(outline, eyebrow, back, vm.tutor::choose)
        TutorStage.CHAT -> TutorChatStep(vm.tutor, ui, outline, eyebrow, back, finish) { options = true }
        TutorStage.RECORDED -> RecordedMission(vm, unit, outline, eyebrow, back, finish, ui) { options = true }
    }
}

/**
 * The mission without a tutor: the learner says their own lines of the conversation
 * ([missionLines]) and Glosso scores each take. [ui] says why the tutor is not here, if it could be.
 */
@Composable
private fun RecordedMission(
    vm: CourseViewModel,
    unit: CourseUnit,
    outline: UnitOutline,
    eyebrow: String,
    back: () -> Unit,
    finish: () -> Unit,
    ui: TutorUi,
    options: () -> Unit,
) {
    val lines = remember(unit.id) { missionLines(unit) }
    var index by remember { mutableIntStateOf(0) }
    val say = lines.getOrNull(index)
    val last = index >= lines.lastIndex
    LaunchedEffect(index) { vm.clearTake() }
    val attempt by vm.attempt.collectAsState()
    CourseScaffold(eyebrow, if (lines.isEmpty()) null else index / lines.size.toFloat(), back, bottom = {
        if (say != null) {
            val level = vm.level.collectAsState()
            val playing by vm.playing.collectAsState()
            val loading by vm.loadingAudio.collectAsState()
            RecordingDeck(
                state = deckState(attempt, mapOf("normal" to say), playing, loading),
                level = { level.value },
                onToggle = { vm.toggleRecord(unit.id, say) },
                onPlay = { slow -> vm.play(unit, NARRATOR, say, slow) },
                onPlayTake = { vm.playTake() },
                action = {
                    PrimaryButton(
                        stringResource(if (last) Res.string.course_finish else Res.string.course_next),
                        onClick = { if (last) finish() else index++ },
                    )
                },
            )
        } else {
            CourseActions { PrimaryButton(stringResource(Res.string.course_continue), onClick = finish) }
        }
    }) {
        LessonHeroSurface(kicker = stringResource(Res.string.course_task_kicker)) {
            Text(outline.task, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        if (index == 0) {
            val rest = ui.rest
            when {
                rest == null -> Note(stringResource(Res.string.course_task_soon))
                isRest(rest) -> TutorRest(rest, ui.allowance, options)
                else -> {
                    Note(stringResource(problemText(rest)))
                    if (TutorSession.passing(rest)) {
                        QuietTextButton(stringResource(Res.string.retry), onClick = { vm.tutor.retry() }, modifier = Modifier.fillMaxWidth())
                    }
                    QuietTextButton(stringResource(Res.string.tutor_options), onClick = options)
                }
            }
        }
        if (say != null) {
            Text(
                stringResource(Res.string.course_task_say, index + 1, lines.size),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // A sentence of the course (English, Russian) reads left to right in every interface language.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(say, Modifier.fillMaxWidth(), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
            }
            TakeResult(vm, unit, say)
        } else if (outline.canDo.isNotEmpty()) {
            CourseSection(stringResource(Res.string.course_task_goals)) {
                outline.canDo.forEach { goal ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.x12)) {
                        Tick()
                        Text(goal, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

/** Quick answers on known material: fluency is speed with what you already know. */
@Composable
private fun FluencyStep(vm: CourseViewModel, unit: CourseUnit, eyebrow: String, back: () -> Unit, finish: () -> Unit) {
    val items = unit.fluency.items
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { finish() }
        return
    }
    val seconds = unit.fluency.seconds.coerceAtLeast(1)
    var index by remember { mutableIntStateOf(-1) }
    var left by remember { mutableIntStateOf(seconds) }
    var round by remember { mutableIntStateOf(0) }
    LaunchedEffect(index, round) {
        if (index < 0) return@LaunchedEffect
        left = seconds
        vm.play(unit, NARRATOR, items[index].audio)
        while (left > 0) {
            delay(1000)
            left--
        }
    }
    CourseScaffold(eyebrow, (index + 1) / (items.size + 1f), back, bottom = {
        CourseActions {
            if (index < 0) {
                PrimaryButton(stringResource(Res.string.course_start), onClick = { index = 0 })
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.x8)) {
                    SecondaryButton(onClick = { round++ }, modifier = Modifier.weight(1f)) {
                        Text(stringResource(Res.string.course_repeat), style = MaterialTheme.typography.labelLarge)
                    }
                    Box(Modifier.weight(1f)) {
                        if (index == items.lastIndex && left == 0) {
                            PrimaryButton(stringResource(Res.string.course_finish), onClick = finish)
                        } else {
                            PrimaryButton(stringResource(Res.string.course_next), onClick = { index++ }, enabled = left == 0)
                        }
                    }
                }
            }
        }
    }) {
        Note(unit.fluency.intro)
        if (index >= 0) {
            if (left > 0) {
                val sweep by animateFloatAsState(
                    left / seconds.toFloat(),
                    tween(if (left == seconds) 0 else 1000, easing = LinearEasing),
                    label = "fluencyClock",
                )
                val track = MaterialTheme.colorScheme.surfaceVariant
                val tone = MaterialTheme.colorScheme.primary
                Box(Modifier.fillMaxWidth().padding(top = Space.x24), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(168.dp)) {
                        val stroke = Stroke(10.dp.toPx(), cap = StrokeCap.Round)
                        drawArc(track, 0f, 360f, false, style = stroke)
                        drawArc(tone, -90f, 360f * sweep, false, style = stroke)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("$left", style = MaterialTheme.typography.displayMedium, color = GlossoColors.accentText)
                        Text(
                            stringResource(Res.string.course_count, index + 1, items.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                // After the countdown, what was said, so a learner who missed it can check.
                Column(Modifier.fillMaxWidth().padding(top = Space.x24), verticalArrangement = Arrangement.spacedBy(Space.x8)) {
                    Eyebrow(stringResource(Res.string.course_fluency_heard, index + 1, items.size))
                    Text(items[index].audio, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        stringResource(Res.string.course_fluency_check),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** A graded reading of the unit, every line with its audio. */
@Composable
internal fun ReadingScreen(vm: CourseViewModel, course: CourseOutline, state: UnitState, unit: CourseUnit, id: String) {
    val reading = unit.library.firstOrNull { it.id == id }
    if (reading == null) {
        LaunchedEffect(id) { vm.back() }
        return
    }
    val names = course.story.characters.associate { it.id to it.name.substringBefore(' ') }
    var showNative by remember { mutableStateOf(false) }
    val piece by vm.pieceState.collectAsState()
    LaunchedEffect(reading.id) {
        vm.loadPiece(unit, reading.lines)
        // A reading has no slow recording and no slow control: never inherit the episode's slow mode, which would stretch it.
        vm.setPieceSlow(false)
    }
    CourseScaffold(stringResource(Res.string.course_readings), null, { vm.back() }, bottom = {
        CourseActions { PrimaryButton(stringResource(Res.string.course_back_to_unit), onClick = { vm.back() }) }
    }) {
        Text(reading.title, style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onSurface)
        SecondaryButton(onClick = { vm.togglePiece() }, modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(
                    when (piece.status) {
                        PieceStatus.PLAYING, PieceStatus.LOADING -> Res.string.course_pause
                        PieceStatus.PAUSED -> Res.string.course_resume
                        PieceStatus.IDLE -> Res.string.course_play_all
                    },
                ),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        if (reading.lines.any { !it.native.isNullOrBlank() }) {
            Toggle(stringResource(Res.string.course_toggle_translation), showNative) { showNative = it }
        }
        Column(verticalArrangement = Arrangement.spacedBy(Space.x4)) {
            reading.lines.forEachIndexed { i, line ->
                SpokenLine(
                    speaker = nameOf(names, line.speaker),
                    english = line.en.orEmpty(),
                    native = line.native,
                    showText = true,
                    showNative = showNative,
                    highlight = null,
                    current = piece.isActive && piece.currentParagraph == i,
                ) { vm.play(unit, line.speaker, line.en.orEmpty()) }
            }
        }
        if (reading.glossed.isNotEmpty()) {
            CourseSection(stringResource(Res.string.course_new_words)) {
                reading.glossed.forEach { (word, meaning) ->
                    Text(stringResource(Res.string.label_pair, word, meaning), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
