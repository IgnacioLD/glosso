package com.glosso.app.course

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.glosso.app.Eyebrow
import com.glosso.app.cardBorder
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Space
import com.glosso.app.resources.*
import org.jetbrains.compose.resources.stringResource

/** One block of a unit's explanation; [play] speaks an English sentence of it. */
@Composable
internal fun ExplanationBlock(block: Block, play: (String) -> Unit) {
    when (block.type) {
        "text" -> Text(markdown(block.md.orEmpty()), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        "table" -> TableDiagram(block)
        "blocks" -> BlocksDiagram(block, play)
        "contrast" -> ContrastPanel(block, play)
    }
}

/** A block role's colours: the same role has the same colour in every diagram. */
@Composable
private fun roleColors(role: String): Pair<Color, Color> = when (role) {
    "subject" -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    "verb" -> GlossoColors.successContainer to GlossoColors.onSuccessContainer
    "question" -> GlossoColors.warningContainer to GlossoColors.onWarningContainer
    "auxiliary", "negation" -> GlossoColors.dangerContainer to GlossoColors.onDangerContainer
    else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurface
}

@Composable
private fun roleName(role: String): String = when (role) {
    "subject" -> stringResource(Res.string.course_role_subject)
    "verb" -> stringResource(Res.string.course_role_verb)
    "question" -> stringResource(Res.string.course_role_question)
    "auxiliary" -> stringResource(Res.string.course_role_auxiliary)
    "negation" -> stringResource(Res.string.course_role_negation)
    else -> stringResource(Res.string.course_role_rest)
}

@Composable
private fun Framed(caption: String?, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.l),
        border = cardBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(Space.x16), verticalArrangement = Arrangement.spacedBy(Space.x12)) {
            if (caption != null) Eyebrow(caption)
            content()
        }
    }
}

/** A conjugation-style table; highlighted cells (row, column) carry the form to notice. */
@Composable
private fun TableDiagram(block: Block) {
    val rows = block.tableRows()
    val line = MaterialTheme.colorScheme.outline
    val shape = RoundedCornerShape(Radius.s)
    Framed(block.caption) {
        Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, line, shape)) {
            if (block.head.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).height(IntrinsicSize.Min)) {
                    block.head.forEach {
                        Text(
                            it,
                            Modifier.weight(1f).padding(Space.x8),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            rows.forEachIndexed { r, row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    row.forEachIndexed { col, cell ->
                        val on = listOf(r, col) in block.highlight
                        Text(
                            cell,
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(if (on) GlossoColors.successContainer else Color.Transparent)
                                .padding(Space.x8),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                            color = if (on) GlossoColors.onSuccessContainer else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

/** Sentences as coloured blocks, one row per form, an arrow between them: what moves is visible. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlocksDiagram(block: Block, play: (String) -> Unit) {
    val rows = block.blockRows()
    Framed(block.caption) {
        rows.forEachIndexed { i, row ->
            if (i > 0) {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    // Under the first word of the sentence, which always starts on the left.
                    modifier = Modifier.absolutePadding(left = Space.x8).align(AbsoluteAlignment.Left),
                )
            }
            BlockRow(row) { play(sentence(row)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.x12), verticalArrangement = Arrangement.spacedBy(Space.x4)) {
            rows.flatten().map { it.role }.distinct().forEach { role ->
                val (bg, fg) = roleColors(role)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.x4)) {
                    Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(bg).border(1.dp, fg, RoundedCornerShape(3.dp)))
                    Text(roleName(role), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** One sentence of a diagram; it reads as the whole sentence to a screen reader and plays it on tap. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlockRow(row: List<Piece>, onClick: () -> Unit) {
    val label = sentence(row)
    val shape = RoundedCornerShape(Radius.s)
    // A sentence of the course (English, Russian) reads left to right in every interface language.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        FlowRow(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .clickable(role = Role.Button, onClick = onClick)
                .clearAndSetSemantics { contentDescription = label },
            horizontalArrangement = Arrangement.spacedBy(Space.x8),
            verticalArrangement = Arrangement.spacedBy(Space.x8),
        ) {
            row.forEach { piece ->
                val (bg, fg) = roleColors(piece.role)
                Text(
                    piece.text,
                    Modifier.clip(shape).background(bg).padding(horizontal = Space.x12, vertical = Space.x8),
                    style = MaterialTheme.typography.titleMedium,
                    color = fg,
                )
            }
        }
    }
}

/** The learner's language, the word-for-word English (crossed out), the right English, and why. */
@Composable
private fun ContrastPanel(block: Block, play: (String) -> Unit) {
    Framed(stringResource(Res.string.course_contrast_title)) {
        block.native?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            block.wrong.orEmpty(),
            style = MaterialTheme.typography.titleMedium,
            color = GlossoColors.danger,
            textDecoration = TextDecoration.LineThrough,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                block.right.orEmpty(),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                color = GlossoColors.success,
            )
            PlayButton(onClick = { play(block.right.orEmpty()) })
        }
        block.why?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface) }
    }
}
