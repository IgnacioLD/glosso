package com.glosso.app.course

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.glosso.app.ErrorState
import com.glosso.app.LoadingState
import com.glosso.app.PrimaryButton
import com.glosso.app.QuietTextButton
import com.glosso.app.designsystem.Space
import com.glosso.app.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * The level test ([LevelTest]): one item at a time and no verdict in between, so
 * it stays short; "I don't know" counts as a wrong answer. It ends on the level it
 * places the learner at, and [onPlaced] starts the course there.
 */
@Composable
fun LevelTestScreen(vm: CourseViewModel, onBack: () -> Unit, onPlaced: (level: String) -> Unit) {
    var started by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!started) {
            started = true
            vm.startLevelTest()
        }
    }
    val state by vm.levelTest.collectAsState()
    val test = state.test
    val eyebrow = stringResource(Res.string.course_test_eyebrow)
    val item = test?.current
    when {
        state.error != null -> CourseScaffold(eyebrow, null, onBack, bottom = {}) {
            ErrorState(onRetry = { vm.startLevelTest() }, detail = state.error)
        }

        test == null -> CourseScaffold(eyebrow, null, onBack, bottom = {}) {
            LoadingState(Modifier.padding(vertical = Space.x32), label = stringResource(Res.string.course_loading))
        }

        item == null -> {
            val level = test.result
            CourseScaffold(eyebrow, 1f, onBack, bottom = {
                CourseActions { PrimaryButton(stringResource(Res.string.course_test_start, level), onClick = { onPlaced(level) }) }
            }) {
                Text(
                    stringResource(Res.string.course_test_result_title, level),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(levelLine(level), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                val below = if (level == COURSE_LEVELS.first()) "" else " " + stringResource(Res.string.course_test_result_below)
                Text(
                    stringResource(Res.string.course_test_result_body, level) + below,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        else -> key(test.answers.size) {
            TestQuestion(item, test.answers.size, LEVEL_TEST_QUESTIONS, eyebrow, onBack, play = { vm.playTestItem(item) }, test = "level test") {
                vm.answerLevelTest(item, it)
            }
        }
    }
}

/**
 * The jump test ([JumpTest]) towards the shut unit of [target]: the same questions as
 * the level test, drawn from the units it would skip. Passing opens the unit.
 */
@Composable
internal fun JumpTestScreen(vm: CourseViewModel, target: UnitState, onBack: () -> Unit, onOpen: (unit: String) -> Unit) {
    val state by vm.jumpTest.collectAsState()
    val test = state.test?.takeIf { it.target == target.unit.id }
    val eyebrow = stringResource(Res.string.course_jump_eyebrow)
    val item = test?.current
    when {
        state.error != null -> CourseScaffold(eyebrow, null, onBack, bottom = {}) {
            ErrorState(onRetry = { vm.startJumpTest(target.unit.id) }, detail = state.error)
        }

        test == null -> CourseScaffold(eyebrow, null, onBack, bottom = {}) {
            LoadingState(Modifier.padding(vertical = Space.x32), label = stringResource(Res.string.course_loading))
        }

        item == null -> {
            val reached = test.reached
            val stopped = test.stoppedAt.orEmpty()
            CourseScaffold(eyebrow, 1f, onBack, bottom = {
                CourseActions {
                    if (reached != null) {
                        PrimaryButton(stringResource(Res.string.course_jump_open), onClick = { onOpen(reached) })
                    } else {
                        PrimaryButton(stringResource(Res.string.course_jump_retry), onClick = { vm.startJumpTest(target.unit.id) })
                        QuietTextButton(stringResource(Res.string.course_jump_back), onClick = onBack, modifier = Modifier.fillMaxWidth())
                    }
                }
            }) {
                Text(
                    when {
                        test.passed -> stringResource(Res.string.course_jump_pass_title)
                        reached != null -> stringResource(Res.string.course_jump_part_title, stopped)
                        else -> stringResource(Res.string.course_jump_fail_title)
                    },
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    when {
                        test.passed -> stringResource(Res.string.course_jump_pass_body, test.percent)
                        reached != null -> stringResource(Res.string.course_jump_part_body, stopped, test.percent, JUMP_PASS_PERCENT)
                        else -> stringResource(Res.string.course_jump_fail_body, test.percent, JUMP_PASS_PERCENT)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        else -> key(test.answers.size) {
            TestQuestion(item, test.answers.size, test.total, eyebrow, onBack, play = { vm.playTestItem(item) }, test = "jump test") {
                vm.answerJumpTest(item, it)
            }
        }
    }
}

/** One question of a test: answered once, with no verdict, and "I don't know" as a way on. */
@Composable
internal fun TestQuestion(
    item: TestItem,
    asked: Int,
    total: Int,
    eyebrow: String,
    onBack: () -> Unit,
    play: () -> Unit,
    /** Which test asks, as a mistake report names it. */
    test: String,
    onAnswer: (correct: Boolean) -> Unit,
) {
    val e = item.exercise
    val kind = kindOf(e)
    var typed by remember { mutableStateOf("") }
    var built by remember { mutableStateOf(listOf<Int>()) }
    LaunchedEffect(Unit) { if (e.audio != null) play() }
    // Read when called, not when composed: the keyboard's Enter submits in the same event that types it.
    fun answerNow(): String? = when (kind) {
        ExerciseKind.WRITTEN -> typed.takeIf { it.isNotBlank() }
        ExerciseKind.ORDER -> built.takeIf { it.size == e.words.size }?.joinToString(" ") { e.words[it] }
        else -> null
    }
    val answer = answerNow()
    val submit = { answerNow()?.let { onAnswer(matchesLoosely(it, e.answers)) } }
    CourseScaffold(eyebrow, asked / total.toFloat(), onBack, bottom = {
        CourseActions {
            if (kind != ExerciseKind.CHOICE) {
                PrimaryButton(stringResource(Res.string.course_next), onClick = { submit() }, enabled = answer != null)
            }
            QuietTextButton(
                stringResource(Res.string.course_test_dont_know),
                onClick = { onAnswer(false) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }, report = ReportItem(item.unitId, test, e.id, shownOf(e), answer, expectedOf(e))) {
        Text(
            stringResource(Res.string.course_test_progress, asked + 1, total),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        (e.prompt ?: defaultPrompt(e.type))?.let {
            Text(it, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        if (e.audio != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayButton(onClick = play)
                Text(
                    stringResource(Res.string.course_listen_again),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        e.text?.let { Text(it, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface) }
        when (kind) {
            ExerciseKind.CHOICE -> Options(e.options, null, e.answer ?: 0) { onAnswer(it == e.answer) }
            ExerciseKind.WRITTEN -> AnswerField(typed, { typed = it }, onSubmit = { submit() })
            ExerciseKind.ORDER -> OrderBoard(e.words, e.answers, built, enabled = true, correct = null) { built = it }
            ExerciseKind.SPOKEN -> Unit
        }
    }
}
