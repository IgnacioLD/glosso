package com.glosso.app.course

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import com.glosso.app.ErrorState
import com.glosso.app.LoadingState
import com.glosso.app.PrimaryButton
import com.glosso.app.QuietTextButton
import com.glosso.app.cardBorder
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Sizes
import com.glosso.app.designsystem.Space
import com.glosso.app.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * The exam of [level] ([LevelExam]): what it is and the marks on record, then the paper with
 * no verdict in between, then its result. [next] is the first unit of the level after it.
 */
@Composable
internal fun ExamScreen(vm: CourseViewModel, course: CourseState, outline: CourseOutline, level: String, next: UnitOutline?) {
    val state by vm.exam.collectAsState()
    val exams by CourseProgress.exams.collectAsState()
    val record = exams[examKey(outline.language, level)]
    val eyebrow = stringResource(Res.string.exam_title, level)
    val back = { vm.back() }
    val item = state.exam?.current
    val shown = state.shown
    when {
        state.level != level || state.loading -> CourseScaffold(eyebrow, null, back, bottom = {}) {
            LoadingState(Modifier.padding(vertical = Space.x32), label = stringResource(Res.string.course_loading))
        }

        state.error != null -> CourseScaffold(eyebrow, null, back, bottom = {}) {
            ErrorState(onRetry = { vm.prepareExam(level) }, detail = state.error)
        }

        item != null -> key(state.exam?.answers?.size) {
            TestQuestion(item, state.exam?.answers?.size ?: 0, state.exam?.items?.size ?: 1, eyebrow, back, play = { vm.playTestItem(item) }, test = "exam") {
                vm.answerExam(item, it)
            }
        }

        shown != null -> ExamResultScreen(vm, course, outline, level, shown, record, next, eyebrow)

        else -> CourseScaffold(eyebrow, null, back, bottom = {
            CourseActions {
                PrimaryButton(stringResource(if (record == null) Res.string.exam_start else Res.string.exam_again), onClick = { vm.startExam() })
                if (record != null) {
                    QuietTextButton(stringResource(Res.string.exam_see_latest), onClick = { vm.showLatestExam() }, modifier = Modifier.fillMaxWidth())
                }
            }
        }) {
            Text(eyebrow, style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(levelLine(level), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                stringResource(Res.string.exam_intro_body, state.questions, examMinutes(state.questions)),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (record != null) {
                CourseSection(stringResource(Res.string.exam_results)) {
                    Text(
                        stringResource(Res.string.exam_latest_best, record.latestRight, record.latest.size, record.bestRight, record.bestTotal),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExamResultScreen(
    vm: CourseViewModel,
    course: CourseState,
    outline: CourseOutline,
    level: String,
    answers: List<ExamAnswer>,
    record: ExamRecord?,
    next: UnitOutline?,
    eyebrow: String,
) {
    val results = examResult(answers, outline.units.filter { it.level == level }, course.units)
    val (held, weak) = results.partition { it.held }
    val right = answers.count { it.correct }
    CourseScaffold(eyebrow, 1f, { vm.back() }, bottom = {
        CourseActions {
            if (next != null) {
                PrimaryButton(stringResource(Res.string.exam_continue, next.level), onClick = { vm.open(CourseRoute.Unit(next.id)) })
            } else {
                PrimaryButton(stringResource(Res.string.exam_back_course), onClick = { vm.back() })
            }
            QuietTextButton(stringResource(Res.string.exam_again), onClick = { vm.startExam() }, modifier = Modifier.fillMaxWidth())
        }
    }) {
        Text(
            stringResource(Res.string.exam_done_title, level),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Text(levelLine(level), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Column(verticalArrangement = Arrangement.spacedBy(Space.x4)) {
            Text(
                stringResource(Res.string.exam_score, right, answers.size),
                style = MaterialTheme.typography.titleMedium,
                color = GlossoColors.accentText,
            )
            // The best mark only when it is another paper's.
            if (record != null && record.bestRight * answers.size != right * record.bestTotal) {
                Text(
                    stringResource(Res.string.exam_best, record.bestRight, record.bestTotal),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            stringResource(
                if (weak.isEmpty()) courseText(currentCourse(), Res.string.exam_all_held, Res.string.exam_all_held_ru) else Res.string.exam_some_missed,
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (weak.isNotEmpty()) {
            CourseSection(stringResource(Res.string.exam_go_over)) {
                weak.forEach { result -> ExamUnitCard(result) { vm.open(CourseRoute.Unit(result.unit.id)) } }
            }
        }
        if (held.isNotEmpty()) {
            CourseSection(stringResource(Res.string.exam_held)) {
                held.forEach { result ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.x12)) {
                        Tick()
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.x2)) {
                            Text(result.unit.title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                            if (result.unit.grammar.isNotEmpty()) {
                                Text(
                                    result.unit.grammar.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A unit to go over: how it went, each point missed with its right answer and the reason, and the way to the unit. */
@Composable
private fun ExamUnitCard(result: ExamUnitResult, onOpen: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.l),
        border = cardBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.clickable(role = Role.Button, onClick = onOpen).padding(Space.x16),
            verticalArrangement = Arrangement.spacedBy(Space.x12),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.x2)) {
                Text(
                    stringResource(Res.string.exam_unit_score, result.number, result.right, result.asked),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(result.unit.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            }
            result.missed.forEach { exercise ->
                Column(verticalArrangement = Arrangement.spacedBy(Space.x2)) {
                    // A sentence of the course (English, Russian) reads left to right in every interface language.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(solved(exercise), Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    }
                    if (exercise.why.isNotBlank()) {
                        Text(exercise.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.x4)) {
                Text(stringResource(Res.string.exam_open_unit), style = MaterialTheme.typography.labelLarge, color = GlossoColors.accentText)
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = GlossoColors.accentText, modifier = Modifier.size(Sizes.iconSmall))
            }
        }
    }
}
