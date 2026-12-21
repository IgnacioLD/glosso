package com.glosso.app.course

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Surface
import com.glosso.app.cardBorder
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import com.glosso.app.ErrorState
import com.glosso.app.Eyebrow
import com.glosso.app.LoadingState
import com.glosso.app.PrimaryButton
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Sizes
import com.glosso.app.designsystem.Space
import com.glosso.app.glossoTextFieldColors
import com.glosso.app.platform.PlatformBackHandler
import com.glosso.app.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * The grammar reference ([grammarIndex]): every rule of the course by level and unit, or the
 * matches of a search. It says so when part of the course is searched by its syllabus lines only.
 */
@Composable
internal fun GrammarScreen(vm: CourseViewModel, level: String?, onBack: () -> Unit) {
    val entries by vm.grammar.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val found = remember(entries, query) { searchGrammar(entries, query) }
    val searching = query.isNotBlank()
    val full = entries.count { it.full }
    val levels = remember(entries) { entries.map { it.unit.level }.distinct() }
    // One level at a time, opening on the learner's own: the whole course at once is a wall of text.
    var chosen by rememberSaveable { mutableStateOf(level) }
    val shown = chosen?.takeIf { it in levels } ?: levels.firstOrNull()
    val listed = if (searching) found else found.filter { it.unit.level == shown }
    PlatformBackHandler(onBack = onBack)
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
            Eyebrow(stringResource(Res.string.course_today_kicker))
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.x12, bottom = Space.x40),
            verticalArrangement = Arrangement.spacedBy(Space.x8),
        ) {
            item {
                Text(
                    stringResource(Res.string.grammar_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(Space.x8))
                Text(
                    stringResource(Res.string.grammar_subtitle),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Space.x20))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.replace("\n", "") },
                    singleLine = true,
                    placeholder = { Text(stringResource(Res.string.grammar_search)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = if (searching) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(Res.string.close))
                            }
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    shape = RoundedCornerShape(Radius.m),
                    colors = glossoTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!searching && levels.size > 1) {
                    Spacer(Modifier.height(Space.x12))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.x8)) {
                        levels.forEach { l -> Toggle(l, on = l == shown) { chosen = l } }
                    }
                }
                if (searching && full < entries.size) {
                    Spacer(Modifier.height(Space.x8))
                    Text(
                        stringResource(Res.string.grammar_partial, full, entries.size - full),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (searching && found.isEmpty()) {
                    Text(
                        stringResource(Res.string.grammar_no_match),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Space.x16),
                    )
                }
            }
            listed.groupBy { it.unit.level }.forEach { (level, rules) ->
                item(key = level) {
                    Row(Modifier.padding(top = Space.x16, bottom = Space.x4), verticalAlignment = Alignment.CenterVertically) {
                        Text(level, style = MaterialTheme.typography.titleLarge, color = GlossoColors.accentText, modifier = Modifier.semantics { heading() })
                        Spacer(Modifier.width(Space.x12))
                        Text(levelLine(level), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(rules, key = { it.unit.id }) { rule -> RuleRow(rule) { vm.open(CourseRoute.Rule(rule.unit.id)) } }
            }
        }
    }
}

/** A rule as a card: its unit's number, the rule, the smaller points of the same unit, and the unit it belongs to. */
@Composable
private fun RuleRow(rule: GrammarEntry, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(Radius.l), border = cardBorder(), modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.clickable(role = Role.Button, onClick = onClick).padding(Space.x16),
            horizontalArrangement = Arrangement.spacedBy(Space.x12),
        ) {
            Box(
                Modifier.size(Space.x32).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(rule.number.toString(), style = MaterialTheme.typography.labelLarge, color = GlossoColors.accentText)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.x4)) {
                Text(rule.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                rule.lines.drop(1).forEach {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    stringResource(Res.string.course_unit_number, rule.number) + " · " + rule.unit.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = GlossoColors.accentText,
                    modifier = Modifier.padding(top = Space.x4),
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(Sizes.iconSmall).align(Alignment.CenterVertically),
            )
        }
    }
}

/** One unit's rule out of the reference: its explanation as its own step shows it, and the way to its practice. */
@Composable
internal fun RuleScreen(vm: CourseViewModel, state: CourseState, unitState: UnitState, unit: CourseUnit?) {
    val outline = unitState.unit
    CourseScaffold(
        eyebrow = stringResource(Res.string.course_level_unit, outline.level, unitState.number),
        progress = null,
        onBack = { vm.back() },
        bottom = {
            if (unit != null) {
                CourseActions {
                    // A unit still shut has no practice to go to: its own screen says how it opens.
                    if (unitState.open) {
                        PrimaryButton(stringResource(Res.string.grammar_practice), onClick = { vm.open(CourseRoute.Step(outline.id, "practice")) })
                    } else {
                        PrimaryButton(stringResource(Res.string.course_jump_open), onClick = { vm.open(CourseRoute.Unit(outline.id)) })
                    }
                }
            }
        },
        report = unit?.let { ReportItem(it.id, "explanation", shown = blocksOf(it.explanation)) },
    ) {
        Text(
            outline.grammar.firstOrNull() ?: unit?.focus?.label?.takeIf { it.isNotBlank() } ?: outline.title,
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(outline.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when {
            unit == null && state.unitError != null -> ErrorState(onRetry = { vm.loadUnit(outline.id) }, detail = state.unitError)
            unit == null -> LoadingState(Modifier.padding(vertical = Space.x32))
            else -> unit.explanation.forEach { block -> ExplanationBlock(block) { vm.play(unit, NARRATOR, it) } }
        }
    }
}
