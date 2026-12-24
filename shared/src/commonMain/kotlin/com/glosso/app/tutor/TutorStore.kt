package com.glosso.app.tutor

import com.glosso.app.TrustedClock
import com.glosso.app.platform.KeyValueStore
import com.glosso.app.platform.PlatformContext
import com.glosso.app.platform.keyValueStore
import com.glosso.app.platform.openSecret
import com.glosso.app.platform.sealSecret
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the tutor screens read from [TutorStore]. Never the secrets themselves. */
data class TutorSettings(
    /** The server has a tutor (on or off): the tutor's settings are worth showing. */
    val known: Boolean = false,
    /** The tutor answered the last time it was asked: the mission step is a conversation. */
    val on: Boolean = false,
    /** The learner's own OpenRouter key is on this device: the tutor runs on it. */
    val ownKey: Boolean = false,
    /** The last day (ISO date) of the Pro pass, or null. */
    val proUntil: String? = null,
    /** The tutor speaks and the microphone is offered, where the server has a voice. Off until the learner chooses it. */
    val voiceOn: Boolean = false,
    /** The learner has chosen between talking and writing, told that recordings leave the device. */
    val voiceAsked: Boolean = false,
    /** Ids from the server's lists; "" is the server's default. */
    val voice: String = "",
    val listener: String = "",
)

/**
 * The tutor's settings, on the device only. The two secrets (the learner's own OpenRouter key and
 * the Pro code) are wrapped with [sealSecret] before they are written, are never logged, and
 * leave this object only towards the one place each belongs: the key to OpenRouter, the code to
 * the Glosso server.
 */
object TutorStore {
    private const val FILE = "glosso_tutor"
    private const val KNOWN = "known"
    private const val ON = "on"
    private const val OWN_KEY = "own_key"
    private const val SIGN_IN = "sign_in_verifier"
    private const val PRO_CODE = "pro_code"
    private const val PRO_UNTIL = "pro_until"
    private const val VOICE_ON = "voice_on"
    private const val VOICE = "voice"
    private const val LISTENER = "listener"
    private const val REVIEW_DAY = "goal_review_day"
    private const val STEP_DAY = "goal_step_day"

    /** The UTC day it is, as the server counts allowances; a test sets another one. */
    var today: () -> Long = { TrustedClock.nowMillis().floorDiv(86_400_000L) }

    private var prefs: KeyValueStore? = null
    private var seal: (String) -> String? = ::sealSecret
    private var open: (String) -> String? = ::openSecret

    private val _settings = MutableStateFlow(TutorSettings())
    val settings: StateFlow<TutorSettings> = _settings.asStateFlow()

    fun init(context: PlatformContext) {
        if (prefs == null) use(keyValueStore(context, FILE))
    }

    /** Reads [store]; a test passes a fake one and its own wrapping. */
    internal fun use(store: KeyValueStore, seal: (String) -> String? = ::sealSecret, open: (String) -> String? = ::openSecret) {
        prefs = store
        this.seal = seal
        this.open = open
        _settings.value = TutorSettings(
            known = store.getBoolean(KNOWN, false),
            on = store.getBoolean(ON, false),
            ownKey = secret(OWN_KEY) != null,
            proUntil = store.getString(PRO_UNTIL)?.takeIf { secret(PRO_CODE) != null },
            voiceOn = store.getBoolean(VOICE_ON, false),
            voiceAsked = store.contains(VOICE_ON),
            voice = store.getString(VOICE).orEmpty(),
            listener = store.getString(LISTENER).orEmpty(),
        )
    }

    private fun secret(key: String): String? = prefs?.getString(key)?.let(open)?.takeIf { it.isNotBlank() }

    private fun change(edit: KeyValueStore.Editor.() -> Unit, state: TutorSettings.() -> TutorSettings) {
        prefs?.edit(block = edit)
        _settings.value = _settings.value.state()
    }

    /** The server has a tutor; [on] when it also answers this learner now (its own, or through their key). */
    fun markKnown(on: Boolean) {
        val now = _settings.value
        if (!now.known || now.on != on) change({ putBoolean(KNOWN, true); putBoolean(ON, on) }) { copy(known = true, on = on) }
    }

    /** A server without a tutor answered: the mission step is the recorded one again. */
    fun markAbsent() {
        if (_settings.value.on) change({ putBoolean(ON, false) }) { copy(on = false) }
    }

    /** The learner's own key, for [OpenRouter] only. */
    internal fun ownKey(): String? = secret(OWN_KEY)

    /** Keeps [key] on this device; false when the device could not protect it, and then it is not kept. */
    fun saveOwnKey(key: String): Boolean {
        val wrapped = seal(key.trim()) ?: return false
        change({ putString(OWN_KEY, wrapped); remove(SIGN_IN) }) { copy(ownKey = true) }
        return true
    }

    fun removeOwnKey() = change({ remove(OWN_KEY) }) { copy(ownKey = false) }

    /** The PKCE verifier of a sign-in the learner has gone to the browser for; it outlives the app being closed meanwhile. */
    internal fun signInVerifier(): String? = secret(SIGN_IN)

    internal fun startSignIn(verifier: String): Boolean {
        val wrapped = seal(verifier) ?: return false
        prefs?.edit { putString(SIGN_IN, wrapped) }
        return true
    }

    /** The Pro code, for the Glosso server only (`X-Tutor-Patron`). */
    internal fun proCode(): String? = secret(PRO_CODE)

    fun savePro(code: String, lastDay: String): Boolean {
        val wrapped = seal(code) ?: return false
        change({ putString(PRO_CODE, wrapped); putString(PRO_UNTIL, lastDay) }) { copy(proUntil = lastDay) }
        return true
    }

    /**
     * Forgets a pass whose last day is behind us. Decided on the device from the day the server
     * gave when the pass was bought, never from a later answer: a server with Pro switched off
     * for a while must not cost a learner a pass that is paid.
     */
    fun dropEndedPro() {
        val lastDay = _settings.value.proUntil?.let(::isoEpochDay) ?: return
        if (today() > lastDay) change({ remove(PRO_CODE); remove(PRO_UNTIL) }) { copy(proUntil = null) }
    }

    fun setVoiceOn(on: Boolean) = change({ putBoolean(VOICE_ON, on) }) { copy(voiceOn = on, voiceAsked = true) }

    fun setVoice(id: String) = change({ putString(VOICE, id) }) { copy(voice = id) }

    fun setListener(id: String) = change({ putString(LISTENER, id) }) { copy(listener = id) }

    /** Goal 1 of the contract (section 6): today's review is finished. */
    fun reviewFinished() {
        prefs?.edit { putString(REVIEW_DAY, today().toString()) }
    }

    /** Goal 2: one step of the unit was completed today. */
    fun stepCompleted() {
        prefs?.edit { putString(STEP_DAY, today().toString()) }
    }

    /** How many of today's goals are done, 0 to 2; [nothingDue] is a review with nothing left to ask today. */
    fun goalsDone(nothingDue: Boolean = false): Int {
        val day = today().toString()
        val review = nothingDue || prefs?.getString(REVIEW_DAY) == day
        val step = prefs?.getString(STEP_DAY) == day
        return (if (review) 1 else 0) + (if (step) 1 else 0)
    }
}
