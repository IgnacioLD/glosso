package com.glosso.app.sync

import com.glosso.app.GoogleAccountStore
import com.glosso.app.api.ApiStatusException
import com.glosso.app.api.RecordPush
import com.glosso.app.api.RemoteRecord
import com.glosso.app.api.SignInProvider
import com.glosso.app.api.SignedIn
import com.glosso.app.appApi
import com.glosso.app.course.CourseProgress
import com.glosso.app.course.CourseReview
import com.glosso.app.platform.KeyValueStore
import com.glosso.app.platform.PlatformContext
import com.glosso.app.platform.keyValueStore
import com.glosso.app.platform.platformConnectivity
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import okio.ByteString.Companion.encodeUtf8

/** How a browser sign-in that came back to the app ended. */
enum class SignInOutcome { DONE, CONFLICT, FAILED }

/**
 * The learner's optional account on this device: the session a sign-in left,
 * the browser sign-ins the server offers, and the sync of their course.
 * Signed out, none of it does anything and the app is as it always was.
 */
object AccountSync {
    private const val FILE = "glosso_account_session"
    private const val SESSION = "session"
    private const val PROVIDER = "provider"
    private const val DIRTY = "dirty"
    private const val SAVED_AT = "saved_at"
    private const val PENDING_VERIFIER = "pending_verifier"
    private const val PENDING_PROVIDER = "pending_provider"

    /** Where the browser hands the sign-in back: the app's own scheme, or on the web the page it runs on. */
    var returnAddress: String = "me.shirobyte42.glosso:/signin"

    private var prefs: KeyValueStore? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @kotlin.concurrent.Volatile
    private var token: String? = null

    /** The session for the API's account calls; null when signed out. */
    val session: String? get() = token

    private val _provider = MutableStateFlow<String?>(null)

    /** The provider id this device is signed in with (`google`, ...), or null when signed out. */
    val provider: StateFlow<String?> = _provider.asStateFlow()

    private val _providers = MutableStateFlow<List<SignInProvider>>(emptyList())

    /** The browser sign-ins of the current server; empty until asked, and from a server that has none. */
    val providers: StateFlow<List<SignInProvider>> = _providers.asStateFlow()

    private val _available = MutableStateFlow(false)

    /** True once this server has shown that it keeps progress for signed-in learners; an older one never does. */
    val available: StateFlow<Boolean> = _available.asStateFlow()

    private val _outcome = MutableStateFlow<SignInOutcome?>(null)

    /** The end of the last browser sign-in, for the screen that started it; [seen] clears it. */
    val outcome: StateFlow<SignInOutcome?> = _outcome.asStateFlow()

    private val memory = object : SyncEngine.Memory {
        override var dirty: Boolean
            get() = prefs?.getBoolean(DIRTY, false) ?: false
            set(value) {
                if (value != dirty) prefs?.edit { putBoolean(DIRTY, value) }
            }
        override var savedAt: Long
            get() = prefs?.getString(SAVED_AT)?.toLongOrNull() ?: 0
            set(value) {
                prefs?.edit { putString(SAVED_AT, value.toString()) }
            }
    }

    private val transport = object : SyncTransport {
        override suspend fun pull(): Map<String, RemoteRecord> = appApi.syncPull()
        override suspend fun push(records: Map<String, RecordPush>): Map<String, RemoteRecord> = appApi.syncPush(records).conflicts
    }

    private val engine = SyncEngine(
        transport,
        ::courseRecords,
        memory,
        scope,
        signedIn = { token != null },
        onSessionEnded = { forget() },
        now = { Clock.System.now().toEpochMilliseconds() },
    )

    val status: StateFlow<SyncStatus> get() = engine.status

    /** At app start: reads the session, syncs if there is one, and from then on after every change and when the network returns. */
    fun init(context: PlatformContext) {
        if (prefs != null) return
        val store = keyValueStore(context, FILE)
        prefs = store
        token = store.getString(SESSION)
        _provider.value = store.getString(PROVIDER).takeIf { token != null }
        _available.value = token != null
        CourseProgress.init(context)
        CourseReview.init(context)
        CourseProgress.onChange = engine::changed
        CourseReview.onChange = engine::changed
        scope.launch { platformConnectivity(context).online.drop(1).filter { it }.collect { engine.kick() } }
        engine.kick()
        refreshProviders()
    }

    /** Asks the server which browser sign-ins it has; a server that has none, or cannot be reached, leaves the list as it is. */
    fun refreshProviders() {
        scope.launch {
            runCatching { appApi.signInProviders() }.onSuccess {
                _providers.value = it
                _available.value = true
            }
        }
    }

    /** A sign-in succeeded. A server without sync sends no session: the account is linked as before and nothing syncs. */
    fun signedIn(provider: String, answer: SignedIn) {
        val session = answer.session ?: return
        token = session
        _provider.value = provider
        _available.value = true
        prefs?.edit {
            putString(SESSION, session)
            putString(PROVIDER, provider)
            // What this device already holds goes up with the first sync.
            putBoolean(DIRTY, true)
        }
        engine.kick()
    }

    /**
     * Starts a sign-in in the browser and answers the page to open. The
     * verifier stays on this device (stored: the app may be closed while the
     * browser is in front) and only its hash travels.
     */
    @OptIn(ExperimentalUuidApi::class)
    suspend fun beginBrowserSignIn(provider: String): String {
        // Two random UUIDs: 244 random bits, in the characters RFC 7636 allows a verifier.
        val verifier = Uuid.random().toHexString() + Uuid.random().toHexString()
        prefs?.edit(commit = true) {
            putString(PENDING_VERIFIER, verifier)
            putString(PENDING_PROVIDER, provider)
        }
        _outcome.value = null
        return appApi.startBrowserSignIn(provider, verifier.encodeUtf8().sha256().base64Url().trimEnd('='), returnAddress)
    }

    /**
     * The browser came back with [query] (`code=...` or `error=1`). Finishes
     * the sign-in this device started; a return nobody here asked for is ignored.
     */
    fun browserReturned(query: String) {
        val fields = query.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val store = prefs ?: return
        val verifier = store.getString(PENDING_VERIFIER) ?: return
        val provider = store.getString(PENDING_PROVIDER) ?: return
        store.edit {
            remove(PENDING_VERIFIER)
            remove(PENDING_PROVIDER)
        }
        val code = fields["code"]?.takeIf { it.isNotEmpty() } ?: run {
            _outcome.value = SignInOutcome.FAILED
            return
        }
        scope.launch {
            runCatching { appApi.finishBrowserSignIn(code, verifier) }
                .onSuccess {
                    signedIn(provider, it)
                    _outcome.value = SignInOutcome.DONE
                }
                .onFailure { _outcome.value = if ((it as? ApiStatusException)?.status == 409) SignInOutcome.CONFLICT else SignInOutcome.FAILED }
        }
    }

    fun seen() {
        _outcome.value = null
    }

    /** Signs this device out. The course and everything else on the device stay as they are. */
    fun signOut() {
        val ended = token ?: return
        forget()
        scope.launch { runCatching { appApi.signOut(ended) } }
    }

    /** Drops the session here: signed out, account deleted, or another server ([com.glosso.app.ServerSwitch]). */
    fun forget() {
        token = null
        _provider.value = null
        prefs?.edit {
            remove(SESSION)
            remove(PROVIDER)
            remove(DIRTY)
            remove(SAVED_AT)
        }
        GoogleAccountStore.forget()
        engine.kick()
    }

    /** The app moved to another server: nothing of the old one's account applies, and the new one is asked what it offers. */
    fun serverChanged() {
        forget()
        _providers.value = emptyList()
        _available.value = false
        if (prefs != null) refreshProviders()
    }
}
