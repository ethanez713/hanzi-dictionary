package com.hanzidictionary.app.ui

import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.audio.MandarinTts
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.ComponentRole
import com.hanzidictionary.core.DeckEntry
import com.hanzidictionary.core.DeckSource
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.ItemSummary
import com.hanzidictionary.core.LookupEntry
import com.hanzidictionary.core.PracticeState
import com.hanzidictionary.core.Rating
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.StudyList
import com.hanzidictionary.core.deckOpenedAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What was done in this session, held for the life of the process so Undo still works after a look
 * at another tab. [scope] runs the writes, which must finish even when Study is left mid-grade.
 */
class StudyHistory {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    internal var steps by mutableStateOf<List<StudyStep>>(emptyList())
    internal var knew by mutableIntStateOf(0)
    internal var again by mutableIntStateOf(0)
    private var source: DeckSource? = null

    internal fun startFor(deck: DeckSource) {
        if (source != deck) clear()
        source = deck
    }

    fun clear() {
        steps = emptyList()
        knew = 0
        again = 0
    }
}

/** One thing done to a card, kept so the header's Undo can take it back. */
internal class StudyStep(
    val entry: DeckEntry,
    val revealed: Boolean,
    val rating: Rating?,
    /** Reverses the write; false when the card has changed since. Null when nothing was written. */
    val putBack: (suspend () -> Boolean)?,
)

/** The Study tab: one card, how many are left, and nothing else about the schedule. */
@Composable
fun PracticeScreen(
    repository: HanziRepository,
    hskLevels: Map<Int, List<String>>,
    tts: MandarinTts,
    source: DeckSource,
    resumeToken: Int = 0,
    lookupStack: LookupStack,
    onEditList: (Long) -> Unit,
    onAddNewWords: (Int?) -> Unit,
    onFinalCheck: () -> Unit,
    onChooseDeck: (DeckSource) -> Unit,
    onOpenLibrary: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val outlines = LocalOutlines.current

    var state by remember { mutableStateOf(PracticeState(emptyList())) }
    var summaries by remember { mutableStateOf<Map<String, ItemSummary>>(emptyMap()) }
    var loaded by remember { mutableStateOf(false) }
    var back by remember { mutableStateOf<CardBack?>(null) }
    // Judged against all the lists, not just the one on screen: the question is whether the
    // whole deck is running dry. 0 while there is plenty coming up.
    var newWordsWanted by remember { mutableIntStateOf(0) }
    var finalCheckReady by remember { mutableIntStateOf(0) }
    val history = app.studyHistory

    // "Keep going" after a finished session deals a fresh deck from the same source.
    var reloadDeck by remember { mutableIntStateOf(0) }

    var dealtFrom by remember { mutableStateOf<DeckSource?>(null) }
    // The newest write still under way; a deck read before it lands is out of date.
    var lastWrite by remember { mutableStateOf<Job?>(null) }

    suspend fun readDeck(): Pair<List<DeckEntry>, Map<String, ItemSummary>> {
        lastWrite?.join()
        return withContext(Dispatchers.IO) {
            val candidates = resolveCandidates(app, repository, hskLevels, source)
            val deck = app.studyRepository.buildDeck(candidates)
            val sums = repository.itemSummaries(deck.map { it.item }).associateBy { it.item.itemId }
            deck.filter { it.item.itemId in sums } to sums
        }
    }

    LaunchedEffect(source, resumeToken, reloadDeck) {
        // Coming back to a session under way refreshes it behind the card on screen; only a
        // different or finished deck shows the loading state.
        val underWay = loaded && dealtFrom == source && state.current != null
        if (!underWay) loaded = false
        var dealtBefore = state.dealt
        var deck = readDeck()
        while (underWay && state.dealt != dealtBefore) {
            dealtBefore = state.dealt
            deck = readDeck()
        }
        val (entries, found) = deck
        val pin = app.practiceCardPin
        state = if (underWay) state.refreshed(entries, pin) else deckOpenedAt(entries, pin)
        summaries = found
        history.startFor(source)
        dealtFrom = source
        val (wanted, ready) = withContext(Dispatchers.IO) {
            app.studyRepository.newWordsWanted() to app.studyRepository.finalCheckStatus().eligible
        }
        newWordsWanted = wanted
        finalCheckReady = ready
        loaded = true
    }

    val current = state.current
    LaunchedEffect(current?.item) {
        // Cleared first, or a card that opens already revealed (a widget or reminder pin) shows
        // the previous card's answer under its own character until this lands.
        back = null
        back = current?.let { entry ->
            withContext(Dispatchers.IO) {
                loadBack(repository, entry.item).also { loaded ->
                    loaded?.components?.take(SHOWN_PARTS)?.forEach { outlines.load(it.char) }
                }
            }
        }
    }
    LaunchedEffect(state.deck, state.index) {
        // The next cards' strokes, so a deal never shows an empty frame first.
        val next = state.deck.drop(state.index).take(4).mapNotNull { summaries[it.item.itemId]?.text }.filter(::isSingleHan)
        withContext(Dispatchers.IO) { next.forEach(outlines::load) }
    }
    LaunchedEffect(loaded, state.pin) {
        if (loaded) app.practiceCardPin = state.pin
    }

    // How long this card sat face-down before the reveal tap. Recorded with the grade as
    // reveal_ms (see 3.sqm) for later analysis; null when the card was resumed already
    // revealed or the reveal was never tapped, since neither measures recall effort.
    var shownAt by remember { mutableLongStateOf(0L) }
    var revealMs by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(current?.item?.itemId, state.dealt) {
        shownAt = SystemClock.elapsedRealtime()
        revealMs = null
    }

    fun grade(rating: Rating) {
        val entry = state.current ?: return
        // A gap this long means the app was backgrounded mid-card, not that recall took minutes.
        val reveal = revealMs?.takeIf { it <= REVEAL_MS_CAP }
        val write = history.scope.async(Dispatchers.IO) {
            app.studyRepository.gradeUndoably(entry.item, rating, revealMs = reveal)
        }
        lastWrite = write
        history.steps += StudyStep(entry, state.revealed, rating) { app.studyRepository.undoGrade(write.await()) }
        if (rating == Rating.AGAIN) history.again++ else history.knew++
        state = state.advance(requeue = rating == Rating.AGAIN)
        scope.launch {
            write.await()
            PracticeWidgetUpdater.refresh(context)
        }
    }

    fun skip() {
        val entry = state.current ?: return
        history.steps += StudyStep(entry, state.revealed, rating = null, putBack = null)
        state = state.advance(requeue = true)
    }

    fun undo(step: StudyStep) {
        if (step !in history.steps) return
        history.steps -= step
        lastWrite = scope.launch {
            val reversed = withContext(Dispatchers.IO) { step.putBack?.invoke() ?: true }
            val label = summaries[step.entry.item.itemId]?.text.orEmpty()
            if (!reversed) {
                scope.launch { snackbar.snack("$label was graded again elsewhere") }
                return@launch
            }
            when (step.rating) {
                Rating.AGAIN -> history.again = (history.again - 1).coerceAtLeast(0)
                null -> {}
                else -> history.knew = (history.knew - 1).coerceAtLeast(0)
            }
            if (dealtFrom == source) state = state.restored(step.entry, step.revealed)
            if (step.putBack != null) PracticeWidgetUpdater.refresh(context)
        }
    }

    fun archive() {
        val entry = state.current ?: return
        val label = summaries[entry.item.itemId]?.text ?: entry.item.itemId
        val write = history.scope.async(Dispatchers.IO) { app.studyRepository.archive(entry.item) }
        lastWrite = write
        val step = StudyStep(entry, state.revealed, rating = null) {
            app.studyRepository.undoArchive(write.await())
            true
        }
        history.steps += step
        state = state.advance(requeue = false)
        scope.launch {
            write.await()
            PracticeWidgetUpdater.refresh(context)
            if (snackbar.snack("$label archived everywhere", action = "Undo")) undo(step)
        }
    }

    val entry = state.current
    val summary = entry?.let { summaries[it.item.itemId] }
    InkScreen(
        snackbar = snackbar,
        insetBottom = false,
        header = {
            StudyHeader(
                source = source,
                left = state.deck.size.takeIf { loaded && app.settings.showCardsLeft && it > 0 },
                canUndo = history.steps.isNotEmpty(),
                onUndo = { history.steps.lastOrNull()?.let(::undo) },
                onChooseDeck = onChooseDeck,
                onOpenLibrary = onOpenLibrary,
                newWordsWanted = newWordsWanted,
                finalCheckReady = finalCheckReady,
                cardText = summary?.text.takeIf { loaded },
                onAddNewWords = { onAddNewWords(if (newWordsWanted > 0) null else app.settings.newWordsPerBatch) },
                onFinalCheck = onFinalCheck,
                onEditList = (source as? DeckSource.UserList)?.let { { onEditList(it.listId) } },
                onArchive = ::archive,
            )
        },
        bottomBar = {
            if (loaded && entry != null && app.settings.showAnswerButtons) {
                AnswerButtons({ grade(Rating.AGAIN) }, ::skip, { grade(Rating.GOOD) })
            }
        },
    ) {
        when {
            !loaded -> Loading()
            entry == null -> Column(Modifier.padding(10.dp)) {
                if (state.finished) {
                    SessionDone(history.knew, history.again) {
                        history.clear()
                        reloadDeck++
                    }
                } else {
                    EmptyDeck(source, onOpenLibrary) {
                        onAddNewWords(if (newWordsWanted > 0) null else app.settings.newWordsPerBatch)
                    }
                }
            }
            else -> SwipeCard(
                key = entry.item.itemId to state.dealt,
                rightAction = KnewAction,
                leftAction = MissedAction,
                onSwipeRight = { grade(Rating.GOOD) },
                onSwipeLeft = { grade(Rating.AGAIN) },
                upAction = SkipAction,
                onSwipeUp = ::skip,
                modifier = Modifier.fillMaxSize(),
            ) {
                PracticeCard(
                    cardKey = entry.item.itemId to state.dealt,
                    summary = summary,
                    back = back,
                    showAnswer = state.revealed,
                    tts = tts,
                    onReveal = {
                        if (!state.revealed) revealMs = SystemClock.elapsedRealtime() - shownAt
                        state = state.reveal()
                    },
                    onOpenFull = {
                        val label = summary?.text ?: entry.item.itemId
                        lookupStack.suspendedCardText = label
                        lookupStack.push(
                            if (entry.item.isWord) LookupEntry(wordId = entry.item.itemId, displayText = label)
                            else LookupEntry(glyphId = entry.item.itemId, displayText = label),
                        )
                    },
                    modifier = Modifier.fillMaxSize()
                        .padding(start = 10.dp, end = 10.dp, bottom = if (app.settings.showAnswerButtons) 0.dp else 10.dp),
                )
            }
        }
    }
}

/** Longest face-down time worth recording; beyond it the app was almost certainly backgrounded. */
private const val REVEAL_MS_CAP = 120_000L

@Composable
private fun StudyHeader(
    source: DeckSource,
    left: Int?,
    canUndo: Boolean,
    onUndo: () -> Unit,
    onChooseDeck: (DeckSource) -> Unit,
    onOpenLibrary: () -> Unit,
    newWordsWanted: Int,
    finalCheckReady: Int,
    cardText: String?,
    onAddNewWords: () -> Unit,
    onFinalCheck: () -> Unit,
    onEditList: (() -> Unit)?,
    onArchive: () -> Unit,
) {
    val settings = (LocalContext.current.applicationContext as HanziApp).settings
    var menuOpen by remember { mutableStateOf(false) }
    val suggestions = newWordsWanted > 0 || finalCheckReady > 0
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { DeckPicker(source, onChooseDeck, onOpenLibrary) }
        left?.let { Text("$it left", Modifier.padding(horizontal = 4.dp), style = Type.rowStrong, maxLines = 1) }
        IconAction(R.drawable.ic_undo_2, "Undo", onUndo, enabled = canUndo)
        Box {
            IconAction(
                R.drawable.ic_ellipsis_vertical,
                if (suggestions) "Study menu, has suggestions" else "Study menu",
                { menuOpen = true },
            )
            if (suggestions) Dot(Ink.colors.accent, Modifier.align(Alignment.TopEnd).padding(5.dp))
            InkMenu(menuOpen, { menuOpen = false }) {
                fun pick(action: () -> Unit): () -> Unit = { menuOpen = false; action() }
                InkMenuItem(
                    if (newWordsWanted > 0) "Add up to $newWordsWanted new words" else "Add new words",
                    pick(onAddNewWords), R.drawable.ic_plus,
                )
                InkMenuItem(
                    when (finalCheckReady) {
                        0 -> "Final check"
                        1 -> "Final check, 1 word"
                        else -> "Final check, $finalCheckReady words"
                    },
                    pick(onFinalCheck), R.drawable.ic_badge_check,
                )
                onEditList?.let { InkMenuItem("Edit this list", pick(it), R.drawable.ic_list) }
                cardText?.let { InkMenuItem("Archive $it, I know it", pick(onArchive), R.drawable.ic_archive) }
                val shown = settings.showAnswerButtons
                InkMenuItem(
                    if (shown) "Hide the answer buttons" else "Show the answer buttons",
                    pick { settings.updateShowAnswerButtons(!shown) },
                    if (shown) R.drawable.ic_eye_off else R.drawable.ic_eye,
                )
            }
        }
    }
}

@Composable
private fun DeckPicker(source: DeckSource, onChoose: (DeckSource) -> Unit, onOpenLibrary: () -> Unit) {
    val app = LocalContext.current.applicationContext as HanziApp
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.heightIn(min = 44.dp).clickable(role = Role.DropdownList, onClickLabel = "Choose a deck") { open = true }
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(withCjk(sourceLabel(source)), Modifier.weight(1f, fill = false), style = Type.screen, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LineIcon(R.drawable.ic_chevron_down, null, 17.dp, Ink.colors.muted)
    }
    InkMenu(open, { open = false }) {
        val lists by produceState<List<StudyList>>(emptyList()) {
            value = withContext(Dispatchers.IO) { app.studyRepository.lists() }
        }
        val decks = lists.map { DeckSource.UserList(it.id, it.name) } + DeckSource.Everything
        for (deck in if (source in decks) decks else listOf(source) + decks) {
            InkMenuItem(sourceLabel(deck), { open = false; onChoose(deck) }, selected = deck == source)
        }
        InkMenuItem("More in Library", { open = false; onOpenLibrary() }, R.drawable.ic_chevron_right)
    }
}

@Composable
private fun AnswerButtons(onAgain: () -> Unit, onSkip: () -> Unit, onKnew: () -> Unit) {
    val colors = Ink.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AnswerButton("Again", R.drawable.ic_arrow_left, true, colors.meaning, colors.meaningSoft, colors.meaning, Modifier.weight(1f), onAgain)
        AnswerButton("Skip", R.drawable.ic_arrow_up, true, colors.ink, Color.Transparent, colors.line, Modifier.width(98.dp), onSkip)
        AnswerButton("Knew", R.drawable.ic_arrow_right, false, colors.ok, colors.okSoft, colors.ok, Modifier.weight(1f), onKnew)
    }
}

/** The arrow is the direction the same swipe goes. */
@Composable
internal fun AnswerButton(
    text: String,
    @DrawableRes arrow: Int,
    arrowFirst: Boolean,
    tint: Color,
    fill: Color,
    outline: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxHeight().heightIn(min = 52.dp).clip(PanelShape).background(fill).border(1.dp, outline, PanelShape)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (arrowFirst) LineIcon(arrow, null, 16.dp, tint)
        Text(text, Modifier.weight(1f, fill = false), style = Type.sans(16, 20, FontWeight.Bold), color = tint, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!arrowFirst) LineIcon(arrow, null, 16.dp, tint)
    }
}

@Composable
private fun SessionDone(knew: Int, again: Int, onKeepGoing: () -> Unit) {
    val answered = knew + again
    StateRow(
        R.drawable.ic_circle_check,
        when (answered) {
            0 -> "Session done"
            1 -> "Session done, 1 answer"
            else -> "Session done, $answered answers"
        },
        caption = if (answered > 0) "$knew knew, $again again" else null,
        tint = Ink.colors.ok,
        action = "Keep going",
        onAction = onKeepGoing,
    )
}

@Composable
private fun EmptyDeck(source: DeckSource, onOpenLibrary: () -> Unit, onAddWords: () -> Unit) {
    val ownList = source is DeckSource.UserList || source is DeckSource.Everything
    StateRow(
        R.drawable.ic_layers,
        if (source is DeckSource.Everything) "Nothing to study" else "Nothing in ${sourceLabel(source)}",
        caption = when (source) {
            is DeckSource.Encountered -> "looked up or found in photos, not in a list"
            is DeckSource.Hsk, is DeckSource.Series -> "every character is archived"
            is DeckSource.UserList -> "empty, or everything in it is archived"
            is DeckSource.Everything -> "no words in any list"
        },
        action = if (ownList) "Add words" else "Library",
        onAction = if (ownList) onAddWords else onOpenLibrary,
    )
}

internal fun sourceLabel(source: DeckSource): String = when (source) {
    is DeckSource.Everything -> "Everything"
    is DeckSource.UserList -> source.name.ifBlank { "List" }
    is DeckSource.Encountered -> "Encountered"
    is DeckSource.Hsk -> hskLabel(source.level)
    is DeckSource.Series -> when (source.side) {
        ComponentRole.SOUND -> "${source.componentId} sound series"
        ComponentRole.MEANING -> "${source.componentId} meaning family"
        null -> "${source.componentId} family"
    }
}

internal fun hskLabel(level: Int) = if (level == 7) "HSK 7-9" else "HSK $level"

internal fun resolveCandidates(
    app: HanziApp,
    repository: HanziRepository,
    hskLevels: Map<Int, List<String>>,
    source: DeckSource,
): List<StudyItem> = when (source) {
    is DeckSource.Everything -> app.studyRepository.allListItems()
    is DeckSource.UserList -> app.studyRepository.itemsInList(source.listId)
    is DeckSource.Encountered -> app.userRepository.practiceQueue().map { StudyItem.character(it) }
    is DeckSource.Hsk ->
        repository.sortByFrequency(hskLevels[source.level].orEmpty()).map { StudyItem.character(it) }
    is DeckSource.Series -> {
        val family = repository.componentFamily(source.componentId, null)
        val groups = when (source.side) {
            ComponentRole.SOUND -> family.sound
            ComponentRole.MEANING -> family.meaning
            null -> family.sound + family.meaning
        }
        groups.flatMap { it.members }.map { it.glyphId }.distinct().map { StudyItem.character(it) }
    }
}
