package com.glosso.app.tutor

import com.glosso.app.api.GlossoApi
import com.glosso.app.platform.KeyValueStore
import com.glosso.app.platform.PlatformContext
import com.glosso.app.platform.keyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Online tutor" in Settings: whether the cloud tutor (Cartesia, an online
 * service that is not free software) may be offered at all. Its default is the
 * build's ([defaultEnabled]: on in the Play build, off in the F-Droid one); the
 * learner's choice is kept once made. Off, the placement chat is not offered.
 */
object OnlineTutorPreference {
    private const val FILE = "glosso_tutor"
    private const val KEY_ENABLED = "online_tutor"

    /** The build's default, set by the host before [init] (Android: `BuildConfig.ONLINE_TUTOR_DEFAULT`). */
    var defaultEnabled = false

    private var prefs: KeyValueStore? = null
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun init(context: PlatformContext) {
        if (prefs != null) return
        val loaded = keyValueStore(context, FILE)
        prefs = loaded
        _enabled.value = loaded.getBoolean(KEY_ENABLED, defaultEnabled)
    }

    fun set(context: PlatformContext, value: Boolean) {
        init(context)
        _enabled.value = value
        prefs?.edit { putBoolean(KEY_ENABLED, value) }
    }
}

/**
 * The engine the placement chat goes through, or null when none is allowed: the
 * cloud tutor only when the platform can hold a call and the learner has the
 * online tutor on. The on-device engine will be the other choice here.
 */
fun placementEngine(onlineTutor: Boolean, callsSupported: Boolean, cloud: () -> TutorEngine): TutorEngine? =
    if (onlineTutor && callsSupported) cloud() else null

/** [placementEngine] for this app: the learner's setting and this platform. */
fun placementEngine(api: GlossoApi, context: PlatformContext): TutorEngine? {
    OnlineTutorPreference.init(context)
    return placementEngine(OnlineTutorPreference.enabled.value, tutorCallsSupported) { CloudTutor(api, context) }
}
