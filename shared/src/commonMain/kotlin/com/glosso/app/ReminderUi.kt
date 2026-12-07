package com.glosso.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Sizes
import com.glosso.app.designsystem.Space
import com.glosso.app.platform.AppPermission
import com.glosso.app.platform.currentPlatformContext
import com.glosso.app.platform.formatTimeOfDay
import com.glosso.app.platform.rememberPermissionRequest
import com.glosso.app.platform.uses24HourClock
import com.glosso.app.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * Keeps the planned reminders in step with the learner: on start, on every
 * return to the app and whenever today's practice or the choice changes. Drawn
 * once, at the root of the app.
 */
@Composable
internal fun ReminderPlanner() {
    if (reminderAlarms == null) return
    val context = currentPlatformContext()
    val scope = rememberCoroutineScope()
    val settings by ReminderNotifications.settings.collectAsState()
    val progress by ProgressStore.state.collectAsState()
    val today = practicedToday(progress)
    LaunchedEffect(settings, today) { ReminderNotifications.replan(context, today) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch { ReminderNotifications.replan(context, practicedToday(ProgressStore.state.value)) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

/**
 * Turning the reminder on asks for the notification permission first; a refusal
 * leaves it off and counts as an answer, so the offer does not come back.
 */
@Composable
private fun rememberReminderSwitch(): (minuteOfDay: Int) -> Unit {
    val context = currentPlatformContext()
    var pending by remember { mutableStateOf<Int?>(null) }
    val permission = rememberPermissionRequest(AppPermission.NOTIFICATIONS) { granted ->
        val minute = pending ?: return@rememberPermissionRequest
        pending = null
        if (granted) ReminderNotifications.enable(context, minute) else ReminderNotifications.disable(context)
    }
    return remember(context, permission) {
        { minute ->
            if (permission.isGranted()) {
                ReminderNotifications.enable(context, minute)
            } else {
                pending = minute
                permission.request()
            }
        }
    }
}

/** The one-time offer on Today, after the first finished lesson. */
@Composable
internal fun ReminderOfferCard(modifier: Modifier = Modifier) {
    val context = currentPlatformContext()
    val turnOn = rememberReminderSwitch()
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        ReminderTimeDialog(
            initialMinute = REMINDER_DEFAULT_MINUTE,
            onConfirm = { picking = false; turnOn(it) },
            onDismiss = { picking = false },
        )
    }
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(Radius.l),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(Space.x20)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.NotificationsNone,
                    contentDescription = null,
                    tint = GlossoColors.accentText,
                    modifier = Modifier.size(Sizes.icon),
                )
                Spacer(Modifier.width(Space.x12))
                Text(
                    text = stringResource(Res.string.reminder_offer_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.height(Space.x8))
            Text(
                text = stringResource(Res.string.reminder_offer_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(Space.x16))
            PrimaryButton(
                stringResource(Res.string.reminder_offer_yes, formatTimeOfDay(REMINDER_DEFAULT_MINUTE)),
                onClick = { turnOn(REMINDER_DEFAULT_MINUTE) },
            )
            QuietTextButton(
                text = stringResource(Res.string.reminder_choose_time),
                onClick = { picking = true },
                modifier = Modifier.fillMaxWidth(),
            )
            QuietTextButton(
                text = stringResource(Res.string.reminder_offer_no),
                onClick = { ReminderNotifications.disable(context) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The notification rows of Settings' practice reminder section: on or off, and
 * the time. Absent where the platform has no notifications.
 */
@Composable
internal fun ReminderNotificationRows() {
    if (reminderAlarms == null) return
    val context = currentPlatformContext()
    val settings by ReminderNotifications.settings.collectAsState()
    LaunchedEffect(Unit) { ReminderNotifications.ensureInitialized(context) }
    val turnOn = rememberReminderSwitch()
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        ReminderTimeDialog(
            initialMinute = settings.minuteOfDay,
            onConfirm = { picking = false; turnOn(it) },
            onDismiss = { picking = false },
        )
    }
    Spacer(Modifier.height(Space.x12))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(Res.string.reminder_settings_toggle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = settings.enabled,
            onCheckedChange = { on -> if (on) turnOn(settings.minuteOfDay) else ReminderNotifications.disable(context) },
        )
    }
    if (settings.enabled) {
        Spacer(Modifier.height(Space.x4))
        Row(
            Modifier.fillMaxWidth().clickable { picking = true }.padding(vertical = Space.x12),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(Res.string.reminder_settings_time),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                formatTimeOfDay(settings.minuteOfDay),
                style = MaterialTheme.typography.bodyLarge,
                color = GlossoColors.accentText,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderTimeDialog(initialMinute: Int, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    val state = rememberTimePickerState(
        initialHour = initialMinute / 60,
        initialMinute = initialMinute % 60,
        is24Hour = uses24HourClock(),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.reminder_choose_time)) },
        text = {
            TimePicker(
                state = state,
                // Material's default AM/PM chip is the tertiary pink; Glosso keeps to its blue.
                colors = TimePickerDefaults.colors(
                    periodSelectorSelectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    periodSelectorSelectedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        },
        confirmButton = {
            TextButton(colors = accentTextButtonColors(), onClick = { onConfirm(state.hour * 60 + state.minute) }) {
                Text(stringResource(Res.string.reminder_time_ok))
            }
        },
        dismissButton = {
            TextButton(colors = accentTextButtonColors(), onClick = onDismiss) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}
