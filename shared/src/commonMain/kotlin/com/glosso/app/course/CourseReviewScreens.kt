package com.glosso.app.course

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import com.glosso.app.ErrorState
import com.glosso.app.Eyebrow
import com.glosso.app.LoadingState
import com.glosso.app.PrimaryButton
import com.glosso.app.ProgressLine
import com.glosso.app.QuietTextButton
import com.glosso.app.cardBorder
import com.glosso.app.designsystem.GlossoColors
import com.glosso.app.designsystem.Radius
import com.glosso.app.designsystem.Sizes
import com.glosso.app.designsystem.Space
import com.glosso.app.glossoTextFieldColors
import com.glosso.app.platform.PlatformBackHandler
import com.glosso.app.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** How far [day] is from [today], as the learner reads it: today, tomorrow, in some days. */
@Composable
private fun whenText(day: Long, today: Long): String = when (val days = (day - today).coerceAtLeast(0).toInt()) {
    0 -> stringResource(Res.string.review_when_today)
    1 -> stringResource(Res.string.review_when_tomorrow)
    else -> pluralStringResource(Res.plurals.review_when_days, days, days)
}

/** A row that leads somewhere: a title, a line under it, and an arrow while [onClick] is there. */
@Composable
internal fun LinkCard(title: String, detail: String?, modifier: Modifier = Modifier, onClick: (() -> Unit)?) {
    val shape = RoundedCornerShape(Radius.l)
    Surface(color = MaterialTheme.colorScheme.surface, shape = shape, border = cardBorder(), modifier = modifier.fillMaxWidth()) {
        Row(
            Modifier
                .heightIn(min = Sizes.touch)
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .padding(Space.x16),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.x12),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.x2)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                if (detail != null) {
                    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (onClick != null) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = GlossoColors.accentText,
                    modifier = Modifier.size(Sizes.iconSmall),
                )
            }
        }
    }
}

/**
 * The one way into a review, on Today and on the course map: how many items are due, or
 * that nothing is and when the next ones come. Nothing at all before the first unit is finished.
 */
@Composable
internal fun ReviewCard(vm: CourseViewModel, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val items by CourseReview.items.collectAsState()
    val outline = vm.state.collectAsState().value.outline ?: return
    val today = CourseReview.today()
    val due = dueItems(items, today, outline.asksWords).size
    val next = nextDue(items, today, outline.asksWords)
    if (due == 0 && next == null) return
    LinkCard(
        title = stringResource(Res.string.review_title),
        detail = when {
            // One session is what a day asks for; a long backlog would only put the learner off.
            due > 0 -> stringResource(Res.string.review_due, minOf(due, SESSION_SIZE))
            else -> stringResource(Res.string.review_none) + " " + stringResource(Res.string.review_next, whenText(next ?: today, today))
        },
        modifier = modifier,
        onClick = onOpen.takeIf { due > 0 },
    )
}

/** A review session ([CourseReview]): each due item asked once, with its verdict, then how it went and what is left. */
@Composable
internal fun ReviewScreen(vm: CourseViewModel, onBack: () -> Unit) {
    val session by vm.review.collectAsState()
    val eyebrow = stringResource(Res.string.review_title)
    val question = session.current
    when {
        session.error != null -> CourseScaffold(eyebrow, null, onBack, bottom = {}) {
            ErrorState(onRetry = { vm.startReview() }, detail = session.error)
        }

        session.loading -> CourseScaffold(eyebrow, null, onBack, bottom = {}) {
            LoadingState(Modifier.padding(vertical = Space.x32), label = stringResource(Res.string.course_loading))
        }

        question == null -> ReviewDone(vm, session, eyebrow, onBack)

        else -> key(session.index) { ReviewQuestionScreen(vm, session, question, eyebrow, onBack) }
    }
}

@Composable
private fun ReviewDone(vm: CourseViewModel, session: ReviewSession, eyebrow: String, onBack: () -> Unit) {
    val items by CourseReview.items.collectAsState()
    val words = vm.state.collectAsState().value.outline?.asksWords ?: true
    val today = CourseReview.today()
    val left = dueItems(items, today, words).size
    val next = nextDue(items, today, words)
    val asked = session.questions.size
    CourseScaffold(eyebrow, 1f, onBack, bottom = {
        CourseActions {
            if (left > 0) {
                PrimaryButton(stringResource(Res.string.review_another), onClick = { vm.startReview() })
                QuietTextButton(stringResource(Res.string.course_finish), onClick = onBack, modifier = Modifier.fillMaxWidth())
            } else {
                PrimaryButton(stringResource(Res.string.course_finish), onClick = onBack)
            }
        }
    }) {
        Text(
            stringResource(if (asked > 0) Res.string.review_done_title else Res.string.review_none),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (asked > 0) {
            Text(
                stringResource(Res.string.review_done_score, session.right, asked),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        val missed = session.right < asked
        val rest = buildList {
            if (missed) add(stringResource(Res.string.review_done_missed))
            when {
                left > 0 -> add(stringResource(Res.string.review_more))
                asked > 0 -> add(stringResource(Res.string.review_caught_up))
            }
            // What was missed already says tomorrow.
            if (left == 0 && next != null && !missed) add(stringResource(Res.string.review_next, whenText(next, today)))
        }
        Text(rest.joinToString(" "), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ReviewQuestionScreen(vm: CourseViewModel, session: ReviewSession, question: ReviewQuestion, eyebrow: String, onBack: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var built by remember { mutableStateOf(listOf<Int>()) }
    var picked by remember { mutableStateOf<Int?>(null) }
    val checked = session.correct
    val focus = LocalFocusManager.current
    val exercise = (question as? ReviewQuestion.Grammar)?.exercise
    val kind = when (question) {
        is ReviewQuestion.Recognise -> ExerciseKind.CHOICE
        is ReviewQuestion.Produce -> ExerciseKind.WRITTEN
        is ReviewQuestion.Grammar -> kindOf(question.exercise)
    }
    // Read when called, not when composed: the keyboard's Enter submits in the same event that types it.
    fun verdictNow(): Boolean? = when {
        // A word is asked for what the learner knows, not how they type: short forms and a missing apostrophe pass.
        question is ReviewQuestion.Produce -> typed.takeIf { it.isNotBlank() }?.let { matchesLoosely(it, question.accepted) }
        exercise == null -> null
        kind == ExerciseKind.WRITTEN -> typed.takeIf { it.isNotBlank() }?.let { matches(it, exercise.answers) }
        kind == ExerciseKind.ORDER ->
            built.takeIf { it.size == exercise.words.size }?.let { matches(it.joinToString(" ") { i -> exercise.words[i] }, exercise.answers) }
        else -> null
    }
    val submit = {
        if (checked == null) {
            verdictNow()?.let {
                focus.clearFocus()
                vm.answerReview(it)
            }
        }
    }
    // "I don't know" marks the right option without a pick of the learner's.
    val shownPick = picked ?: (-1).takeIf { checked != null }
    CourseScaffold(eyebrow, session.index / session.questions.size.toFloat(), onBack, follow = checked, bottom = {
        CourseActions {
            if (checked != null) {
                PrimaryButton(stringResource(Res.string.course_next), onClick = { vm.nextReview() })
            } else {
                if (kind != ExerciseKind.CHOICE) {
                    PrimaryButton(stringResource(Res.string.course_check), onClick = { submit() }, enabled = verdictNow() != null)
                }
                QuietTextButton(
                    stringResource(Res.string.course_test_dont_know),
                    onClick = {
                        focus.clearFocus()
                        vm.answerReview(false)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }, report = ReportItem(
        question.item.unit, "review", question.item.id,
        shown = when (question) {
            is ReviewQuestion.Recognise -> (listOf(question.word) + question.options).joinToString("\n")
            is ReviewQuestion.Produce -> question.meaning
            is ReviewQuestion.Grammar -> shownOf(question.exercise)
        },
        given = when (question) {
            is ReviewQuestion.Recognise -> picked?.let(question.options::getOrNull)
            is ReviewQuestion.Produce -> typed
            is ReviewQuestion.Grammar -> picked?.let(question.exercise.options::getOrNull) ?: typed.ifBlank { built.joinToString(" ") { question.exercise.words[it] } }
        },
        expected = when (question) {
            is ReviewQuestion.Recognise -> question.options.getOrNull(question.answer)
            is ReviewQuestion.Produce -> question.item.id
            is ReviewQuestion.Grammar -> expectedOf(question.exercise)
        },
    )) {
        when (question) {
            is ReviewQuestion.Recognise -> {
                Eyebrow(stringResource(Res.string.review_kind_word))
                Text(stringResource(Res.string.review_meaning_prompt), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                Text(question.word, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                Options(question.options, shownPick, question.answer) {
                    if (checked == null) {
                        picked = it
                        vm.answerReview(it == question.answer)
                    }
                }
                checked?.let { Verdict(it, "") }
            }

            is ReviewQuestion.Produce -> {
                Eyebrow(stringResource(Res.string.review_kind_word))
                Text(stringResource(courseText(currentCourse(), Res.string.course_prompt_trap, Res.string.course_prompt_trap_ru)), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                Text(question.meaning, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                AnswerField(typed, { typed = it }, checked = checked, onSubmit = { submit() })
                checked?.let { Verdict(it, "", question.item.id) }
            }

            is ReviewQuestion.Grammar -> {
                val e = question.exercise
                Eyebrow(kindLabel(e.type))
                (e.prompt ?: defaultPrompt(e.type))?.let {
                    Text(it, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                }
                e.text?.let { Text(it, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface) }
                e.native?.let { Text(it, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface) }
                when (kind) {
                    ExerciseKind.CHOICE -> Options(e.options, shownPick, e.answer ?: 0) {
                        if (checked == null) {
                            picked = it
                            vm.answerReview(it == e.answer)
                        }
                    }
                    ExerciseKind.WRITTEN -> AnswerField(typed, { typed = it }, checked = checked, onSubmit = { submit() })
                    ExerciseKind.ORDER -> OrderBoard(e.words, e.answers, built, enabled = checked == null, correct = checked) { built = it }
                    ExerciseKind.SPOKEN -> Unit
                }
                checked?.let { Verdict(it, e.why, if (kind == ExerciseKind.CHOICE) null else e.answers.firstOrNull()) }
            }
        }
    }
}

/** What the app alone does not give: the text of "How to really learn", the same wherever it is shown. */
@Composable
internal fun LearnNotice() {
    val course = currentCourse()
    Column(verticalArrangement = Arrangement.spacedBy(Space.x12)) {
        Text(stringResource(courseText(course, Res.string.learn_lead, Res.string.learn_lead_ru)), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(stringResource(Res.string.learn_what), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        Text(stringResource(Res.string.learn_how), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        listOf(courseText(course, Res.string.learn_series, Res.string.learn_series_ru), Res.string.learn_podcasts, Res.string.learn_readers, Res.string.learn_music).forEach {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.x12)) {
                // A dot, not a tick: these are things to do, not things done.
                Box(Modifier.padding(top = Space.x8).size(Space.x8).clip(CircleShape).background(GlossoColors.accentText))
                Text(stringResource(it), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        Text(stringResource(courseText(course, Res.string.learn_close, Res.string.learn_close_ru)), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** What the course can and cannot do at C1, with the way to the whole notice. Shown on the map's C1 level and after its first unit only: the English course alone has one, and the text names English. */
@Composable
internal fun C1Note(onMore: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.x8)) {
        Text(stringResource(Res.string.learn_c1), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(Res.string.learn_c1_do), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        QuietTextButton(stringResource(Res.string.learn_title), onClick = onMore, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun NoticeScreen(onBack: () -> Unit) {
    CourseScaffold(stringResource(Res.string.course_today_kicker), null, onBack, bottom = {
        CourseActions { PrimaryButton(stringResource(Res.string.course_got_it), onClick = onBack) }
    }) {
        Text(stringResource(Res.string.learn_title), style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onSurface)
        LearnNotice()
    }
}

@Composable
private fun stateName(state: WordState): String = stringResource(
    when (state) {
        WordState.NEW -> Res.string.vocab_state_new
        WordState.LEARNING -> Res.string.vocab_state_learning
        WordState.KNOWN -> Res.string.vocab_state_known
    },
)

/** A word of the learner's as the vocabulary screen lists it. */
private data class VocabEntry(val item: ReviewItem, val meaning: String?)

/**
 * The learner's words: how many they have met and know per level, then the words themselves by
 * state, or every match of a search. The states are those of the review, read from its items.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VocabularyScreen(vm: CourseViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsState()
    val items by CourseReview.items.collectAsState()
    val loading by vm.vocabularyLoading.collectAsState()
    val outline = state.outline
    var query by rememberSaveable { mutableStateOf("") }
    var shown by rememberSaveable { mutableStateOf<WordState?>(null) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    PlatformBackHandler { if (open != null) open = null else onBack() }

    val levels = remember(outline) { outline?.units.orEmpty().associate { it.id to it.level } }
    val meanings = remember(state.units) { state.units.mapValues { (_, unit) -> unit.vocab.associate { it.en to it.native } } }
    val words = remember(items) { items.filter { it.kind == WORD } }
    val counts = remember(words, levels) { wordCounts(words, levels::get) }
    val entries = remember(words, meanings, query) {
        words.map { VocabEntry(it, meanings[it.unit]?.get(it.id)) }.filter { wordMatches(it.item.id, it.meaning, query) }
    }
    val byState = entries.groupBy { it.item.state }
    // With nothing chosen the list opens on what is being learned, then on what is new.
    val tab = shown ?: listOf(WordState.LEARNING, WordState.NEW, WordState.KNOWN).firstOrNull { !byState[it].isNullOrEmpty() } ?: WordState.NEW
    val searching = query.isNotBlank()

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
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
            ) {
                item {
                    Text(
                        stringResource(Res.string.vocab_title),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.height(Space.x8))
                    if (words.isEmpty()) {
                        Text(
                            stringResource(if (outline?.asksWords == false) Res.string.vocab_no_meanings else Res.string.vocab_empty),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (outline?.asksWords != false) {
                            Spacer(Modifier.height(Space.x20))
                            PrimaryButton(stringResource(Res.string.course_today_unit), onClick = onBack)
                        }
                    } else {
                        Text(
                            stringResource(Res.string.vocab_met, words.size) + " · " +
                                stringResource(Res.string.vocab_known, words.count { it.state == WordState.KNOWN }),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(Space.x16))
                        counts.forEach { (level, count) ->
                            Row(Modifier.padding(vertical = Space.x4), verticalAlignment = Alignment.CenterVertically) {
                                Text(level, Modifier.width(Space.x40), style = MaterialTheme.typography.titleMedium, color = GlossoColors.accentText)
                                ProgressLine(count.known / count.met.toFloat(), Modifier.weight(1f))
                                Spacer(Modifier.width(Space.x12))
                                Text(
                                    stringResource(Res.string.course_count, count.known, count.met),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(Space.x8))
                        Text(
                            // Words kept from a course in another language stay listed, and say why they no longer come back.
                            stringResource(if (outline?.asksWords == false) Res.string.vocab_no_meanings else Res.string.vocab_states_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(Space.x20))
                    LinkCard(stringResource(Res.string.learn_title), null) { vm.open(CourseRoute.Notice) }
                }
                if (words.isNotEmpty()) {
                    item {
                        Spacer(Modifier.height(Space.x24))
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it.replace("\n", "") },
                            singleLine = true,
                            placeholder = { Text(stringResource(Res.string.vocab_search)) },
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
                        Spacer(Modifier.height(Space.x12))
                        if (!searching) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.x8), verticalArrangement = Arrangement.spacedBy(Space.x8)) {
                                WordState.entries.forEach { s ->
                                    Toggle("${stateName(s)} · ${byState[s]?.size ?: 0}", on = s == tab) { shown = s }
                                }
                            }
                        }
                    }
                    when {
                        loading && meanings.isEmpty() -> item {
                            LoadingState(Modifier.padding(vertical = Space.x32), label = stringResource(Res.string.course_loading))
                        }

                        searching && entries.isEmpty() -> item {
                            Text(
                                stringResource(Res.string.vocab_no_match),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Space.x12),
                            )
                        }

                        else -> (if (searching) WordState.entries else listOf(tab)).forEach { s ->
                            val group = byState[s].orEmpty()
                            if (searching && group.isNotEmpty()) {
                                item(key = s.name) {
                                    Text(
                                        "${stateName(s)} · ${group.size}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = Space.x16, bottom = Space.x4).semantics { heading() },
                                    )
                                }
                            }
                            items(group, key = { it.item.key }) { entry ->
                                WordRow(entry, unitLabel(outline, entry.item.unit)) { open = entry.item.key }
                            }
                        }
                    }
                }
            }
        }
        val item = open?.let { key -> words.firstOrNull { it.key == key } }
        if (item != null) {
            WordSheet(
                item = item,
                meaning = meanings[item.unit]?.get(item.id),
                unit = unitLabel(outline, item.unit),
                unitTitle = outline?.units?.firstOrNull { it.id == item.unit }?.title,
                onKnown = { vm.markWordKnown(item) },
                onBringBack = { vm.bringWordBack(item) },
                onDismiss = { open = null },
            )
        }
    }
}

/** "Level A1 · Unit 3" for the unit [id], numbered within its level as on the map. */
@Composable
private fun unitLabel(outline: CourseOutline?, id: String): String? {
    val unit = outline?.units?.firstOrNull { it.id == id } ?: return null
    val number = outline.units.filter { it.level == unit.level }.indexOf(unit) + 1
    return stringResource(Res.string.course_level_unit, unit.level, number)
}

@Composable
private fun WordRow(entry: VocabEntry, unit: String?, onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.l),
        border = cardBorder(),
        modifier = Modifier.fillMaxWidth().padding(top = Space.x8),
    ) {
        Column(
            Modifier.heightIn(min = Sizes.touch).clickable(role = Role.Button, onClick = onClick).padding(horizontal = Space.x16, vertical = Space.x12),
            verticalArrangement = Arrangement.spacedBy(Space.x2),
        ) {
            Text(entry.item.id, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            entry.meaning?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            unit?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = GlossoColors.accentText, modifier = Modifier.padding(top = Space.x2)) }
        }
    }
}

/** One word over the list: its meaning, where it came from, when it comes back, and the learner's say over that. */
@Composable
private fun WordSheet(
    item: ReviewItem,
    meaning: String?,
    unit: String?,
    unitTitle: String?,
    onKnown: () -> Unit,
    onBringBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val today = CourseReview.today()
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(GlossoColors.scrim)
                .clickable(interactionSource = interaction, indication = null, onClickLabel = stringResource(Res.string.close), onClick = onDismiss),
        )
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = Radius.xl, topEnd = Radius.xl),
            border = cardBorder(),
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
        ) {
            Column(
                Modifier.navigationBarsPadding().padding(start = Space.gutter, end = Space.gutter, top = Space.x8, bottom = Space.x16),
                verticalArrangement = Arrangement.spacedBy(Space.x8),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Eyebrow(stateName(item.state), Modifier.weight(1f))
                    IconButton(onClick = onDismiss) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = stringResource(Res.string.close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(item.id, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                meaning?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface) }
                listOfNotNull(unit, unitTitle).takeIf { it.isNotEmpty() }?.let {
                    Text(it.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    if (item.retired) stringResource(Res.string.vocab_retired)
                    else stringResource(Res.string.vocab_next_review, whenText(item.due, today)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Space.x8))
                if (item.retired) {
                    PrimaryButton(stringResource(Res.string.vocab_bring_back), onClick = onBringBack)
                } else {
                    PrimaryButton(stringResource(Res.string.vocab_mark_known), onClick = onKnown)
                }
            }
        }
    }
}
