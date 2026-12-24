package com.glosso.app.course

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.glosso.app.BottomActionBar
import com.glosso.app.Eyebrow
import com.glosso.app.HubRow
import com.glosso.app.LessonHeroSurface
import com.glosso.app.LoadingState
import com.glosso.app.PrimaryButton
import com.glosso.app.ProgressLine
import com.glosso.app.QuietTextButton
import com.glosso.app.accentTextButtonColors
import com.glosso.app.cardBorder
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Sizes
import com.glosso.app.designsystem.Space
import com.glosso.app.glossoTextFieldColors
import com.glosso.app.platform.epochDayAt
import com.glosso.app.platform.formatTimeOfDay
import com.glosso.app.rememberHoldToTalk
import com.glosso.app.rememberMicAction
import com.glosso.app.resources.*
import com.glosso.app.tutor.Chat
import com.glosso.app.tutor.ReportReason
import com.glosso.app.tutor.TutorAllowance
import com.glosso.app.tutor.TutorPro
import com.glosso.app.tutor.TutorProblem
import com.glosso.app.tutor.TutorSession
import com.glosso.app.tutor.TutorStore
import com.glosso.app.tutor.TutorUi
import com.glosso.app.tutor.VoiceAllowance
import com.glosso.app.tutor.allowanceFraction
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/*
 * The conversation with the tutor inside the mission step (docs/TUTOR-CHAT-CONTRACT.md): the
 * tutor opens the scene, the learner writes or speaks, each correction sits under the line it
 * is about, and the end says what went well and what to work on.
 */

/** Today's goals for more tutor time (contract, section 6): the review finished, or nothing left to review, and a step of a unit done. */
internal fun tutorGoalsDone(asksWords: Boolean = true): Int =
    TutorStore.goalsDone(nothingDue = dueItems(CourseReview.items.value, CourseReview.today(), asksWords).isEmpty())

/** The local time of day of [epochMillis], in minutes. Exact for an instant on a quarter of an hour, as the daily reset (UTC midnight) is in every time zone. */
internal fun localMinuteOfDay(epochMillis: Long, dayAt: (Long) -> Long = ::epochDayAt): Int {
    val day = dayAt(epochMillis)
    val toMidnight = (15..24 * 60 step 15).first { dayAt(epochMillis + it * 60_000L) != day }
    return 24 * 60 - toMidnight
}

/** When the day's allowance starts again, as the device writes a time ("01:00"). */
internal fun resetTime(allowance: TutorAllowance?): String {
    val resetsAt = allowance?.resetsAt?.takeIf { it > 0 } ?: ((TutorStore.today() + 1) * 86_400L)
    return formatTimeOfDay(localMinuteOfDay(resetsAt * 1000))
}

/** What to say about [problem] when it is not the day's allowance running out (that is [TutorRest]). */
internal fun problemText(problem: TutorProblem): StringResource = when (problem) {
    TutorProblem.OFFLINE -> Res.string.error_offline
    TutorProblem.SLOW_DOWN -> Res.string.tutor_slow_down
    TutorProblem.UNKNOWN_UNIT -> Res.string.tutor_unknown_unit
    TutorProblem.NOT_HEARD -> Res.string.tutor_not_heard
    TutorProblem.HOLD_TO_TALK -> Res.string.tutor_hold_hint
    TutorProblem.TOO_LONG -> Res.string.tutor_too_long
    TutorProblem.KEY_REJECTED -> Res.string.tutor_key_rejected
    TutorProblem.NO_CREDIT -> Res.string.tutor_no_credit
    TutorProblem.OFF, TutorProblem.ABSENT -> Res.string.tutor_unreachable
    else -> Res.string.tutor_try_again
}

/** Whether [problem] is the tutor being over for today, which gets the calm card and not an error. */
internal fun isRest(problem: TutorProblem?): Boolean = problem == TutorProblem.OUT_FOR_TODAY || problem == TutorProblem.RESTING

/** The mission step as a conversation. */
@Composable
internal fun TutorChatStep(
    tutor: TutorSession,
    ui: TutorUi,
    outline: UnitOutline,
    eyebrow: String,
    back: () -> Unit,
    finish: () -> Unit,
    options: () -> Unit,
) {
    val chat = ui.chat
    val rest = isRest(chat.problem)
    CourseScaffold(eyebrow, null, back, bottom = {
        when {
            chat.done -> CourseActions {
                PrimaryButton(stringResource(Res.string.course_finish), onClick = finish)
                // Not passed never holds the course back: the tutor is a model and may be unavailable.
                if (chat.passed == false) QuietTextButton(stringResource(Res.string.tutor_again), onClick = { tutor.again() }, modifier = Modifier.fillMaxWidth())
            }
            rest -> CourseActions { PrimaryButton(stringResource(Res.string.tutor_rest_finish), onClick = finish) }
            chat.lines.isEmpty() && chat.problem != null -> CourseActions {
                PrimaryButton(stringResource(Res.string.retry), onClick = { tutor.send() })
            }
            chat.lines.isEmpty() -> Unit
            else -> TutorInput(tutor, ui)
        }
    }, follow = listOf(chat.lines.size, chat.waiting, chat.problem, ui.voiceNote, ui.recording)) {
        LessonHeroSurface(kicker = stringResource(Res.string.course_task_kicker)) {
            Text(outline.task, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        TutorAllowanceBars(ui.allowance, ui.cloudVoice?.allowance?.takeIf { ui.talking })
        chat.lines.forEach { line ->
            if (line.tutor) TutorLineCard(tutor, line.text) else LearnerLineCard(line.text, line.correction, tutor = tutor)
        }
        chat.pending?.takeIf { it.isNotBlank() }?.let { LearnerLineCard(it, null, Modifier.alpha(0.6f)) }
        // Talking aloud, the bar below says the tutor is answering.
        if (chat.waiting && (chat.lines.isEmpty() || !ui.talking)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.x12), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(strokeWidth = 2.dp, color = GlossoColors.accentText, modifier = Modifier.size(Sizes.iconSmall))
                Text(
                    stringResource(if (chat.lines.isEmpty()) Res.string.tutor_checking else Res.string.tutor_thinking),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Once the day is over the voice having run out first is old news.
        ui.voiceNote?.takeIf { !rest }?.let { why ->
            val used = why == TutorProblem.OUT_FOR_TODAY || why == TutorProblem.VOICE_RESTING
            Note(stringResource(if (used) Res.string.tutor_voice_used else Res.string.tutor_voice_failed))
        }
        when {
            chat.done -> TutorClosing(tutor, chat)
            rest -> TutorRest(chat.problem, ui.allowance, options)
            chat.problem != null -> Note(stringResource(problemText(chat.problem)))
        }
        if (!rest && !chat.done) QuietTextButton(stringResource(Res.string.tutor_options), onClick = options, modifier = Modifier.fillMaxWidth())
    }
}

/** The first conversation: talk or write, with what talking sends said before anything is recorded. */
@Composable
internal fun TutorChoice(outline: UnitOutline, eyebrow: String, back: () -> Unit, choose: (Boolean) -> Unit) {
    CourseScaffold(eyebrow, null, back, bottom = {
        CourseActions {
            PrimaryButton(stringResource(Res.string.tutor_mode_talk), onClick = { choose(true) })
            QuietTextButton(stringResource(Res.string.tutor_mode_write), onClick = { choose(false) }, modifier = Modifier.fillMaxWidth())
        }
    }) {
        LessonHeroSurface(kicker = stringResource(Res.string.course_task_kicker)) {
            Text(outline.task, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        CourseSection(stringResource(Res.string.tutor_mode_title)) {
            Text(stringResource(Res.string.tutor_mode_detail), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(stringResource(Res.string.tutor_mode_privacy), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(stringResource(Res.string.tutor_choice_robot), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Flags [text], which the tutor wrote, without leaving the app (Google Play asks for that of
 * anything a model writes). Only this text and the reason are sent, and the dialog says so.
 */
@Composable
private fun ReportTutor(tutor: TutorSession, text: String) {
    val scope = rememberCoroutineScope()
    var asking by remember(text) { mutableStateOf(false) }
    var sent by rememberSaveable(text) { mutableStateOf(false) }
    if (sent) {
        Text(stringResource(Res.string.tutor_report_sent), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    TextButton(
        onClick = { asking = true },
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        contentPadding = PaddingValues(end = Space.x8),
    ) {
        Icon(Icons.Outlined.Flag, contentDescription = null, modifier = Modifier.size(Sizes.iconSmall))
        Spacer(Modifier.width(Space.x8))
        Text(stringResource(Res.string.tutor_report), style = MaterialTheme.typography.labelMedium)
    }
    if (!asking) return
    var reason by remember { mutableStateOf<ReportReason?>(null) }
    var sending by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(Res.string.tutor_report_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ReportReason.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Sizes.touch).selectable(reason == option, role = Role.RadioButton) { reason = option },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(reason == option, onClick = null)
                        Spacer(Modifier.width(Space.x12))
                        Text(
                            stringResource(
                                when (option) {
                                    ReportReason.OFFENSIVE -> Res.string.tutor_report_offensive
                                    ReportReason.WRONG -> Res.string.tutor_report_wrong
                                    ReportReason.OTHER -> Res.string.tutor_report_other
                                },
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                Spacer(Modifier.height(Space.x12))
                Text(stringResource(Res.string.tutor_report_privacy), style = MaterialTheme.typography.bodyMedium)
                if (failed) {
                    Spacer(Modifier.height(Space.x12))
                    Text(stringResource(Res.string.tutor_report_failed), style = MaterialTheme.typography.bodyMedium, color = GlossoColors.danger)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = reason != null && !sending,
                colors = accentTextButtonColors(),
                onClick = {
                    val why = reason ?: return@TextButton
                    sending = true
                    failed = false
                    scope.launch {
                        sent = tutor.report(text, why)
                        failed = !sent
                        sending = false
                    }
                },
            ) { Text(stringResource(Res.string.tutor_send)) }
        },
        dismissButton = {
            TextButton(colors = accentTextButtonColors(), onClick = { asking = false }) { Text(stringResource(Res.string.close)) }
        },
    )
}

/** The tutor checking whether it is there today: the mission, and a quiet wait under it. */
@Composable
internal fun TutorChecking(outline: UnitOutline, eyebrow: String, back: () -> Unit) {
    CourseScaffold(eyebrow, null, back, bottom = {}) {
        LessonHeroSurface(kicker = stringResource(Res.string.course_task_kicker)) {
            Text(outline.task, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        LoadingState(Modifier.padding(top = Space.x24), label = stringResource(Res.string.tutor_checking))
    }
}

/** Today's turns as a figure and a bar, and the cloud voice as a bar alone: its unit is money, which is no learner's business. */
@Composable
internal fun TutorAllowanceBars(turns: TutorAllowance?, voice: VoiceAllowance?) {
    if (turns == null && voice == null) return
    Column(verticalArrangement = Arrangement.spacedBy(Space.x8)) {
        if (turns != null) {
            Text(
                stringResource(Res.string.tutor_turns_left, turns.remaining),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ProgressLine(allowanceFraction(turns.remaining, turns.limit))
        }
        if (voice != null) {
            Text(
                stringResource(Res.string.tutor_voice_left),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ProgressLine(allowanceFraction(voice.remaining, voice.limit))
        }
    }
}

@Composable
private fun TutorLineCard(tutor: TutorSession, text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.l),
        border = cardBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(Space.x16), verticalArrangement = Arrangement.spacedBy(Space.x8)) {
            Eyebrow(stringResource(Res.string.tutor_name))
            CourseLanguageText(text)
            ReportTutor(tutor, text)
        }
    }
}

@Composable
private fun LearnerLineCard(text: String, correction: String?, modifier: Modifier = Modifier, tutor: TutorSession? = null) {
    Surface(
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
        shape = RoundedCornerShape(Radius.l),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(Space.x16), verticalArrangement = Arrangement.spacedBy(Space.x8)) {
            Eyebrow(stringResource(Res.string.course_you))
            CourseLanguageText(text)
            if (correction != null) {
                Text(
                    stringResource(Res.string.tutor_correction),
                    Modifier.padding(top = Space.x4),
                    style = MaterialTheme.typography.labelMedium,
                    color = GlossoColors.accentText,
                )
                Text(correction, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                if (tutor != null) ReportTutor(tutor, correction)
            }
        }
    }
}

/** A line of the conversation: the language being learned reads left to right in every interface language. */
@Composable
private fun CourseLanguageText(text: String) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Text(text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** The end of the mission: what went well and what to work on, in the learner's language. */
@Composable
private fun TutorClosing(tutor: TutorSession, chat: Chat) {
    Note(
        stringResource(
            when (chat.passed) {
                true -> Res.string.tutor_passed
                false -> Res.string.tutor_not_yet
                null -> Res.string.tutor_done
            },
        ),
    )
    chat.didWell?.let { CourseSection(stringResource(Res.string.tutor_did_well)) { ClosingText(it) } }
    chat.workOn?.let { CourseSection(stringResource(Res.string.tutor_work_on)) { ClosingText(it) } }
    listOfNotNull(chat.didWell, chat.workOn).takeIf { it.isNotEmpty() }?.let { ReportTutor(tutor, it.joinToString("\n")) }
}

@Composable
private fun ClosingText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
}

/**
 * The day's tutor time is used: when it is back, the goal that unlocks more today, and where
 * more comes from. Shown between turns or in place of the tutor, never over one, and the step
 * can always be finished without it.
 */
@Composable
internal fun TutorRest(problem: TutorProblem?, allowance: TutorAllowance?, options: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.l),
        border = cardBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(Space.x16), verticalArrangement = Arrangement.spacedBy(Space.x8)) {
            Text(stringResource(Res.string.tutor_rest_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                stringResource(
                    if (problem == TutorProblem.RESTING) Res.string.tutor_resting_body else Res.string.tutor_rest_body,
                    resetTime(allowance),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val canEarn = allowance?.canEarn ?: 0
            if (canEarn > 0 && problem != TutorProblem.RESTING) {
                Text(
                    stringResource(Res.string.tutor_goal_card, canEarn),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                stringResource(Res.string.tutor_rest_more),
                Modifier.padding(top = Space.x8),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Both lead to the tutor's options, where the key is entered and the store's own prices are shown.
            HubRow(Icons.Outlined.Key, stringResource(Res.string.tutor_own_key), stringResource(Res.string.tutor_own_key_about), options)
            if (TutorPro.offered) {
                HubRow(Icons.Outlined.WorkspacePremium, stringResource(Res.string.tutor_pro), stringResource(Res.string.tutor_pro_about), options)
            }
        }
    }
}

/** Where the learner answers: a line to write, and the microphone beside it when they talk aloud. */
@Composable
private fun TutorInput(tutor: TutorSession, ui: TutorUi) {
    val chat = ui.chat
    BottomActionBar {
        if (ui.talking) return@BottomActionBar TutorCallBar(tutor, ui)
        Row(horizontalArrangement = Arrangement.spacedBy(Space.x8), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = chat.draft,
                onValueChange = { tutor.type(it.replace("\n", "")) },
                // Stays open while the tutor answers: closing it would drop the keyboard after every turn.
                placeholder = { Text(stringResource(Res.string.tutor_write_hint)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { tutor.send() }),
                maxLines = 4,
                shape = RoundedCornerShape(Radius.m),
                colors = glossoTextFieldColors(),
                textStyle = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f).onEnter { tutor.send() },
            )
            RoundAction(Icons.AutoMirrored.Filled.Send, stringResource(Res.string.tutor_send), enabled = chat.canSend) { tutor.send() }
        }
    }
}

/** Talking aloud, like a call: who has the floor, and the button held to speak. */
@Composable
private fun TutorCallBar(tutor: TutorSession, ui: TutorUi) {
    val mic = rememberMicAction { tutor.talk() }
    val hold = rememberHoldToTalk(tutor::hold)
    Column(verticalArrangement = Arrangement.spacedBy(Space.x8)) {
        Text(
            stringResource(
                when {
                    ui.recording -> Res.string.tutor_listening
                    ui.chat.waiting -> Res.string.tutor_thinking
                    ui.speaking -> Res.string.tutor_speaking
                    else -> Res.string.tutor_your_turn
                },
            ),
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        TalkButton(
            down = ui.recording,
            label = stringResource(if (ui.recording) Res.string.tutor_release_to_send else Res.string.tutor_hold_to_talk),
            enabled = ui.recording || !ui.chat.waiting,
            modifier = Modifier.fillMaxWidth(),
            onHold = hold,
            onToggle = mic.onMic,
        )
    }
}

/**
 * Hold to talk, let go to send; it says so on its face, so a tap that sends nothing is not taken
 * for a broken app. TalkBack cannot hold: there a double tap starts the turn and the next one sends it.
 */
@Composable
private fun TalkButton(down: Boolean, label: String, enabled: Boolean, modifier: Modifier, onHold: (Boolean) -> Unit, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val content = if (!enabled) colors.onSurface.copy(alpha = 0.38f) else if (down) colors.onError else colors.onPrimary
    Row(
        modifier.heightIn(min = Sizes.touch).clip(CircleShape)
            .background(if (!enabled) colors.onSurface.copy(alpha = 0.12f) else if (down) colors.error else colors.primary)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (enabled) onClick { onToggle(); true } else disabled()
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown()
                    onHold(true)
                    waitForUpOrCancellation()
                    onHold(false)
                }
            }
            .padding(horizontal = Space.x16, vertical = Space.x8),
        horizontalArrangement = Arrangement.spacedBy(Space.x8, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Mic, contentDescription = null, tint = content)
        Text(label, style = MaterialTheme.typography.labelLarge, color = content, textAlign = TextAlign.Center)
    }
}

@Composable
private fun RoundAction(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledIconButton(onClick, Modifier.size(Sizes.touch), enabled, CircleShape) { Icon(icon, contentDescription = label) }
}
