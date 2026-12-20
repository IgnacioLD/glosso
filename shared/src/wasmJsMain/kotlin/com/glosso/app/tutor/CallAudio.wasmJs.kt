package com.glosso.app.tutor

import com.glosso.app.platform.PlatformContext
import io.ktor.client.HttpClient

// shortcut: no tutor call on the web yet (it needs Web Audio capture and playback); port it when the web course wants it.
actual val tutorCallsSupported: Boolean = false

actual fun callAudio(context: PlatformContext): CallAudio = error("No tutor calls on the web")

actual fun callSocketClient(): HttpClient = error("No tutor calls on the web")

@androidx.compose.runtime.Composable
actual fun KeepScreenOn() = Unit
