package com.glosso.app.course

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.glosso.app.CourseSwitcher
import com.glosso.app.ErrorState
import com.glosso.app.GlossoTag
import com.glosso.app.LabelledSteps
import com.glosso.app.LessonHeroSurface
import com.glosso.app.LessonHeroTitle
import com.glosso.app.LoadingState
import com.glosso.app.PathNode
import com.glosso.app.PathRow
import com.glosso.app.PrimaryButton
import com.glosso.app.QuietTextButton
import com.glosso.app.ProgressLine
import com.glosso.app.ProgressStore
import com.glosso.app.SectionLabel
import com.glosso.app.StreakChip
import com.glosso.app.TopHeader
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Sizes
import com.glosso.app.designsystem.Space
import com.glosso.app.rememberCollapse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import com.glosso.app.cardBorder
import com.glosso.app.resources.*
import com.glosso.app.tutor.TutorStore
import com.glosso.app.shownDailyStreak
import org.jetbrains.compose.resources.stringResource

/** One of the course's two reference books on the map: the vocabulary, the grammar. */
@Composable
private fun ShortcutCard(title: String, icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(Radius.l), border = cardBorder(), modifier = modifier) {
        Row(
            Modifier.heightIn(min = Sizes.touch).clickable(role = Role.Button, onClick = onClick).padding(Space.x16),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.x12),
        ) {
            Icon(icon, contentDescription = null, tint = GlossoColors.accentText)
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The Lessons tab with the course: the map, or the unit, step or reading the learner opened. */
@Composable
fun CourseTab(vm: CourseViewModel) {
    val state by vm.state.collectAsState()
    val done by vm.done.collectAsState()
    val start by CourseProgress.start.collectAsState()
    val startUnit by CourseProgress.startUnit.collectAsState()
    val outline = state.outline
    val route = state.route
    if (route == CourseRoute.LevelTest) {
        LevelTestScreen(vm, onBack = { vm.back() }, onPlaced = { level ->
            CourseProgress.place(level)
            CourseProgress.dismissNews()
            vm.open(CourseRoute.Map)
        })
        return
    }
    when (route) {
        CourseRoute.Review -> return ReviewScreen(vm, onBack = { vm.back() })
        CourseRoute.Vocabulary -> return VocabularyScreen(vm, onBack = { vm.back() })
        CourseRoute.Notice -> return NoticeScreen(onBack = { vm.back() })
        CourseRoute.Grammar -> {
            val states = outline?.let { o -> unitStates(o.units, { u, s -> stepKey(u, s) in done }, start, startUnit) }.orEmpty()
            return GrammarScreen(vm, level = (nextStep(states)?.first ?: states.lastOrNull { it.open })?.unit?.level, onBack = { vm.back() })
        }
        is CourseRoute.Exam -> if (outline != null) {
            val after = outline.units.dropWhile { it.level != route.level }.firstOrNull { it.level != route.level }
            return ExamScreen(vm, state, outline, route.level, after)
        }
        else -> Unit
    }
    val unitId = when (route) {
        is CourseRoute.JumpTest -> route.id
        is CourseRoute.UnitDone -> route.id
        is CourseRoute.Unit -> route.id
        is CourseRoute.Step -> route.id
        is CourseRoute.Reading -> route.id
        is CourseRoute.Rule -> route.id
        CourseRoute.Grammar,
        CourseRoute.Map, CourseRoute.LevelTest, CourseRoute.Review, CourseRoute.Vocabulary, CourseRoute.Notice, is CourseRoute.Exam -> null
    }
    val unitOutline = outline?.units?.firstOrNull { it.id == unitId }
    if (outline == null || unitOutline == null) {
        CourseMap(vm, state, done)
        return
    }
    val unit = state.units[unitOutline.id]
    val states = unitStates(outline.units, { u, s -> stepKey(u, s) in done }, start, startUnit)
    val unitState = states.first { it.unit.id == unitOutline.id }
    when {
        route is CourseRoute.UnitDone -> UnitDoneScreen(vm, unitState, states.getOrNull(states.indexOf(unitState) + 1), route.notice)
        route is CourseRoute.Rule -> RuleScreen(vm, state, unitState, unit)
        route is CourseRoute.JumpTest -> JumpTestScreen(vm, unitState, onBack = { vm.back() }) { vm.open(CourseRoute.Unit(it)) }
        unit != null && route is CourseRoute.Step -> StepScreen(vm, outline, unitState, unit, route.step)
        unit != null && route is CourseRoute.Reading -> ReadingScreen(vm, outline, unitState, unit, route.reading)
        else -> UnitScreen(vm, state, unitState, unit, done)
    }
}

/** Today's course card: the next step of the unit in progress, one tap away. */
@Composable
fun CourseTodayCard(vm: CourseViewModel, onOpen: (CourseRoute) -> Unit) {
    val state by vm.state.collectAsState()
    val done by vm.done.collectAsState()
    val start by CourseProgress.start.collectAsState()
    val startUnit by CourseProgress.startUnit.collectAsState()
    val outline = state.outline
    when {
        outline == null && state.error != null -> ErrorState(onRetry = { vm.load() }, detail = state.error)
        outline == null -> LessonHeroSurface(kicker = stringResource(Res.string.course_today_kicker)) {
            LoadingState(label = stringResource(Res.string.course_loading))
        }
        else -> Column {
            CourseHero(outline, done, start, startUnit, onOpen)
            ReviewCard(vm, Modifier.padding(top = Space.x16)) { onOpen(CourseRoute.Review) }
        }
    }
}

@Composable
private fun CourseHero(outline: CourseOutline, done: Set<String>, start: String?, startUnit: String?, onOpen: (CourseRoute) -> Unit) {
    val isDone = { u: String, s: String -> stepKey(u, s) in done }
    val states = unitStates(outline.units, isDone, start, startUnit)
    val next = nextStep(states)
    LessonHeroSurface(
        kicker = stringResource(Res.string.course_today_kicker),
        tags = next?.let { (state, _) -> { GlossoTag(stringResource(Res.string.course_level_unit, state.unit.level, state.number)) } },
    ) {
        if (next == null) {
            Text(
                stringResource(courseText(outline.language, Res.string.course_all_done, Res.string.course_all_done_ru)),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            return@LessonHeroSurface
        }
        val (state, step) = next
        LessonHeroTitle(state.unit.title, state.unit.canDo.firstOrNull())
        Spacer(Modifier.height(Space.x20))
        LabelledSteps(
            current = CORE_STEPS.indexOf(step),
            total = CORE_STEPS.size,
            caption = stringResource(Res.string.lessons_step_progress, CORE_STEPS.indexOf(step) + 1, CORE_STEPS.size, stepName(step)),
        )
        Spacer(Modifier.height(Space.x24))
        PrimaryButton(
            text = stringResource(if (state.done == 0) Res.string.today_start else Res.string.today_continue),
            onClick = { onOpen(CourseRoute.Step(state.unit.id, step)) },
        )
        Spacer(Modifier.height(Space.x4))
        TextButton(
            onClick = { onOpen(CourseRoute.Unit(state.unit.id)) },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        ) {
            Text(stringResource(Res.string.course_today_unit), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(Space.x4))
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(Sizes.iconSmall))
        }
    }
}

/** The level where the course is a small part of the way, and says so. */
private const val LAST_LEVEL = "C1"

/** What each CEFR level lets the learner do, in one line. */
@Composable
internal fun levelLine(level: String): String = when (level) {
    "A1" -> stringResource(Res.string.course_level_a1)
    "A2" -> stringResource(Res.string.course_level_a2)
    "B1" -> stringResource(Res.string.course_level_b1)
    "B2" -> stringResource(Res.string.course_level_b2)
    "C1" -> stringResource(Res.string.course_level_c1)
    else -> level
}

/** The course map: the next step as the hero, the story, then each level folding into its units. */
@Composable
private fun CourseMap(vm: CourseViewModel, state: CourseState, done: Set<String>) {
    val progress by ProgressStore.state.collectAsState()
    val start by CourseProgress.start.collectAsState()
    val startUnit by CourseProgress.startUnit.collectAsState()
    val scroll = rememberScrollState()
    val collapse = rememberCollapse(scroll)
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TopHeader(
            title = stringResource(Res.string.lessons_title),
            collapse = { collapse.value },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StreakChip(days = progress.shownDailyStreak())
                    Spacer(Modifier.width(Space.x12))
                    CourseSwitcher()
                }
            },
        )
        val outline = state.outline
        when {
            outline == null && state.error != null ->
                ErrorState(onRetry = { vm.load() }, modifier = Modifier.weight(1f), detail = state.error)

            outline == null -> LoadingState(Modifier.weight(1f), label = stringResource(Res.string.course_loading))

            else -> Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(scroll)
                    .padding(horizontal = Space.gutter)
                    .padding(bottom = Space.x40),
            ) {
                val isDone = { u: String, s: String -> stepKey(u, s) in done }
                val states = unitStates(outline.units, isDone, start, startUnit)
                val current = nextStep(states)?.first
                Spacer(Modifier.height(Space.x20))
                CourseHero(outline, done, start, startUnit) { vm.open(it) }
                ReviewCard(vm, Modifier.padding(top = Space.x16)) { vm.open(CourseRoute.Review) }
                Row(Modifier.padding(top = Space.x12), horizontalArrangement = Arrangement.spacedBy(Space.x12)) {
                    ShortcutCard(stringResource(Res.string.vocab_title), Icons.Outlined.Translate, Modifier.weight(1f)) { vm.open(CourseRoute.Vocabulary) }
                    ShortcutCard(stringResource(Res.string.grammar_title), Icons.AutoMirrored.Outlined.MenuBook, Modifier.weight(1f)) { vm.open(CourseRoute.Grammar) }
                }
                Spacer(Modifier.height(Space.x4))
                QuietTextButton(
                    text = stringResource(Res.string.course_test_take),
                    onClick = { vm.open(CourseRoute.LevelTest) },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (outline.story.title.isNotBlank()) {
                    Spacer(Modifier.height(Space.x32))
                    SectionLabel(outline.story.title)
                    Spacer(Modifier.height(Space.x8))
                    Text(
                        outline.story.premise,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val here = current ?: states.lastOrNull { it.open }
                // A learner placed higher keeps the levels below folded into one quiet line.
                val (earlier, ahead) = states.groupBy { it.unit.level }.toList()
                    .partition { (level, _) -> outline.levels.indexOf(level) < outline.levels.indexOf(start) }
                var showEarlier by rememberSaveable { mutableStateOf(false) }
                if (earlier.isNotEmpty()) {
                    Spacer(Modifier.height(Space.x16))
                    QuietTextButton(
                        text = if (showEarlier) stringResource(Res.string.course_earlier_hide)
                        else stringResource(Res.string.course_earlier_show, earlier.joinToString(", ") { it.first }),
                        onClick = { showEarlier = !showEarlier },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                (if (showEarlier) earlier + ahead else ahead).forEach { (level, levelStates) ->
                    LevelSection(
                        level, levelStates, done, startOpen = level == here?.unit?.level, current = current,
                        download = { LevelDownload(vm, state.course, state.language, level) },
                        note = if (level == LAST_LEVEL) { { C1Note { vm.open(CourseRoute.Notice) } } } else null,
                        jump = { vm.open(CourseRoute.JumpTest(it.unit.id)) },
                        exam = { ExamRow(outline.language, level) { vm.open(CourseRoute.Exam(level)) } },
                    ) {
                        vm.open(CourseRoute.Unit(it.unit.id))
                    }
                }
            }
        }
    }
}

/** One level: a heading with its progress that unfolds into its units on the course path. */
@Composable
private fun LevelSection(
    level: String,
    states: List<UnitState>,
    done: Set<String>,
    startOpen: Boolean,
    current: UnitState?,
    download: @Composable () -> Unit,
    /** A quiet word under the heading of the open level. */
    note: (@Composable () -> Unit)?,
    jump: (UnitState) -> Unit,
    /** The way into the level's exam, shown once its units are all behind the learner. */
    exam: @Composable () -> Unit,
    open: (UnitState) -> Unit,
) {
    var expanded by rememberSaveable(level) { mutableStateOf(startOpen) }
    val turn by animateFloatAsState(if (expanded) 180f else 0f, label = "levelChevron")
    val passed = states.count { unitPassed(it.unit.id) { u, s -> stepKey(u, s) in done } }
    // Only the first unit still shut says how it opens: the same line on every row is noise.
    val waiting = states.firstOrNull { !it.open }
    Column(Modifier.fillMaxWidth().padding(top = Space.x32)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radius.m))
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(vertical = Space.x8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        level,
                        style = MaterialTheme.typography.titleLarge,
                        color = GlossoColors.accentText,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.width(Space.x12))
                    Text(
                        levelLine(level),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(Space.x8))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProgressLine(passed / states.size.toFloat(), Modifier.weight(1f))
                    Spacer(Modifier.width(Space.x12))
                    Text(
                        stringResource(Res.string.course_count, passed, states.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            download()
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(if (expanded) Res.string.course_hide_units else Res.string.course_show_units),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.rotate(turn),
            )
        }
        // A level not reached yet says how to get in without doing everything before it.
        states.firstOrNull()?.takeIf { !it.open }?.let { first ->
            QuietTextButton(
                text = stringResource(Res.string.course_jump_level, level),
                onClick = { jump(first) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        // Under the heading, not after the units: a finished level stays folded.
        if (states.all { it.finished || it.skipped }) {
            Spacer(Modifier.height(Space.x8))
            exam()
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(top = Space.x8)) {
                if (note != null) {
                    note()
                    Spacer(Modifier.height(Space.x16))
                }
                states.forEachIndexed { i, state ->
                    PathRow(
                        first = i == 0,
                        last = i == states.lastIndex,
                        finished = state.finished,
                        stepFraction = (state.done / state.total.toFloat()).takeIf { state.open && !state.finished && (state.done > 0 || state == current) },
                    ) {
                        UnitRow(state, waiting = state == waiting) { open(state) }
                    }
                }
            }
        }
    }
}

/** The level's exam on the map: its marks once taken, what it is before. */
@Composable
private fun ExamRow(language: String, level: String, onOpen: () -> Unit) {
    val exams by CourseProgress.exams.collectAsState()
    val record = exams[examKey(language, level)]
    LinkCard(
        title = stringResource(Res.string.exam_title, level),
        detail = if (record == null) stringResource(Res.string.exam_map_hint)
        else stringResource(Res.string.exam_latest_best, record.latestRight, record.latest.size, record.bestRight, record.bestTotal),
        onClick = onOpen,
    )
}

@Composable
private fun UnitRow(state: UnitState, waiting: Boolean, onClick: () -> Unit) {
    val meta = when {
        waiting -> stringResource(Res.string.course_unit_locked)
        state.finished -> stringResource(Res.string.course_unit_finished)
        state.open && state.done > 0 && state.next != null ->
            stringResource(Res.string.course_step_of, CORE_STEPS.indexOf(state.next) + 1, state.total)
        else -> null
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.touch)
            .clip(RoundedCornerShape(Radius.m))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = Space.x12, horizontal = Space.x4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(Res.string.course_unit_number, state.number),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Space.x2))
            Text(
                state.unit.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (state.open) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (meta != null) {
                Spacer(Modifier.height(Space.x2))
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (!state.open) {
            Icon(
                Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(Sizes.iconSmall),
            )
        }
    }
}

/** The end of a unit: what the learner can do now, then on to the next one or back for the extras. */
@Composable
private fun UnitDoneScreen(vm: CourseViewModel, unitState: UnitState, next: UnitState?, notice: Boolean) {
    val outline = unitState.unit
    val lastOfLevel = next?.unit?.level != outline.level
    CourseScaffold(
        eyebrow = stringResource(Res.string.course_level_unit, outline.level, unitState.number),
        progress = 1f,
        onBack = { vm.back() },
        bottom = {
            CourseActions {
                if (lastOfLevel) {
                    PrimaryButton(stringResource(Res.string.exam_take, outline.level), onClick = { vm.open(CourseRoute.Exam(outline.level)) })
                    // The exam gates nothing: the next level is one tap away as before.
                    if (next != null) {
                        QuietTextButton(
                            stringResource(Res.string.course_done_next, next.unit.title),
                            onClick = { vm.open(CourseRoute.Unit(next.unit.id)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else if (next != null) {
                    PrimaryButton(
                        stringResource(Res.string.course_done_next, next.unit.title),
                        onClick = { vm.open(CourseRoute.Unit(next.unit.id)) },
                    )
                }
                QuietTextButton(
                    stringResource(Res.string.course_done_extras),
                    onClick = { vm.open(CourseRoute.Unit(outline.id)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    ) {
        Text(
            stringResource(Res.string.course_done_title),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(outline.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (outline.canDo.isNotEmpty()) {
            CourseSection(stringResource(Res.string.course_done_can)) {
                outline.canDo.forEach { goal ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.x12)) {
                        Tick()
                        Text(goal, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
        val words by CourseReview.items.collectAsState()
        if (words.any { it.unit == outline.id && it.kind == WORD }) Note(stringResource(Res.string.review_unit_words))
        if (lastOfLevel) {
            CourseSection(stringResource(Res.string.exam_title, outline.level)) {
                Text(
                    stringResource(Res.string.exam_offer, outline.level),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        when {
            // The first C1 unit says what the course is at this level; the general notice is a tap away.
            outline.level == LAST_LEVEL && unitState.number == 1 ->
                CourseSection(stringResource(Res.string.learn_title)) { C1Note { vm.open(CourseRoute.Notice) } }
            notice -> CourseSection(stringResource(Res.string.learn_title)) { LearnNotice() }
        }
    }
}

/** A unit: what the learner will be able to do, its steps in order and its readings. */
@Composable
private fun UnitScreen(vm: CourseViewModel, state: CourseState, unitState: UnitState, unit: CourseUnit?, done: Set<String>) {
    val outline = unitState.unit
    val next = unitState.next
    CourseScaffold(
        eyebrow = stringResource(Res.string.course_level_unit, outline.level, unitState.number),
        progress = unitState.done / unitState.total.toFloat(),
        onBack = { vm.back() },
        bottom = {
            if (unit != null && unitState.open) {
                CourseActions {
                    PrimaryButton(
                        text = if (next == null) stringResource(Res.string.course_replay)
                        else stringResource(Res.string.course_next_step, stepName(next)),
                        onClick = { vm.open(CourseRoute.Step(outline.id, next ?: "episode")) },
                    )
                }
            } else if (!unitState.open) {
                CourseActions {
                    PrimaryButton(stringResource(Res.string.course_jump_offer), onClick = { vm.open(CourseRoute.JumpTest(outline.id)) })
                }
            }
        },
    ) {
        Text(outline.title, style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onSurface)
        if (!unitState.open) Note(stringResource(Res.string.course_jump_locked))
        if (outline.canDo.isNotEmpty()) {
            CourseSection(stringResource(Res.string.course_goals)) {
                outline.canDo.forEach { goal ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.x12)) {
                        Tick()
                        Text(goal, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
        when {
            unit == null && state.unitError != null ->
                ErrorState(onRetry = { vm.loadUnit(outline.id) }, detail = state.unitError)

            unit == null -> LoadingState(Modifier.padding(vertical = Space.x32))

            else -> {
                CourseSection(stringResource(Res.string.course_steps), stringResource(Res.string.course_count, unitState.done, unitState.total)) {
                    StepList(CORE_STEPS, outline.id, done, next, unitState.open) { vm.open(CourseRoute.Step(outline.id, it)) }
                }
                CourseSection(stringResource(Res.string.course_extras)) {
                    StepList(EXTRA_STEPS, outline.id, done, null, unitState.open) { vm.open(CourseRoute.Step(outline.id, it)) }
                }
                if (unit.library.isNotEmpty()) {
                    CourseSection(stringResource(Res.string.course_readings)) {
                        Text(
                            stringResource(Res.string.course_readings_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column {
                            unit.library.forEach { reading ->
                                ReadingRow(reading.title) { vm.open(CourseRoute.Reading(outline.id, reading.id)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepList(steps: List<String>, unit: String, done: Set<String>, next: String?, enabled: Boolean, onOpen: (String) -> Unit) {
    Column {
        steps.forEachIndexed { i, step ->
            PathRow(
                first = i == 0,
                last = i == steps.lastIndex,
                finished = stepKey(unit, step) in done,
                stepFraction = 0f.takeIf { step == next },
            ) {
                StepRow(step, enabled = enabled) { onOpen(step) }
            }
        }
    }
}

@Composable
private fun StepRow(step: String, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.touch)
            .clip(RoundedCornerShape(Radius.m))
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = Space.x12, horizontal = Space.x4),
    ) {
        Text(stepName(step), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        // The mission is a conversation where the tutor answers; elsewhere it is still the recorded one.
        val tutorOn = step == "task" && TutorStore.settings.collectAsState().value.on
        (if (tutorOn) Res.string.course_help_task_tutor else STEP_HELP[step])?.let {
            Spacer(Modifier.height(Space.x2))
            Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReadingRow(title: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.touch)
            .clip(RoundedCornerShape(Radius.m))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = Space.x12, horizontal = Space.x4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Box(Modifier.size(Sizes.touch), contentAlignment = Alignment.Center) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(Sizes.iconSmall),
            )
        }
    }
}
