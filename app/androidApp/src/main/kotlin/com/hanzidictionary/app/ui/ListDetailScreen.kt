package com.hanzidictionary.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.CardState
import com.hanzidictionary.core.DeckSource
import com.hanzidictionary.core.ItemSummary
import com.hanzidictionary.core.LESSON_EXPORT_WORDS
import com.hanzidictionary.core.Mastery
import com.hanzidictionary.core.MasteryLevel
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.lessonPrompt
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The ways a list's "Studying" items can be ordered, each a single menu entry. */
private enum class ListSort(val label: String) {
    RECENT("Recently added"),
    OLDEST("Oldest added"),
    MISSED_PCT("Most missed %"),
    MISSED_COUNT("Most missed"),
}

/** Missed share of reviews, rounded. 0 (rather than null) for an ungraded card, so it sorts
 * to the quiet end of either direction alongside actually-perfect cards. */
private fun missedPercent(card: CardState?): Int {
    if (card == null || card.reviews == 0) return 0
    return (card.lapses * 100.0 / card.reviews).roundToInt()
}

/** Everything one [LaunchedEffect] pass loads, so a refresh swaps it atomically. */
private data class Loaded(
    val name: String,
    val learning: List<ItemSummary>,
    val archived: List<ItemSummary>,
    /** Keyed by item id — the per-word knew/missed trailing each row in "Studying". */
    val cardStates: Map<String, CardState>,
    /** Keyed by item id; only items with a schedule appear. Drives the learned/ready tags. */
    val mastery: Map<String, Mastery>,
    /** Item id -> when it was filed into the list, for the "date added" sort. */
    val addedAt: Map<String, Long>,
    val isActive: Boolean,
    /** Cards a session on this list would deal now, which the day's cap on new cards limits. */
    val deckSize: Int,
)

/**
 * One list's contents (spec §17). Deliberately **no swipe gestures** here: a list is a
 * place to browse, and a stray drag while scrolling it was too easy to mistake for a
 * verdict. Changes happen in an explicit edit mode (three-dots menu) where each row gets a
 * checkbox and the bar offers **Archive** (marks known, everywhere) or **Remove** (from this
 * list only) for the whole selection — two very different things the old single "I know
 * this" button conflated.
 *
 * Archived members stay visible at the bottom rather than vanishing: the list is a record
 * of what you studied, and seeing the pile grow is the reward.
 */
@Composable
fun ListDetailScreen(
    listId: Long,
    onOpenItem: (StudyItem) -> Unit,
    onPractice: (DeckSource) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    var refresh by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var learning by remember { mutableStateOf<List<ItemSummary>>(emptyList()) }
    var itemsLoaded by remember { mutableStateOf(false) }
    var archived by remember { mutableStateOf<List<ItemSummary>>(emptyList()) }
    var cardStates by remember { mutableStateOf<Map<String, CardState>>(emptyMap()) }
    var mastery by remember { mutableStateOf<Map<String, Mastery>>(emptyMap()) }
    var addedAt by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var readyOnly by remember { mutableStateOf(false) }
    // Default to most-recently-added: building a list, the thing you just filed is what you
    // want to see. Missed-rate sorts stay available for deciding what's shaky.
    var sort by remember { mutableStateOf(ListSort.RECENT) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var isActive by remember { mutableStateOf(false) }
    var deckSize by remember { mutableIntStateOf(0) }
    var showArchived by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Back leaves edit mode first, rather than dropping the whole screen with a selection;
    // outside edit mode it closes the list. Without the second handler Back fell through to
    // the activity and left the app.
    BackHandler(enabled = !editing, onBack = onBack)
    BackHandler(enabled = editing) { editing = false; selected = emptySet() }

    LaunchedEffect(listId, refresh) {
        val loaded = withContext(Dispatchers.IO) {
            val list = app.studyRepository.lists().firstOrNull { it.id == listId }
            val items = app.studyRepository.itemsInList(listId)
            val known = app.userRepository.knownIds()
            val summaries = app.repository.itemSummaries(items)
            Loaded(
                name = list?.name.orEmpty(),
                learning = summaries.filter { it.item.itemId !in known },
                archived = summaries.filter { it.item.itemId in known },
                cardStates = app.studyRepository.cardStates(items.map { it.itemId }),
                mastery = app.studyRepository.masteryFor(items.map { it.itemId }),
                addedAt = app.studyRepository.addedAtInList(listId),
                isActive = app.studyRepository.activeListId() == listId,
                deckSize = app.studyRepository.buildDeck(items).size,
            )
        }
        name = loaded.name
        learning = loaded.learning
        archived = loaded.archived
        cardStates = loaded.cardStates
        mastery = loaded.mastery
        addedAt = loaded.addedAt
        isActive = loaded.isActive
        deckSize = loaded.deckSize
        itemsLoaded = true
    }

    /** "Foo archived" for one, "3 items archived" for several. */
    fun describe(verb: String, items: List<ItemSummary>) =
        if (items.size == 1) "${items[0].text} $verb" else "${items.size} items $verb"

    fun archive(items: List<ItemSummary>) {
        if (items.isEmpty()) return
        scope.launch {
            // Each archive keeps what it discarded, so Undo puts every schedule back.
            val undos = withContext(Dispatchers.IO) { items.map { app.studyRepository.archive(it.item) } }
            selected = emptySet()
            refresh++
            PracticeWidgetUpdater.refresh(context)
            if (snackbar.snack(describe("archived everywhere", items), action = "Undo")) {
                withContext(Dispatchers.IO) { undos.forEach { app.studyRepository.undoArchive(it) } }
                refresh++
                PracticeWidgetUpdater.refresh(context)
            }
        }
    }

    fun remove(items: List<ItemSummary>) {
        if (items.isEmpty()) return
        val filedAt = addedAt
        scope.launch {
            withContext(Dispatchers.IO) {
                for (i in items) app.studyRepository.removeFromList(listId, i.item.itemId)
            }
            selected = emptySet()
            refresh++
            PracticeWidgetUpdater.refresh(context)
            if (snackbar.snack(describe("removed from this list", items), action = "Undo")) {
                withContext(Dispatchers.IO) {
                    for (i in items) {
                        app.studyRepository.addToList(listId, i.item, filedAt[i.item.itemId] ?: System.currentTimeMillis())
                    }
                }
                refresh++
                PracticeWidgetUpdater.refresh(context)
            }
        }
    }

    fun copyForLesson(items: List<ItemSummary>) {
        val count = minOf(items.size, LESSON_EXPORT_WORDS)
        clipboard.setText(AnnotatedString(lessonPrompt(items)))
        scope.launch {
            snackbar.snack("${if (count == 1) "1 word" else "$count words"} copied, to paste into an AI chat")
        }
    }

    val sortedLearning = when (sort) {
        ListSort.RECENT -> learning.sortedByDescending { addedAt[it.item.itemId] ?: 0L }
        ListSort.OLDEST -> learning.sortedBy { addedAt[it.item.itemId] ?: 0L }
        ListSort.MISSED_PCT -> learning.sortedByDescending { missedPercent(cardStates[it.item.itemId]) }
        ListSort.MISSED_COUNT -> learning.sortedByDescending { cardStates[it.item.itemId]?.lapses ?: 0 }
    }

    // Suggestions only: archiving stays the user's own swipe (see Mastery.kt for what "ready"
    // has to mean, and why one correct answer never gets a card here).
    val readyCount = learning.count { mastery[it.item.itemId]?.level == MasteryLevel.RETIRE_READY }
    val showReadyOnly = readyOnly && readyCount > 0
    val shownLearning = if (showReadyOnly) {
        sortedLearning.filter { mastery[it.item.itemId]?.level == MasteryLevel.RETIRE_READY }
    } else {
        sortedLearning
    }

    // Act only on rows actually on screen: a selection made before flipping the "ready"
    // filter or collapsing Archived must not quietly carry hidden rows into a bulk remove.
    val shownArchived = if (showArchived) archived else emptyList()
    val selectedLearning = shownLearning.filter { it.item.itemId in selected }
    val selectedArchived = shownArchived.filter { it.item.itemId in selected }
    val selectedCount = selectedLearning.size + selectedArchived.size
    val allShownSelected = selectedCount == shownLearning.size + shownArchived.size

    fun toggle(summary: ItemSummary) {
        val id = summary.item.itemId
        selected = if (id in selected) selected - id else selected + id
    }

    InkScreen(
        snackbar = snackbar,
        header = {
            if (editing) {
                Row(Modifier.fillMaxWidth().heightIn(min = 42.dp).padding(start = 2.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(R.drawable.ic_x, "Done editing", { editing = false; selected = emptySet() })
                    Text("$selectedCount selected", Modifier.weight(1f), style = Type.page, maxLines = 1)
                    InkButton(
                        if (allShownSelected && selectedCount > 0) "None" else "All",
                        {
                            selected = if (allShownSelected) emptySet()
                            else (shownLearning + shownArchived).map { it.item.itemId }.toSet()
                        },
                        height = 36.dp, onClickLabel = "Select all or none",
                    )
                }
            } else {
                ScreenHeader(name.ifBlank { "List" }, onBack) {
                    InkButton(
                        "Study $deckSize", { onPractice(DeckSource.UserList(listId, name)) },
                        primary = true, enabled = deckSize > 0, height = 36.dp,
                    )
                    Box {
                        IconAction(R.drawable.ic_ellipsis_vertical, "List options", { menuOpen = true })
                        InkMenu(menuOpen, { menuOpen = false }) {
                            fun pick(action: () -> Unit): () -> Unit = { menuOpen = false; action() }
                            InkMenuItem("Edit", pick { editing = true }, R.drawable.ic_check, enabled = learning.isNotEmpty() || archived.isNotEmpty())
                            InkMenuItem("Copy for a lesson", pick { copyForLesson(shownLearning) }, R.drawable.ic_copy, enabled = shownLearning.isNotEmpty())
                            InkMenuItem("Rename", pick { renaming = true }, R.drawable.ic_pencil)
                            InkMenuItem(
                                if (isActive) "Stop using as the active list" else "Make this the active list",
                                pick {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { app.studyRepository.setActiveListId(if (isActive) null else listId) }
                                        refresh++
                                        PracticeWidgetUpdater.refresh(context)
                                    }
                                },
                                R.drawable.ic_badge_check,
                            )
                            InkMenuItem("Delete list", pick { confirmDelete = true }, R.drawable.ic_trash_2)
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (editing) {
                BulkBar {
                    // Archive is meaningless for a row already archived, so it counts (and
                    // enables on) only the studying part of the selection.
                    BulkButton(ArchiveAction, "Archive", selectedLearning.size) { archive(selectedLearning) }
                    BulkButton(RemoveAction, "Remove", selectedCount) { remove(selectedLearning + selectedArchived) }
                    BulkButton(CopyAction, "Copy", selectedCount) { copyForLesson(selectedLearning + selectedArchived) }
                }
            }
        },
    ) {
        if (!itemsLoaded) {
            Loading()
            return@InkScreen
        }
        if (learning.isEmpty() && archived.isEmpty()) {
            StateRow(
                R.drawable.ic_list, "Nothing in ${name.ifBlank { "this list" }}",
                Modifier.padding(10.dp), caption = "words are added from the Dictionary, a lesson or your photos",
            )
            return@InkScreen
        }
        LazyColumn(Modifier.fillMaxSize()) {
            item(key = "summary") {
                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Figure(learning.size, "studying")
                        if (readyCount > 0) {
                            Figure(
                                readyCount, "ready", Ink.colors.ok,
                                Modifier.heightIn(min = 40.dp).toggleable(showReadyOnly, role = Role.Switch) { readyOnly = it },
                                underlined = showReadyOnly,
                            )
                        }
                        Figure(archived.size, "archived")
                    }
                    Box {
                        ChoiceText(sort.label, { sortMenuOpen = true }, "Sort")
                        InkMenu(sortMenuOpen, { sortMenuOpen = false }) {
                            for (option in ListSort.entries) {
                                InkMenuItem(option.label, { sort = option; sortMenuOpen = false }, selected = option == sort)
                            }
                        }
                    }
                }
            }
            if (shownLearning.any { (cardStates[it.item.itemId]?.reviews ?: 0) > 0 }) {
                item(key = "columns") {
                    Row(Modifier.fillMaxWidth().topRule().heightIn(min = 24.dp).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        Text("knew, missed", style = Type.caption, color = Ink.colors.muted)
                        Text("missed %", Modifier.padding(start = 14.dp), style = Type.caption, color = Ink.colors.muted)
                    }
                }
            }
            val mostReviews = shownLearning.maxOfOrNull { cardStates[it.item.itemId]?.reviews ?: 0 } ?: 0
            items(shownLearning, key = { it.item.itemId }) { summary ->
                val id = summary.item.itemId
                StudyingRow(
                    summary, cardStates[id], mastery[id], mostReviews,
                    editing = editing, chosen = id in selected,
                    onClick = { if (editing) toggle(summary) else onOpenItem(summary.item) },
                )
            }
            if (archived.isNotEmpty()) {
                item(key = "archived") {
                    Row(
                        Modifier.fillMaxWidth().topRule()
                            .clickable(role = Role.Button, onClickLabel = if (showArchived) "Collapse" else "Expand") { showArchived = !showArchived }
                            .semantics { stateDescription = if (showArchived) "Expanded" else "Collapsed" }
                            .heightIn(min = 42.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Archived ${archived.size}", Modifier.weight(1f), style = Type.section)
                        LineIcon(if (showArchived) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down, null, 16.dp, Ink.colors.muted)
                    }
                }
                if (showArchived) {
                    items(archived, key = { "archived-${it.item.itemId}" }) { summary ->
                        StudyingRow(
                            summary, null, null, 0,
                            editing = editing, chosen = summary.item.itemId in selected, archived = true,
                            onClick = { if (editing) toggle(summary) else onOpenItem(summary.item) },
                        )
                    }
                }
            }
        }
    }

    if (renaming) {
        ListNameDialog("Rename list", "Rename", initial = name, onDismiss = { renaming = false }) { newName ->
            scope.launch {
                withContext(Dispatchers.IO) { app.studyRepository.renameList(listId, newName) }
                renaming = false
                refresh++
            }
        }
    }
    if (confirmDelete) {
        DeleteListDialog(name, onDismiss = { confirmDelete = false }) {
            scope.launch {
                withContext(Dispatchers.IO) { app.studyRepository.deleteList(listId) }
                confirmDelete = false
                PracticeWidgetUpdater.refresh(context)
                onBack()
            }
        }
    }
}

private val CopyAction = SwipeAction("Copy", R.drawable.ic_copy, SwipeAction.Tone.PLAIN)

@Composable
private fun Figure(n: Int, label: String, color: Color? = null, modifier: Modifier = Modifier, underlined: Boolean = false) {
    Row(modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        val decoration = if (underlined) TextDecoration.Underline else null
        Text("$n", style = Type.sans(13, 17, FontWeight.Bold), color = color ?: Ink.colors.ink, textDecoration = decoration)
        Text(label, style = Type.body, color = color ?: Ink.colors.muted, textDecoration = decoration)
    }
}

@Composable
private fun StudyingRow(
    summary: ItemSummary,
    card: CardState?,
    mastery: Mastery?,
    mostReviews: Int,
    editing: Boolean,
    chosen: Boolean,
    onClick: () -> Unit,
    archived: Boolean = false,
) {
    val colors = Ink.colors
    Row(
        Modifier.fillMaxWidth().topRule()
            .then(if (chosen && editing) Modifier.background(colors.accentSoft) else Modifier)
            .then(if (editing) Modifier.checkable(chosen, onToggle = onClick) else Modifier.clickable(onClick = onClick))
            .heightIn(min = 43.dp).padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (editing) CheckMark(chosen)
        Row(
            Modifier.weight(1f).alpha(if (archived) 0.6f else 1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Hanzi(summary.text, if (summary.item.isWord) 22 else 28, Modifier.widthIn(max = 130.dp))
                summary.secondaryText?.let { Hanzi(it, 14, color = colors.muted) }
            }
            Column(Modifier.weight(1f)) {
                summary.pinyin?.let { Pinyin(it, 16) }
                summary.gloss?.let { Text(it, style = Type.caption, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        when {
            archived -> LineIcon(R.drawable.ic_check, "Archived", 16.dp, colors.faint)
            else -> Column(horizontalAlignment = Alignment.End) {
                Record(card, mostReviews)
                MasteryTag(mastery)
            }
        }
    }
}

/**
 * Knew and missed, as counts, a bar as long as the card has been reviewed, and the missed share:
 * the signal for which words are safe to archive and which are still shaky. Blank until graded.
 */
@Composable
private fun Record(card: CardState?, mostReviews: Int) {
    if (card == null || card.reviews == 0) return
    val colors = Ink.colors
    val missed = missedPercent(card)
    Row(
        Modifier.clearAndSetSemantics { contentDescription = "knew ${card.recalled}, missed ${card.lapses}, $missed% missed" },
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${card.recalled}", style = Type.caption)
        Row(Modifier.width((BAR_LONGEST * card.reviews.coerceAtMost(REVIEWS_AT_LONGEST) / mostReviews.coerceIn(1, REVIEWS_AT_LONGEST)).coerceAtLeast(6.dp)).height(8.dp).clip(CircleShape)) {
            if (card.recalled > 0) Box(Modifier.weight(card.recalled.toFloat()).fillMaxHeight().background(colors.ok))
            if (card.lapses > 0) Box(Modifier.weight(card.lapses.toFloat()).fillMaxHeight().background(colors.meaning))
        }
        Text("${card.lapses}", style = Type.caption)
        Text(
            "$missed%", Modifier.widthIn(min = 44.dp), style = Type.sans(14, 18, FontWeight.Bold), textAlign = TextAlign.End,
            color = if (missed > 45) colors.meaning else if (missed > 20) colors.warn else colors.muted,
        )
    }
}

private val BAR_LONGEST = 76.dp

/** One card reviewed far more than the rest would otherwise shrink every other bar to a dot. */
private const val REVIEWS_AT_LONGEST = 25

/** A one-word verdict from [masteryOf][com.hanzidictionary.core.masteryOf]: ready to archive,
 * merely learned, or a card that keeps getting missed. Silent for everything unremarkable. */
@Composable
private fun MasteryTag(m: Mastery?) {
    val (label, color) = when {
        m == null -> return
        m.level == MasteryLevel.RETIRE_READY -> "ready" to Ink.colors.ok
        m.level == MasteryLevel.LEARNED -> "learned" to Ink.colors.muted
        m.struggling -> "struggling" to Ink.colors.meaning
        else -> return
    }
    Text(label, style = Type.small, color = color)
}
