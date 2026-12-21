package com.glosso.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.glosso.app.platform.AppPermission
import com.glosso.app.platform.rememberHaptics
import com.glosso.app.platform.rememberPermissionRequest

class MicAction(val onMic: () -> Unit, val permissionDenied: Boolean)

/** The microphone tap with its permission flow, shared by every recorder. */
@Composable
fun rememberMicAction(onToggle: () -> Unit): MicAction {
    val haptics = rememberHaptics()
    var denied by remember { mutableStateOf(false) }
    val permission = rememberPermissionRequest(AppPermission.MICROPHONE) { granted ->
        denied = !granted
        if (granted) onToggle() else Analytics.track("mic_permission_denied", mapOf("flow" to "record"))
    }
    return MicAction(
        onMic = {
            if (permission.isGranted()) {
                denied = false
                haptics.press()
                onToggle()
            } else {
                permission.request()
            }
        },
        permissionDenied = denied,
    )
}

/**
 * Hold to talk with the same permission flow: a press without the permission asks for it (the
 * learner presses again once it is given), a press with it talks until it is let go.
 */
@Composable
fun rememberHoldToTalk(onHold: (Boolean) -> Unit): (Boolean) -> Unit {
    val haptics = rememberHaptics()
    val permission = rememberPermissionRequest(AppPermission.MICROPHONE) { granted ->
        if (!granted) Analytics.track("mic_permission_denied", mapOf("flow" to "tutor"))
    }
    val pressed = remember { booleanArrayOf(false) }
    return { down ->
        when {
            down && !permission.isGranted() -> permission.request()
            down -> {
                pressed[0] = true
                haptics.press()
                onHold(true)
            }
            pressed[0] -> {
                pressed[0] = false
                onHold(false)
            }
        }
    }
}
