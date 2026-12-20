package com.glosso.app.course

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.glosso.app.BreathingMark
import com.glosso.app.PrimaryButton
import com.glosso.app.SecondaryButton
import com.glosso.app.designsystem.Space
import com.glosso.app.platform.AppPermission
import com.glosso.app.platform.rememberPermissionRequest
import com.glosso.app.resources.*
import com.glosso.app.tutor.CallStage
import com.glosso.app.tutor.CallState
import com.glosso.app.tutor.KeepScreenOn
import com.glosso.app.tutor.PlacementCall
import com.glosso.app.tutor.refinedLevel
import com.glosso.app.tutor.testUnreliable
import org.jetbrains.compose.resources.stringResource

/**
 * The end of the level test: the level the questions found and, when the tutor is
 * available, the optional chat that fine-tunes it (two levels up or one down at most,
 * [refinedLevel]). The chat is never automatic: the learner taps a button that
 * says it uses an online service, and "Start at" skips it.
 */
@Composable
internal fun LevelTestResult(vm: CourseViewModel, test: LevelTest, eyebrow: String, onBack: () -> Unit, onPlaced: (String) -> Unit) {
    val testLevel = test.result
    val available by vm.tutorAvailable.collectAsState()
    val call by vm.placementCall.collectAsState()
    val placement = call
    val callState = placement?.state?.collectAsState()?.value
    if (placement != null && callState != null && callState.stage != CallStage.Ended) {
        TutorCallScreen(placement, callState)
        return
    }
    val level = if (callState == null) testLevel else refinedLevel(testLevel, callState.tutorLevel, testUnreliable(test.skipped, test.answers.size))
    var micDenied by rememberSaveable { mutableStateOf(false) }
    val mic = rememberPermissionRequest(AppPermission.MICROPHONE) { granted ->
        micDenied = !granted
        if (granted) vm.startPlacementCall(test)
    }
    val offer = available && placement == null
    CourseScaffold(eyebrow, 1f, onBack, bottom = {
        CourseActions {
            if (offer) {
                SecondaryButton(
                    onClick = { if (mic.isGranted()) vm.startPlacementCall(test) else mic.request() },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(Res.string.course_tutor_talk), style = MaterialTheme.typography.labelLarge) }
            }
            PrimaryButton(stringResource(Res.string.course_test_start, level), onClick = { onPlaced(level) })
        }
    }) {
        Text(
            stringResource(Res.string.course_test_result_title, level),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(levelLine(level), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        if (callState != null) {
            Text(
                tutorVerdict(testLevel, level, callState),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        val below = if (level == COURSE_LEVELS.first()) "" else " " + stringResource(Res.string.course_test_result_below)
        Text(
            stringResource(Res.string.course_test_result_body, level) + below,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (offer) {
            CourseSection(stringResource(Res.string.course_tutor_offer_title)) {
                Text(
                    stringResource(Res.string.course_tutor_offer_body),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Note(stringResource(if (micDenied) Res.string.course_tutor_mic else Res.string.course_tutor_online))
            }
        }
    }
}

@Composable
private fun tutorVerdict(testLevel: String, level: String, state: CallState): String {
    val from = COURSE_LEVELS.indexOf(testLevel)
    val to = COURSE_LEVELS.indexOf(level)
    return when {
        state.tutorLevel == null && state.failed -> stringResource(Res.string.course_tutor_failed)
        state.tutorLevel == null -> stringResource(Res.string.course_tutor_done_none)
        to > from -> stringResource(Res.string.course_tutor_done_up, level)
        to < from -> stringResource(Res.string.course_tutor_done_down, level)
        else -> stringResource(Res.string.course_tutor_done_same, level)
    }
}

/** The call itself: who is talking, the time left and the way out. Back hangs up. */
@Composable
private fun TutorCallScreen(call: PlacementCall, state: CallState) {
    KeepScreenOn()
    val status = when {
        state.stage == CallStage.Connecting -> stringResource(Res.string.course_tutor_connecting)
        state.tutorSpeaking -> stringResource(Res.string.course_tutor_speaking)
        else -> stringResource(Res.string.course_tutor_listening)
    }
    CourseScaffold(stringResource(Res.string.course_tutor_eyebrow), null, onBack = { call.hangUp() }, bottom = {
        CourseActions {
            PrimaryButton(stringResource(Res.string.course_tutor_hang_up), onClick = { call.hangUp() })
        }
    }) {
        Column(
            Modifier.fillMaxWidth().padding(top = Space.x32),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.x16),
        ) {
            BreathingMark(size = if (state.tutorSpeaking) 96.dp else 72.dp)
            Spacer(Modifier.height(Space.x8))
            Text(
                status,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            state.secondsLeft?.let { left ->
                Text(
                    stringResource(Res.string.course_tutor_left, "${left / 60}:${(left % 60).toString().padStart(2, '0')}"),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(Res.string.course_tutor_hint),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
