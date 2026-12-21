package com.glosso.server.product

import com.glosso.server.api.MeResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** The outcome of a sign-in ([AccountService.signInWithGoogle], [AccountService.signIn]). */
sealed interface SignInResult {
    /**
     * Signed in; [moved] is true when the account came from another device.
     * [session] is what the device keeps to sync as this account; null when
     * the server has nowhere to keep sessions.
     */
    data class SignedIn(val me: MeState, val moved: Boolean, val session: String? = null) : SignInResult

    /** The token is not a valid Google ID token for this server and device. */
    data object InvalidToken : SignInResult

    /** This device's account is already linked to a different Google account. */
    data object Conflict : SignInResult
}

/** The server-computed identity snapshot served by `GET /v1/me`. */
data class MeState(
    val linkedAccounts: List<String> = emptyList(),
)

fun MeState.toResponse(): MeResponse = MeResponse(linkedAccounts = linkedAccounts)

/**
 * Device identity and sign-in. Everything in the app is free, so an account
 * only exists to keep a learner's profile and progress on their devices.
 */
class AccountService(
    private val store: AccountStore,
    private val clock: () -> Instant = Instant::now,
    /** Keys sign-in nonces; null disables Sign in with Google. */
    private val accountSecret: AccountSecret? = null,
    /** Verifies Google ID tokens; null disables Sign in with Google. */
    private val googleVerifier: GoogleIdTokenVerifier? = null,
    /** Sessions of signed-in devices; null signs in without one (no sync). */
    private val sync: SyncStore? = null,
) {
    /** Sign in with Google needs a client id to verify against and the nonce secret. */
    val googleSignInEnabled: Boolean get() = accountSecret != null && googleVerifier != null

    fun identify(deviceId: String): UserIdentity = store.upsertUser(deviceId, clock()).identity

    /**
     * A fresh nonce for Sign in with Google on [deviceId]. The app hands it to
     * Credential Manager, Google signs it into the ID token, and
     * [signInWithGoogle] only accepts a token carrying a nonce issued for the
     * same device, so a token cannot be replayed from another device.
     */
    fun googleSignInNonce(deviceId: String): String {
        val secret = checkNotNull(accountSecret) { "sign-in is not configured" }
        return secret.signInNonce(deviceId, clock())
    }

    /**
     * Signs [deviceId] in with a Google ID token chosen in the system account
     * picker. The first sign-in links the Google account to this device's
     * account; a sign-in on another device moves the account there. Only the
     * token's opaque `sub` is kept.
     */
    fun signInWithGoogle(deviceId: String, idToken: String): SignInResult {
        val secret = checkNotNull(accountSecret) { "sign-in is not configured" }
        val verifier = checkNotNull(googleVerifier) { "sign-in is not configured" }
        val google = verifier.verify(idToken) ?: return SignInResult.InvalidToken
        val nonce = google.nonce ?: return SignInResult.InvalidToken
        if (!secret.isValidSignInNonce(nonce, deviceId, clock())) return SignInResult.InvalidToken
        return signIn(ExternalIdentity(GOOGLE_PROVIDER, google.subject), deviceId)
    }

    /**
     * Signs [deviceId] in as [identity], already proven by its provider. Only
     * the provider's opaque subject is kept. The device gets a session: a
     * random token of which the server stores only the SHA-256.
     */
    fun signIn(identity: ExternalIdentity, deviceId: String): SignInResult {
        // The device row must exist before it can be linked or merged into an account.
        identify(deviceId)
        return when (val result = store.signInWithExternalAccount(identity.provider, identity.subject, deviceId, clock())) {
            ExternalSignIn.Conflict -> SignInResult.Conflict
            is ExternalSignIn.SignedIn -> {
                val session = sync?.let { sessions ->
                    ByteArray(32).also(random::nextBytes).let(Base64.getUrlEncoder().withoutPadding()::encodeToString)
                        .also { sessions.createSession(sessionHash(it), result.identity.id, clock()) }
                }
                SignInResult.SignedIn(MeState(store.linkedProviders(result.identity.id)), result.moved, session)
            }
        }
    }

    /** The account a session token signs in to, or null when it is missing, signed out or its account is gone. */
    fun sessionUser(session: String?): UUID? =
        session?.takeIf { it.length in 1..MAX_SESSION }?.let { sync?.sessionUser(sessionHash(it)) }

    /** Ends [session] and takes [deviceId] off its account; the account and its other devices stay. */
    fun signOut(session: String, deviceId: String?) {
        val user = sessionUser(session) ?: return
        sync?.deleteSession(sessionHash(session))
        if (deviceId != null) sync?.detachDevice(user, deviceId)
    }

    /** The account of [session] when there is one, since it may live on several devices; else the device's own. */
    fun me(deviceId: String, session: String? = null): MeState =
        MeState(linkedAccounts = store.linkedProviders(sessionUser(session) ?: identify(deviceId).id))

    companion object {
        const val GOOGLE_PROVIDER = "google"
        private const val MAX_SESSION = 128
        private val random = SecureRandom()

        private fun sessionHash(session: String): String =
            MessageDigest.getInstance("SHA-256").digest(session.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
