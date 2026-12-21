package com.glosso.app

import com.glosso.app.platform.Connectivity
import com.glosso.app.platform.currentPlatformContext
import com.glosso.app.platform.currentTimeMillis
import com.glosso.app.platform.epochDayAt
import com.glosso.app.platform.formatDayShortMonth
import com.glosso.app.platform.rememberConnectivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.glosso.app.api.ApiStatusException
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Space
import com.glosso.app.product.ProductConfigRepository
import com.glosso.app.resources.*
import com.glosso.app.sync.AccountSync
import com.glosso.app.sync.SignInOutcome
import com.glosso.app.sync.SyncStatus
import androidx.compose.ui.platform.LocalUriHandler
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * The learner's optional account. Signed in, the course progress is kept on
 * the server and follows them to every device; nothing in the app needs it.
 *
 * Every way in is someone else's sign-in, never a password of ours: Google's
 * account picker where the build has it, and in the browser whatever OpenID
 * Connect providers the server offers. The server keeps only the provider's
 * opaque account id. On a server from before sync, the picker still links
 * the account so it can move to a new phone, and says only that.
 */
@Composable
fun AccountScreen(onBack: () -> Unit) {
    val context = currentPlatformContext()
    val connectivity = rememberConnectivity()
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val googleEmail by GoogleAccountStore.email.collectAsState()
    val signedInWith by AccountSync.provider.collectAsState()
    val offered by AccountSync.providers.collectAsState()
    val syncs by AccountSync.available.collectAsState()
    val status by AccountSync.status.collectAsState()
    val outcome by AccountSync.outcome.collectAsState()

    // The id of the sign-in in progress, so only its button spins.
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val picker = accountSignIn.isConfigured
    // The picker is the better Google sign-in where the build has it.
    val inBrowser = offered.filter { !(picker && it.id == GOOGLE) }

    LaunchedEffect(Unit) { AccountSync.refreshProviders() }
    // The browser came back: say how it went, once.
    LaunchedEffect(outcome) {
        val ended = outcome ?: return@LaunchedEffect
        busy = null
        when (ended) {
            SignInOutcome.DONE -> {
                trackSignIn(SignInResult.SUCCESS)
                notice = getString(Res.string.sync_done)
                ProductConfigRepository.refresh()
            }
            SignInOutcome.CONFLICT -> {
                trackSignIn(SignInResult.SERVER_ERROR)
                error = getString(Res.string.sync_error_conflict)
            }
            SignInOutcome.FAILED -> {
                trackSignIn(SignInResult.FAILED)
                error = getString(Res.string.sync_error_failed)
            }
        }
        AccountSync.seen()
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SubHeader(stringResource(if (syncs) Res.string.sync_row_title else Res.string.settings_recovery), onBack)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Space.gutter)
                .navigationBarsPadding(),
        ) {
            Spacer(Modifier.height(Space.x12))
            Text(
                text = stringResource(if (syncs) Res.string.sync_intro else Res.string.recovery_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Space.x32))

            val provider = signedInWith
            if (provider != null) {
                val email = googleEmail
                Text(
                    text = if (email != null && provider == GOOGLE) {
                        stringResource(Res.string.sync_signed_in_as, email)
                    } else {
                        stringResource(Res.string.sync_signed_in_with, offered.firstOrNull { it.id == provider }?.name ?: providerName(provider))
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                syncLine(status)?.let { line ->
                    Spacer(Modifier.height(Space.x4))
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(Space.x24))
                SecondaryButton(
                    onClick = {
                        AccountSync.signOut()
                        error = null
                        scope.launch { notice = getString(Res.string.sync_signed_out) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(Res.string.sync_sign_out)) }
                Spacer(Modifier.height(Space.x8))
                Text(
                    text = stringResource(Res.string.sync_sign_out_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                googleEmail?.let { linked ->
                    Text(
                        text = stringResource(Res.string.google_linked, linked),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(Space.x16))
                }
                if (picker) {
                    PrimaryButton(
                        text = stringResource(Res.string.google_continue),
                        loading = busy == GOOGLE,
                        enabled = busy == null || busy == GOOGLE,
                        onClick = {
                            scope.launch {
                                busy = GOOGLE
                                error = null
                                notice = null
                                val nonce = runCatching { appApi.googleSignInNonce() }.getOrElse {
                                    error = networkOrServerError(connectivity)
                                    busy = null
                                    return@launch
                                }
                                when (val pick = accountSignIn.pickAccount(context, nonce)) {
                                    is AccountPick.Picked ->
                                        runCatching { appApi.signInWithGoogle(pick.idToken) }
                                            .onSuccess { answer ->
                                                trackSignIn(SignInResult.SUCCESS)
                                                GoogleAccountStore.signedIn(pick.email)
                                                AccountSync.signedIn(GOOGLE, answer)
                                                notice = getString(if (answer.session != null) Res.string.sync_done else Res.string.google_success)
                                                ProductConfigRepository.refresh()
                                            }
                                            .onFailure {
                                                trackSignIn(SignInResult.SERVER_ERROR)
                                                error = googleSignInError(connectivity, it)
                                            }
                                    AccountPick.Cancelled -> trackSignIn(SignInResult.CANCELLED)
                                    AccountPick.NoAccount -> {
                                        trackSignIn(SignInResult.NO_ACCOUNT)
                                        error = getString(Res.string.google_error_no_account)
                                    }
                                    AccountPick.Failed -> {
                                        trackSignIn(SignInResult.FAILED)
                                        error = getString(Res.string.google_error_failed)
                                    }
                                }
                                busy = null
                            }
                        },
                    )
                }
                inBrowser.forEachIndexed { index, offer ->
                    if (picker || index > 0) Spacer(Modifier.height(Space.x12))
                    val start: () -> Unit = {
                        scope.launch {
                            busy = offer.id
                            error = null
                            notice = null
                            runCatching { AccountSync.beginBrowserSignIn(offer.id) }
                                .onSuccess { page -> runCatching { uriHandler.openUri(page) }.onFailure { error = getString(Res.string.sync_error_failed) } }
                                .onFailure { error = networkOrServerError(connectivity) }
                            // The rest happens in the browser; the buttons are free again if the learner comes back without finishing.
                            busy = null
                        }
                    }
                    val label = stringResource(Res.string.sync_continue_with, offer.name)
                    if (!picker && index == 0) {
                        PrimaryButton(text = label, loading = busy == offer.id, enabled = busy == null || busy == offer.id, onClick = start)
                    } else {
                        SecondaryButton(onClick = start, enabled = busy == null, modifier = Modifier.fillMaxWidth()) { Text(label) }
                    }
                }
                if (inBrowser.isNotEmpty()) {
                    Spacer(Modifier.height(Space.x12))
                    Text(
                        text = stringResource(Res.string.sync_browser_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(Space.x8))
                Text(
                    text = stringResource(Res.string.sync_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            notice?.let { message ->
                Spacer(Modifier.height(Space.x12))
                StatusMessage(message, GlossoColors.accentText)
            }
            error?.let { message ->
                Spacer(Modifier.height(Space.x12))
                StatusMessage(message, MaterialTheme.colorScheme.error)
            }

            Spacer(Modifier.height(Space.x40))
        }
    }
}

private const val GOOGLE = "google"

/** A provider this server no longer lists, named by its id: "apple" reads as "Apple". */
private fun providerName(id: String): String = id.replaceFirstChar { it.uppercase() }

/** The quiet line under the account: when the progress was last saved, or that it waits for a connection. */
@Composable
internal fun syncLine(status: SyncStatus): String? = when (status) {
    SyncStatus.Off -> null
    SyncStatus.Saving -> stringResource(Res.string.sync_saving)
    SyncStatus.Waiting -> stringResource(Res.string.sync_waiting)
    is SyncStatus.Saved -> {
        val day = epochDayAt(status.at)
        if (day == epochDayAt(currentTimeMillis())) stringResource(Res.string.sync_saved_today)
        else stringResource(Res.string.sync_saved_on, formatDayShortMonth(day))
    }
}

/**
 * A result or an error, announced by TalkBack as soon as it appears and
 * scrolled into view: it shows up below the button, often past the fold.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StatusMessage(text: String, color: androidx.compose.ui.graphics.Color) {
    val bringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(text) { bringIntoView.bringIntoView() }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        modifier = Modifier
            .bringIntoViewRequester(bringIntoView)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** 409: this phone already belongs to another Google account; 401: a refused sign-in. */
private suspend fun googleSignInError(connectivity: Connectivity, failure: Throwable): String =
    when ((failure as? ApiStatusException)?.status) {
        409 -> getString(Res.string.google_error_conflict)
        401 -> getString(Res.string.google_error_failed)
        else -> networkOrServerError(connectivity)
    }

/** The outcome of one sign-in, never the account. */
private fun trackSignIn(result: String) = Analytics.track("sign_in", mapOf("result" to result))
