package com.glosso.app.course

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import com.glosso.app.LocalAppConfig
import com.glosso.app.UiLanguage
import com.glosso.app.accentTextButtonColors
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.glosso.app.BottomActionBar
import com.glosso.app.ChoiceOption
import com.glosso.app.Eyebrow
import com.glosso.app.ProgressLine
import com.glosso.app.SectionLabel
import com.glosso.app.cardBorder
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Sizes
import com.glosso.app.designsystem.Space
import com.glosso.app.glossoTextFieldColors
import com.glosso.app.platform.PlatformBackHandler
import com.glosso.app.resources.*
import com.glosso.app.scrollEdgeFade
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The frame of every course screen below the map: back (to the unit, or the map),
 * a kicker and the progress through the step, the content scrolling, and the
 * actions pinned below. [bottom] is the pinned area as a whole, so a step can put
 * the recording deck there instead of a button.
 */
@Composable
internal fun CourseScaffold(
    eyebrow: String,
    progress: Float?,
    onBack: () -> Unit,
    bottom: @Composable () -> Unit,
    /** Set by a screen that grows downwards (a dialogue line by line): each change, and the growth it brings, is scrolled into view. */
    follow: Any? = null,
    /** What the screen shows, when a learner can report a mistake in it: the action sits under the content. */
    report: ReportItem? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    PlatformBackHandler(onBack = onBack)
    val scroll = rememberScrollState()
    LaunchedEffect(follow, scroll.maxValue) { if (follow != null) scroll.animateScrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = Space.x8, end = Space.gutter, top = Space.x4, bottom = Space.x4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(Res.string.back),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(Modifier.weight(1f)) {
                Eyebrow(eyebrow)
                if (progress != null) {
                    Spacer(Modifier.height(Space.x8))
                    ProgressLine(progress)
                }
            }
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .scrollEdgeFade(scroll)
                .verticalScroll(scroll)
                .padding(horizontal = Space.gutter)
                .padding(top = Space.x12, bottom = Space.x24),
            verticalArrangement = Arrangement.spacedBy(Space.x16),
        ) {
            content()
            if (report != null) ReportMistake(report)
        }
        bottom()
    }
}

/**
 * "Report a mistake": opens the learner's email app on a message about [item] ([mistakeReport]),
 * through the same handler as the app's other links. With no email app, it offers the text to copy.
 */
@Composable
internal fun ReportMistake(item: ReportItem) {
    val config = LocalAppConfig.current
    val course = courseViewModel().state.collectAsState().value
    val uiLanguage by UiLanguage.current.collectAsState()
    val uriHandler = LocalUriHandler.current
    // shortcut: the clipboard API that takes plain text in common code; its successor needs a clip built per platform.
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val privacy = stringResource(Res.string.report_privacy)
    val prompt = stringResource(Res.string.report_prompt)
    var unsent by remember { mutableStateOf<MistakeReport?>(null) }
    TextButton(
        onClick = {
            val context = ReportContext(course.outline?.language ?: FALLBACK_LANGUAGE, course.language, uiLanguage, config.versionName, config.flavor)
            val report = mistakeReport(item, context, privacy, prompt)
            runCatching { uriHandler.openUri(report.mailto) }.onFailure { unsent = report }
        },
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        // Flush with the text above it: the action is a quiet line, not a button with a body.
        contentPadding = PaddingValues(end = Space.x8),
    ) {
        Icon(Icons.Outlined.Flag, contentDescription = null, modifier = Modifier.size(Sizes.iconSmall))
        Spacer(Modifier.width(Space.x8))
        Text(stringResource(Res.string.report_action), style = MaterialTheme.typography.labelMedium)
    }
    unsent?.let { report ->
        AlertDialog(
            onDismissRequest = { unsent = null },
            title = { Text(stringResource(Res.string.report_no_mail_title)) },
            text = { Text(stringResource(Res.string.report_no_mail_body, REPORT_ADDRESS)) },
            confirmButton = {
                TextButton(colors = accentTextButtonColors(), onClick = {
                    clipboard.setText(AnnotatedString(report.text))
                    unsent = null
                }) { Text(stringResource(Res.string.report_copy)) }
            },
            dismissButton = {
                TextButton(colors = accentTextButtonColors(), onClick = { unsent = null }) { Text(stringResource(Res.string.close)) }
            },
        )
    }
}

/** Enter on a hardware keyboard sends the answer, as Done does on the on-screen one, instead of breaking the line. */
internal fun Modifier.onEnter(action: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
    if (event.type == KeyEventType.KeyUp) action()
    true
}

/** The course on screen, for what depends on the language it teaches: the texts that name it, the keyboard. */
@Composable
internal fun currentCourse(): String = courseViewModel().state.collectAsState().value.course

/** A text that names the language taught: [english] as the first course has it, [russian] for the Russian course. */
internal fun courseText(course: String?, english: StringResource, russian: StringResource): StringResource =
    if (course == "ru") russian else english

/**
 * Where the learner types an answer in the language of the course. [checked] is the verdict once given: the
 * field then stays as answered. A line break counts as sending it, see [onEnter].
 */
@Composable
internal fun AnswerField(typed: String, onChange: (String) -> Unit, checked: Boolean? = null, onSubmit: () -> Unit) {
    val course = currentCourse()
    val cyrillic = course == "ru"
    OutlinedTextField(
        value = typed,
        // Some keyboards give a field of several lines a line break for Enter, never "Done": take it as the answer.
        onValueChange = {
            onChange(it.replace("\n", ""))
            if ('\n' in it) onSubmit()
        },
        readOnly = checked != null,
        isError = checked == false,
        placeholder = { Text(stringResource(courseText(course, Res.string.course_type_english, Res.string.course_type_ru))) },
        // Glosso has no keyboard of its own: a learner without a Russian one is told how to get it, once they type without it.
        supportingText = if (checked == null && needsCyrillic(course, typed)) {
            { Text(stringResource(Res.string.course_cyrillic_hint)) }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            // Ascii asks the keyboard for its Latin layout; Russian is asked for by its locale.
            keyboardType = if (cyrillic) KeyboardType.Text else KeyboardType.Ascii,
            imeAction = ImeAction.Done,
            hintLocales = if (cyrillic) LocaleList("ru") else null,
        ),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        shape = RoundedCornerShape(Radius.m),
        colors = glossoTextFieldColors(),
        textStyle = MaterialTheme.typography.titleMedium,
        modifier = Modifier.fillMaxWidth().onEnter(onSubmit),
    )
}

/** The pinned footer with the screen's one action, or two side by side. */
@Composable
internal fun CourseActions(content: @Composable () -> Unit) {
    BottomActionBar { Column(verticalArrangement = Arrangement.spacedBy(Space.x8)) { content() } }
}

/** A round "listen" control with a full touch target. */
@Composable
internal fun PlayButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.size(Sizes.touch)) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.VolumeUp,
                contentDescription = stringResource(Res.string.course_listen),
                tint = GlossoColors.accentText,
                modifier = Modifier.size(Sizes.iconSmall),
            )
        }
    }
}

/** Answer options, lettered as in Glosso's exercises; once answered the right one is marked. */
@Composable
internal fun Options(options: List<String>, picked: Int?, answer: Int, onPick: (Int) -> Unit) {
    Column {
        options.forEachIndexed { i, option ->
            ChoiceOption(
                index = i,
                label = option,
                chosen = picked == i,
                isCorrect = i == answer,
                revealed = picked != null,
                onClick = { if (picked == null) onPick(i) },
            )
        }
    }
}

/** Right or wrong, with the reason; a wrong answer also shows the right one. */
@Composable
internal fun Verdict(correct: Boolean, why: String, right: String? = null) {
    val tone = if (correct) GlossoColors.success else GlossoColors.danger
    Surface(
        color = if (correct) GlossoColors.successContainer else GlossoColors.dangerContainer,
        shape = RoundedCornerShape(Radius.l),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(Space.x16), horizontalArrangement = Arrangement.spacedBy(Space.x12)) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(tone), contentAlignment = Alignment.Center) {
                Icon(
                    if (correct) Icons.Filled.Check else Icons.Filled.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.size(Sizes.iconSmall),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.x4)) {
                Text(
                    stringResource(if (correct) Res.string.course_right else Res.string.course_wrong),
                    style = MaterialTheme.typography.titleMedium,
                    color = tone,
                )
                if (!correct && right != null) {
                    Text(right, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                }
                if (why.isNotBlank()) {
                    Text(why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

/** A word of guidance before the learner acts. */
@Composable
internal fun Note(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.l),
        border = cardBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(Space.x16), horizontalArrangement = Arrangement.spacedBy(Space.x12)) {
            Icon(
                Icons.Outlined.Info,
                contentDescription = null,
                tint = GlossoColors.accentText,
                modifier = Modifier.padding(top = Space.x2).size(Sizes.iconSmall),
            )
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** An English line with its speaker and a listen button; the translation shows when asked. */
@Composable
internal fun SpokenLine(
    speaker: String?,
    english: String,
    native: String?,
    showText: Boolean,
    showNative: Boolean,
    highlight: Regex?,
    current: Boolean = false,
    onPlay: () -> Unit,
) {
    val accent = GlossoColors.accentText
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.m))
            .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
            .padding(vertical = Space.x4),
        horizontalArrangement = Arrangement.spacedBy(Space.x8),
        verticalAlignment = Alignment.Top,
    ) {
        PlayButton(onClick = onPlay)
        Column(Modifier.weight(1f).padding(top = Space.x4, end = Space.x8), verticalArrangement = Arrangement.spacedBy(Space.x2)) {
            if (speaker != null) {
                Text(speaker, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (showText) {
                Text(highlighted(english, highlight, accent), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            } else {
                // The line's place, without its words: listening comes before reading.
                Box(
                    Modifier
                        .padding(top = Space.x8)
                        .fillMaxWidth(0.7f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(Radius.full))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }
            if (showText && showNative && !native.isNullOrBlank()) {
                Text(native, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The new structure stands out wherever it appears (input enhancement). */
internal fun highlighted(text: String, pattern: Regex?, color: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    pattern?.findAll(text)?.forEach {
        addStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
    }
}

/** "**bold**" and "*italic*", the only marks the explanations use. */
internal fun markdown(text: String): AnnotatedString = buildAnnotatedString {
    var rest = text
    val mark = Regex("""\*\*(.+?)\*\*|\*(.+?)\*""")
    while (true) {
        val m = mark.find(rest) ?: break
        append(rest.substring(0, m.range.first))
        val (bold, italic) = m.destructured
        if (bold.isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
        else withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(italic) }
        rest = rest.substring(m.range.last + 1)
    }
    append(rest)
}

/** An on/off option of a step (show the text, the translation, slow audio). */
@Composable
internal fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    FilterChip(
        selected = on,
        onClick = { onChange(!on) },
        label = { Text(label, style = MaterialTheme.typography.labelLarge) },
        leadingIcon = if (on) {
            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(Sizes.iconSmall)) }
        } else {
            null
        },
        shape = RoundedCornerShape(Radius.full),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            selectedLabelColor = MaterialTheme.colorScheme.onSurface,
            selectedLeadingIconColor = GlossoColors.accentText,
        ),
        modifier = Modifier.height(Sizes.touch - Space.x8),
    )
}

/** A titled block of a screen, with a quiet figure beside the title ("2 of 8"). */
@Composable
internal fun CourseSection(title: String, trailing: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(top = Space.x12), verticalArrangement = Arrangement.spacedBy(Space.x12)) {
        Row(verticalAlignment = Alignment.Bottom) {
            SectionLabel(title, Modifier.weight(1f))
            if (trailing != null) {
                Text(trailing, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        content()
    }
}

/** A small round tick in front of a goal. */
@Composable
internal fun Tick() {
    Box(
        Modifier.padding(top = Space.x2).size(22.dp).clip(CircleShape)
            .border(1.5.dp, GlossoColors.accentText, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Check, contentDescription = null, tint = GlossoColors.accentText, modifier = Modifier.size(14.dp))
    }
}

internal val STEP_NAMES: Map<String, StringResource> = mapOf(
    "episode" to Res.string.course_step_episode,
    "discover" to Res.string.course_step_discover,
    "explanation" to Res.string.course_step_explanation,
    "practice" to Res.string.course_step_practice,
    "sound" to Res.string.course_step_sound,
    "rehearsal" to Res.string.course_step_rehearsal,
    "task" to Res.string.course_step_task,
    "fluency" to Res.string.course_step_fluency,
)

internal val STEP_HELP: Map<String, StringResource> = mapOf(
    "episode" to Res.string.course_help_episode,
    "discover" to Res.string.course_help_discover,
    "explanation" to Res.string.course_help_explanation,
    "practice" to Res.string.course_help_practice,
    "sound" to Res.string.course_help_sound,
    "rehearsal" to Res.string.course_help_rehearsal,
    "task" to Res.string.course_help_task,
    "fluency" to Res.string.course_help_fluency,
)

@Composable
internal fun stepName(step: String): String = STEP_NAMES[step]?.let { stringResource(it) } ?: step
