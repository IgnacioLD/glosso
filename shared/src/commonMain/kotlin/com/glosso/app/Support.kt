package com.glosso.app

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Sizes
import com.glosso.app.designsystem.Space
import com.glosso.app.platform.KeyValueStore
import com.glosso.app.platform.PlatformContext
import com.glosso.app.platform.currentPlatformContext
import com.glosso.app.platform.keyValueStore
import com.glosso.app.platform.todayEpochDay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.glosso.app.resources.*
import org.jetbrains.compose.resources.stringResource

/** The Ko-fi page for voluntary donations; blank hides every "Support Glosso" entry. */
const val KOFI_URL = "https://ko-fi.com/ignaciold"

/**
 * The "Support Glosso" row: Glosso is free and open source, and a coffee helps
 * keep the servers running. It opens [url] in the browser and renders nothing
 * while [url] is blank.
 */
@Composable
internal fun SupportGlossoRow(modifier: Modifier = Modifier, url: String = KOFI_URL, jar: TipJar? = tipJar) {
    if (jar == null && url.isBlank()) return
    val context = currentPlatformContext()
    val tips by produceState<List<Tip>?>(null, jar) {
        value = jar?.let { runCatching { it.tips(context) }.getOrDefault(emptyList()) }
    }
    // Play with nothing on sale: no row rather than a dialog with no way to pay.
    if (jar != null && tips.isNullOrEmpty()) return
    val uriHandler = LocalUriHandler.current
    var choosing by remember { mutableStateOf(false) }
    HubRow(
        icon = Icons.Outlined.LocalCafe,
        title = stringResource(Res.string.support_title),
        subtitle = stringResource(Res.string.support_subtitle),
        onClick = { if (jar != null) choosing = true else runCatching { uriHandler.openUri(url) } },
        modifier = modifier,
    )
    if (choosing && jar != null) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(stringResource(Res.string.support_title)) },
            text = { TipButtons(jar, onSupported = {}, known = tips) },
            confirmButton = {
                QuietTextButton(stringResource(Res.string.support_not_now), onClick = { choosing = false })
            },
        )
    }
}

/** About's "Support Glosso" section, in the screen's own label, line and link form; hidden while [url] is blank. */
@Composable
internal fun SupportGlossoSection(onOpen: (String) -> Unit, url: String = KOFI_URL) {
    // Play sells tips in-app (You, Today); About keeps only the outside link where it is allowed.
    if (url.isBlank() || tipJar != null) return
    Column {
        Spacer(Modifier.height(Space.x32))
        SectionLabel(stringResource(Res.string.support_title))
        Spacer(Modifier.height(Space.x8))
        Text(
            text = stringResource(Res.string.support_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(Space.x12))
        AboutLink(stringResource(Res.string.support_link)) { onOpen(url) }
    }
}

/**
 * When Today asks for support. The quiet rows in You and About were reached by
 * almost no one, so a card on Today asks instead, but only once the learner has
 * come back on [SUPPORT_AFTER_PRACTICE_DAYS] days (Glosso has been useful to
 * them), and an answer puts it away for weeks: a nag every visit would cost more
 * goodwill than it raises.
 */
object SupportPrompt {

    private const val FILE = "glosso_support"
    private const val KEY_HIDDEN_UNTIL = "hidden_until"

    private var prefs: KeyValueStore? = null

    // Hidden until the saved answer is read, so the card never flashes in and out.
    private val _hiddenUntil = MutableStateFlow(Long.MAX_VALUE)
    val hiddenUntil: StateFlow<Long> = _hiddenUntil.asStateFlow()

    fun ensureInitialized(context: PlatformContext) {
        if (prefs != null) return
        val loaded = keyValueStore(context, FILE)
        prefs = loaded
        _hiddenUntil.value = loaded.getString(KEY_HIDDEN_UNTIL)?.toLongOrNull() ?: 0L
    }

    /**
     * Puts the card away for [days] days. With [fromNextVisit] the card stays on
     * screen for now, so a thank-you shown in it is not snatched away.
     */
    fun hideFor(context: PlatformContext, days: Int, fromNextVisit: Boolean = false) {
        ensureInitialized(context)
        val until = todayEpochDay() + days
        if (!fromNextVisit) _hiddenUntil.value = until
        prefs?.edit { putString(KEY_HIDDEN_UNTIL, until.toString()) }
    }
}

internal const val SUPPORT_AFTER_PRACTICE_DAYS = 3
internal const val SUPPORT_LATER_DAYS = 30
internal const val SUPPORT_THANKS_DAYS = 120

/** Whether Today shows the support card. Pure, so the rule is tested without a UI. */
internal fun supportCardDue(
    practiceDays: Int,
    today: Long,
    hiddenUntil: Long,
    inAppTips: Boolean,
    url: String = KOFI_URL,
): Boolean = (inAppTips || url.isNotBlank()) && practiceDays >= SUPPORT_AFTER_PRACTICE_DAYS && today >= hiddenUntil

/**
 * Today's support card: what Glosso is, one clear way to help, and a way to say
 * not now. In the Play build with no tips on sale (none set up in the Play
 * Console, no Play Store on the device) it shows nothing.
 */
@Composable
internal fun SupportCard(
    onSupported: () -> Unit,
    onLater: () -> Unit,
    modifier: Modifier = Modifier,
    jar: TipJar? = tipJar,
) {
    val context = currentPlatformContext()
    val tips by produceState<List<Tip>?>(null, jar) {
        value = jar?.let { runCatching { it.tips(context) }.getOrDefault(emptyList()) }
    }
    if (jar != null && tips.isNullOrEmpty()) return
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(Radius.l),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(Space.x20)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.LocalCafe,
                    contentDescription = null,
                    tint = GlossoColors.accentText,
                    modifier = Modifier.size(Sizes.icon),
                )
                Spacer(Modifier.width(Space.x12))
                Text(
                    text = stringResource(Res.string.support_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.height(Space.x8))
            Text(
                text = stringResource(Res.string.support_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(Space.x16))
            if (jar != null) {
                TipButtons(jar, onSupported, tips.orEmpty())
            } else {
                val uriHandler = LocalUriHandler.current
                PrimaryButton(stringResource(Res.string.support_link), onClick = {
                    runCatching { uriHandler.openUri(KOFI_URL) }
                    onSupported()
                })
            }
            QuietTextButton(
                text = stringResource(Res.string.support_not_now),
                onClick = onLater,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * One button per tip, priced by the store, then a thank-you once paid. [known]
 * skips the store lookup when the caller already has the list.
 */
@Composable
private fun TipButtons(jar: TipJar, onSupported: () -> Unit, known: List<Tip>? = null) {
    val context = currentPlatformContext()
    val scope = rememberCoroutineScope()
    val tips by produceState(known, jar) {
        if (value == null) value = runCatching { jar.tips(context) }.getOrDefault(emptyList())
    }
    var outcome by remember { mutableStateOf<TipOutcome?>(null) }
    var paying by remember { mutableStateOf(false) }
    if (outcome == TipOutcome.THANKED || outcome == TipOutcome.PENDING) {
        Text(
            text = stringResource(Res.string.support_thanks),
            style = MaterialTheme.typography.titleSmall,
            color = GlossoColors.accentText,
        )
        return
    }
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.x8)) {
            tips.orEmpty().forEach { tip ->
                PrimaryButton(
                    text = tip.price,
                    enabled = !paying,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        paying = true
                        scope.launch {
                            val result = runCatching { jar.give(context, tip) }.getOrDefault(TipOutcome.FAILED)
                            outcome = result
                            paying = false
                            if (result == TipOutcome.THANKED || result == TipOutcome.PENDING) onSupported()
                        }
                    },
                )
            }
        }
        if (outcome == TipOutcome.FAILED) {
            Spacer(Modifier.height(Space.x8))
            Text(
                text = stringResource(Res.string.support_failed),
                style = MaterialTheme.typography.bodySmall,
                color = GlossoColors.danger,
            )
        }
    }
}
