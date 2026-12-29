package com.hanzidictionary.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.FinalCheckCard
import com.hanzidictionary.core.FinalCheckKind
import com.hanzidictionary.core.FinalCheckSwipe
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.ItemSummary
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.masterySummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Same grammar as practice: right affirms, left is the negative, up moves on. The words
// differ because a pass here archives a candidate and leaves an archived item where it is.
private val ArchiveSwipe = SwipeAction("Archive", R.drawable.ic_archive, SwipeAction.Tone.GOOD)
private val StillKnowSwipe = SwipeAction("Still know", R.drawable.ic_check, SwipeAction.Tone.GOOD)
private val BackToStudySwipe = SwipeAction("Back to study", R.drawable.ic_undo_2, SwipeAction.Tone.BAD)

private data class CheckCard(
    val kind: FinalCheckKind,
    val item: StudyItem,
    val summary: ItemSummary,
    val evidence: String?,
)

/**
 * Final check: one sitting of retirement candidates, then a few archived items.
 * A whole-screen overlay, like new-word triage — not a tab.
 *
 * The card starts face-down, the way a practice card does. The role and the mastery
 * line stay visible either way, because they say what the swipe will do, not the answer.
 */
@Composable
fun FinalCheckScreen(
    repository: HanziRepository,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    BackHandler(onBack = onDone)

    var loaded by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf<List<CheckCard>>(emptyList()) }
    var index by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    var archived by remember { mutableIntStateOf(0) }
    var returned by remember { mutableIntStateOf(0) }
    var passed by remember { mutableIntStateOf(0) }

    // One write at a time. Two swipes otherwise interleave on the single user database.
    val writes = remember { Mutex() }

    LaunchedEffect(Unit) {
        queue = withContext(Dispatchers.IO) {
            val session = app.studyRepository.finalCheckSession()
            val summaries = repository.itemSummaries(session.map { it.item }).associateBy { it.item.itemId }
            session.map { it.toCheckCard(summaries) }
        }
        loaded = true
    }

    val current = queue.getOrNull(index)
    val finished = loaded && current == null

    fun answer(swipe: FinalCheckSwipe) {
        val card = current ?: return
        when {
            card.kind == FinalCheckKind.CANDIDATE && swipe == FinalCheckSwipe.PASS -> archived++
            card.kind == FinalCheckKind.AUDIT && swipe == FinalCheckSwipe.MISS -> returned++
            card.kind == FinalCheckKind.AUDIT && swipe == FinalCheckSwipe.PASS -> passed++
        }
        index++
        revealed = false
        val label = card.summary.text
        scope.launch {
            val undo = writes.withLock {
                withContext(Dispatchers.IO) {
                    app.studyRepository.answerFinalCheck(card.item, card.kind, swipe)
                }
            }
            if (swipe != FinalCheckSwipe.SKIP) PracticeWidgetUpdater.refresh(context)
            if (undo == null) return@launch
            val message = if (card.kind == FinalCheckKind.CANDIDATE) {
                "$label archived everywhere"
            } else {
                "$label is back in study"
            }
            if (snackbar.snack(message, action = "Undo")) {
                writes.withLock {
                    withContext(Dispatchers.IO) { app.studyRepository.undoFinalCheck(undo) }
                }
                PracticeWidgetUpdater.refresh(context)
                when (card.kind) {
                    FinalCheckKind.CANDIDATE -> archived = (archived - 1).coerceAtLeast(0)
                    FinalCheckKind.AUDIT -> returned = (returned - 1).coerceAtLeast(0)
                }
            }
        }
    }

    val outlines = LocalOutlines.current
    LaunchedEffect(queue, index) {
        val next = queue.drop(index).take(4).map { it.summary.text }.filter(::isSingleHan)
        withContext(Dispatchers.IO) { next.forEach(outlines::load) }
    }
    val candidate = current?.kind == FinalCheckKind.CANDIDATE
    InkScreen(
        snackbar = snackbar,
        header = {
            ScreenHeader(if (current == null || candidate) "Final check" else "From the archive", onDone) {
                if (current != null) HeaderNote("${index + 1} of ${queue.size}")
            }
        },
        bottomBar = {
            if (current != null) {
                VerdictButtons(
                    if (candidate) "Didn't know" else "Back to study", { answer(FinalCheckSwipe.MISS) },
                    { answer(FinalCheckSwipe.SKIP) },
                    if (candidate) "Archive" else "Still know", { answer(FinalCheckSwipe.PASS) },
                )
            }
        },
    ) {
        when {
            !loaded -> Loading()
            finished || current == null -> StateRow(
                R.drawable.ic_badge_check,
                if (queue.isEmpty()) "Nothing to check yet" else "Check done, ${queue.size} ${if (queue.size == 1) "word" else "words"}",
                Modifier.padding(10.dp),
                caption = if (queue.isEmpty()) "a word is ready once it has held for long enough"
                else "$archived archived, $returned back to study, $passed still known",
                tint = if (queue.isEmpty()) Ink.colors.muted else Ink.colors.ok,
                action = "Done",
                onAction = onDone,
            )
            else -> SwipeCard(
                key = current.item.itemId,
                rightAction = if (candidate) ArchiveSwipe else StillKnowSwipe,
                leftAction = if (candidate) MissedAction else BackToStudySwipe,
                onSwipeRight = { answer(FinalCheckSwipe.PASS) },
                onSwipeLeft = { answer(FinalCheckSwipe.MISS) },
                upAction = SkipAction,
                onSwipeUp = { answer(FinalCheckSwipe.SKIP) },
                modifier = Modifier.fillMaxSize(),
            ) {
                CheckCard(repository, current.summary, revealed, current.evidence, app.tts) { revealed = !revealed }
            }
        }
    }
}

private fun FinalCheckCard.toCheckCard(summaries: Map<String, ItemSummary>): CheckCard {
    val summary = summaries[item.itemId]
        ?: ItemSummary(item, item.itemId, secondaryText = null, pinyin = null, gloss = null)
    return CheckCard(kind, item, summary, masterySummary(mastery))
}
