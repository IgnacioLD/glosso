package com.glosso.app.tutor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.glosso.app.Hairline
import com.glosso.app.LanguagePreferences
import com.glosso.app.LocalAppConfig
import com.glosso.app.Pass
import com.glosso.app.PatronPass
import com.glosso.app.PrimaryButton
import com.glosso.app.QuietTextButton
import com.glosso.app.SecondaryButton
import com.glosso.app.SectionLabel
import com.glosso.app.SubHeader
import com.glosso.app.appApi
import com.glosso.app.course.TutorAllowanceBars
import com.glosso.app.course.resetTime
import com.glosso.app.course.tutorGoalsDone
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Space
import com.glosso.app.glossoTextFieldColors
import com.glosso.app.patronPass
import com.glosso.app.platform.currentPlatformContext
import com.glosso.app.resources.*
import com.glosso.app.scrollEdgeFade
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * The tutor's options: what is left today, talking aloud and with which voice, the learner's own
 * OpenRouter key, Pro where the store sells it, and what leaves the device. Opened from the
 * mission step and from Settings.
 */
@Composable
fun TutorSettingsScreen(onBack: () -> Unit, shop: PatronPass? = patronPass) {
    val context = currentPlatformContext()
    LaunchedEffect(Unit) { TutorStore.init(context) }
    val settings by TutorStore.settings.collectAsState()
    // Asked again when the payer changes: a key or a pass changes what today's allowance is.
    val status by produceState<TutorStatus?>(null, settings.ownKey, settings.proUntil) {
        value = (appApi.tutorStatus(tutorGoalsDone(), TutorStore.proCode()) as? TutorAnswer.Ok)?.value
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        SubHeader(stringResource(Res.string.tutor_name), onBack)
        val scroll = rememberScrollState()
        Column(
            Modifier
                .fillMaxWidth()
                .scrollEdgeFade(scroll)
                .verticalScroll(scroll)
                .padding(horizontal = Space.gutter)
                .navigationBarsPadding()
                .padding(bottom = Space.x32),
        ) {
            val today = status
            if (settings.ownKey || today != null) {
                Section(stringResource(Res.string.tutor_today), first = true) {
                    if (settings.ownKey) {
                        Body(stringResource(Res.string.tutor_today_own_key))
                    } else if (today != null) {
                        TutorAllowanceBars(today.allowance, today.cloudVoice?.allowance?.takeIf { settings.voiceOn })
                        if (today.allowance.remaining <= 0) Body(stringResource(Res.string.tutor_rest_body, resetTime(today.allowance)))
                        if (today.allowance.canEarn > 0) Body(stringResource(Res.string.tutor_goal_card, today.allowance.canEarn))
                    }
                }
            }
            val voice = today?.cloudVoice
            if (voice != null && !settings.ownKey) {
                Section(stringResource(Res.string.tutor_voice), first = false) { VoiceSection(voice, settings) }
            }
            Section(stringResource(Res.string.tutor_key_section), first = !settings.ownKey && today == null) { OwnKeySection(settings) }
            if (shop != null) ProSection(shop, settings)
            Section(stringResource(Res.string.tutor_privacy), first = false) {
                Body(stringResource(Res.string.tutor_privacy_text))
                Body(stringResource(Res.string.tutor_privacy_voice))
                Body(stringResource(Res.string.tutor_privacy_kept))
                Body(stringResource(Res.string.tutor_privacy_own_key))
                Body(stringResource(Res.string.tutor_privacy_care))
            }
        }
    }
}

@Composable
private fun Section(title: String, first: Boolean, content: @Composable () -> Unit) {
    if (!first) {
        Spacer(Modifier.height(Space.x32))
        Hairline()
    }
    Spacer(Modifier.height(Space.x24))
    SectionLabel(title)
    Spacer(Modifier.height(Space.x12))
    Column(verticalArrangement = Arrangement.spacedBy(Space.x12)) { content() }
}

@Composable
private fun Body(text: String, error: Boolean = false) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = if (error) GlossoColors.danger else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun VoiceSection(voice: CloudVoice, settings: TutorSettings) {
    Row(
        Modifier.fillMaxWidth().toggleable(settings.voiceOn, role = Role.Switch, onValueChange = TutorStore::setVoiceOn),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(Res.string.tutor_voice_on),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Switch(checked = settings.voiceOn, onCheckedChange = null)
    }
    Body(stringResource(Res.string.tutor_voice_on_about))
    if (!settings.voiceOn) return
    val course = LanguagePreferences.code.collectAsState().value
    val voices = voice.voices.filter { it.language == course }
    if (voices.isEmpty()) return Body(stringResource(Res.string.tutor_voice_none))
    Choices(
        stringResource(Res.string.tutor_voice_choice),
        voices.mapIndexed { i, it -> it.id to (voiceName(it.id) ?: stringResource(Res.string.tutor_voice_number, i + 1)) },
        voices.filter { it.costly }.mapTo(HashSet()) { it.id },
        settings.voice,
        TutorStore::setVoice,
    )
    if (voice.listeners.size > 1) {
        Choices(stringResource(Res.string.tutor_listener_choice), voice.listeners.map { it.id to listenerName(it.id) }, costlyListeners(voice.listeners), settings.listener, TutorStore::setListener)
    }
}

/** A list to choose one model from. Nothing chosen (or a model the server no longer lists) is the first, the server's default. */
@Composable
private fun Choices(title: String, named: List<Pair<String, String>>, costly: Set<String>, chosen: String, onChoose: (String) -> Unit) {
    val selected = named.firstOrNull { it.first == chosen }?.first ?: named.first().first
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(Space.x4))
        named.forEachIndexed { index, (id, name) ->
            if (index > 0) Hairline()
            val active = id == selected
            Row(
                Modifier.fillMaxWidth().selectable(active, role = Role.RadioButton, onClick = { onChoose(id) }).padding(vertical = Space.x12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (id in costly) {
                        Text(
                            stringResource(Res.string.tutor_costly),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (active) Icon(Icons.Filled.Check, contentDescription = null, tint = GlossoColors.accentText)
            }
        }
    }
}

@Composable
private fun OwnKeySection(settings: TutorSettings) {
    Body(stringResource(Res.string.tutor_own_key_about))
    if (settings.ownKey) {
        Text(stringResource(Res.string.tutor_key_saved), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        QuietTextButton(stringResource(Res.string.tutor_key_remove), onClick = TutorStore::removeOwnKey)
        return
    }
    // Said before the key is saved, as the contract asks (section 8).
    Body(stringResource(Res.string.tutor_key_stays))
    Body(stringResource(Res.string.tutor_key_terms))
    Body(stringResource(Res.string.tutor_key_manners))
    // Never saveable: a key being typed must not be written into the saved instance state.
    var key by remember { mutableStateOf("") }
    var keyError by remember { mutableStateOf<Boolean?>(null) }
    SecretField(key, { key = it; keyError = null }, stringResource(Res.string.tutor_key_hint))
    keyError?.let { Body(stringResource(if (it) Res.string.tutor_key_invalid else Res.string.tutor_key_not_kept), error = true) }
    PrimaryButton(
        stringResource(Res.string.tutor_key_save),
        enabled = key.isNotBlank(),
        onClick = {
            if (!looksLikeOpenRouterKey(key)) keyError = true else if (!TutorStore.saveOwnKey(key)) keyError = false
        },
    )
    SignIn()
}

/** Sign in with OpenRouter: the browser shows a code, the learner pastes it, and it becomes a key of theirs. */
@Composable
private fun SignIn(openRouter: OpenRouter = remember { OpenRouter() }) {
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    // A sign-in begun before the app was closed is still waiting for its code.
    var begun by rememberSaveable { mutableStateOf(TutorStore.signInVerifier() != null) }
    var code by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    Spacer(Modifier.height(Space.x4))
    Body(stringResource(Res.string.tutor_signin_about))
    SecondaryButton(
        onClick = {
            val verifier = newSignInVerifier()
            if (TutorStore.startSignIn(verifier)) {
                begun = true
                failed = false
                runCatching { uriHandler.openUri(signInUrl(verifier)) }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(Res.string.tutor_signin), style = MaterialTheme.typography.labelLarge) }
    if (!begun) return
    SecretField(code, { code = it; failed = false }, stringResource(Res.string.tutor_signin_hint))
    if (failed) Body(stringResource(Res.string.tutor_signin_failed), error = true)
    PrimaryButton(
        stringResource(Res.string.tutor_signin_use),
        enabled = code.isNotBlank(),
        loading = working,
        onClick = {
            working = true
            scope.launch {
                val key = TutorStore.signInVerifier()?.let { openRouter.exchange(code, it) }
                failed = key == null || !TutorStore.saveOwnKey(key)
                working = false
            }
        },
    )
}

/** A field for something secret: shown as dots, kept out of the keyboard's suggestions. */
@Composable
private fun SecretField(value: String, onChange: (String) -> Unit, hint: String) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.trim()) },
        singleLine = true,
        placeholder = { Text(hint) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        shape = RoundedCornerShape(Radius.m),
        colors = glossoTextFieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Pro, in the builds whose store sells a pass: Play's own prices, what a pass gives, and that it does not renew. */
@Composable
private fun ProSection(shop: PatronPass, settings: TutorSettings) {
    val context = currentPlatformContext()
    val scope = rememberCoroutineScope()
    val passes by produceState<List<Pass>>(emptyList(), shop) { value = runCatching { shop.passes(context) }.getOrDefault(emptyList()) }
    // Nothing on sale and no pass held: no section, rather than one with no way to act on it.
    // A debug build is not the app Google Play sells in, so there it says so and takes a code by hand.
    val debug = LocalAppConfig.current.debug
    if (passes.isEmpty() && settings.proUntil == null && !debug) return
    var outcome by remember { mutableStateOf<ProOutcome?>(null) }
    var paying by remember { mutableStateOf(false) }
    Section(stringResource(Res.string.tutor_pro), first = false) {
        Body(stringResource(Res.string.tutor_pro_what))
        settings.proUntil?.let {
            Text(stringResource(Res.string.tutor_pro_active, it), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        passes.forEach { pass ->
            SecondaryButton(
                enabled = !paying,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    paying = true
                    scope.launch {
                        outcome = runCatching { TutorPro.buy(context, pass, shop) }.getOrDefault(ProOutcome.FAILED)
                        paying = false
                    }
                },
            ) {
                Text(
                    stringResource(if (pass.id == "patron_year") Res.string.tutor_pro_year else Res.string.tutor_pro_month, pass.price),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        if (debug && passes.isEmpty()) DebugProCode()
        when (outcome) {
            ProOutcome.PENDING -> Body(stringResource(Res.string.tutor_pro_pending))
            ProOutcome.LATER -> Body(stringResource(Res.string.tutor_pro_later))
            ProOutcome.FAILED -> Body(stringResource(Res.string.tutor_pro_failed), error = true)
            ProOutcome.ACTIVE, ProOutcome.CANCELLED, null -> Unit
        }
    }
}

/**
 * Debug builds only, never shown to a learner (hence no translation): Google Play sells passes
 * only to the build it distributes, so a tester types a patron code the server issued
 * (`POST /v1/admin/tutor/patron-codes`). The server says until when it is good, or that it is not.
 */
@Composable
private fun DebugProCode() {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var refused by remember { mutableStateOf(false) }
    Body("Debug build: passes are sold only in the build installed from Google Play, so nothing can be bought here. To try Pro, enter a patron code from the server.")
    SecretField(code, { code = it; refused = false }, "Patron code (GLOSSO-...)")
    if (refused) Body("The server did not accept this code (or patron mode is off there).", error = true)
    PrimaryButton(
        "Use this code",
        enabled = code.isNotBlank(),
        onClick = {
            scope.launch {
                val until = (appApi.tutorStatus(0, code) as? TutorAnswer.Ok)?.value?.patronUntil
                refused = until == null || !TutorStore.savePro(code, until)
            }
        },
    )
}
