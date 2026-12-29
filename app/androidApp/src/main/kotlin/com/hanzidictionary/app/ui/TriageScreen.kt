package com.hanzidictionary.app.ui

import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.ItemSummary
import com.hanzidictionary.core.TriageVerdict
import com.hanzidictionary.core.charOfGlyphId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Same grammar as everywhere else — right affirms, left is the negative, up moves on — worded
// for what is being asked here. "Know" is a claim, not a grade: see StudyRepository.triage.
private val KnowAction = SwipeAction("I know it", R.drawable.ic_check, SwipeAction.Tone.GOOD)
private val DontKnowAction = SwipeAction("Add to deck", R.drawable.ic_plus, SwipeAction.Tone.BAD)

/** Extra candidates fetched beyond what is still wanted, so a few skips don't run the queue
 * dry. Known words don't count toward the target either, so the queue refills when it runs low. */
private const val SKIP_BUFFER = 12

/** Cards left in the queue when the next batch is fetched. */
private const val REFILL_AT = 2

/**
 * New-word triage: the app shows a character from your photos, or else an HSK word you
 * haven't met in the app, and you say whether you know it. A whole-screen overlay (not a
 * tab) like Settings and the list editor.
 *
 * Photos lead because those characters have already shown up in the user's life; the HSK
 * list fills whatever the photos don't. The Study menu suggests a sitting while the
 * deck is thin (`newWordGap`), and opens the same sitting any other time. A null [batch] asks the gate how many to add, and a number is the batch from
 * Settings. It stops once that many are added to the deck — a bounded sitting, not a binge.
 * "Know" archives the word without adding it (the archive spot-check tests the claim later),
 * "don't know" adds it as a plain new card, and up skips it for a while.
 */
@Composable
fun TriageScreen(
    repository: HanziRepository,
    batch: Int?,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onDone)

    var loaded by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf<List<ItemSummary>>(emptyList()) }
    var fromPhotos by remember { mutableStateOf<Set<String>>(emptySet()) }
    var target by remember { mutableIntStateOf(0) }
    var index by remember { mutableIntStateOf(0) }
    var added by remember { mutableIntStateOf(0) }
    var known by remember { mutableIntStateOf(0) }
    var exhausted by remember { mutableStateOf(false) }
    var refilling by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }

    // Answers are written one at a time: the first one may have to create the default list, and
    // two swipes racing to do that would leave two of them.
    val writes = remember { Mutex() }

    // The pack includes characters the bundled Noto font has no glyph for; they'd render as
    // tofu boxes. Same test the photo feed uses, so triage never offers one either.
    val glyphPaint = remember {
        Paint().apply { typeface = ResourcesCompat.getFont(context, R.font.noto_sans_cjk_sc) }
    }

    /** [exclude] holds what is already queued: its answers may not have been written yet. */
    suspend fun fetchCandidates(exclude: Set<String>, quota: Int): Pair<List<ItemSummary>, Set<String>> =
        withContext(Dispatchers.IO) {
            val study = app.studyRepository
            val seen = study.everSeenIds() + study.recentlySkippedIds() + exclude
            // A character already met in a photo is a better suggestion than the next HSK
            // word, so photo finds lead and the word list only fills what's left. Seen-state
            // lives in the other database, so both filters take it as a set.
            val photoIds = app.userRepository.recentPhotoFinds().map { it.glyphId }
            val photos = repository.glyphCandidates(photoIds, seen, quota)
                .filter { glyphPaint.hasGlyph(charOfGlyphId(it.itemId)) }
            val words = if (photos.size < quota) {
                repository.hskWordCandidates(seen + photoIds, quota - photos.size)
            } else {
                emptyList()
            }
            repository.itemSummaries(photos + words) to photos.map { it.itemId }.toSet()
        }

    LaunchedEffect(Unit) {
        // Null is the prompt: the gate is judged at open, not from the count the menu
        // showed. A set batch is the manual add, and it does not ask the gate.
        val want = withContext(Dispatchers.IO) { batch ?: app.studyRepository.newWordsWanted() }
        val quota = want + SKIP_BUFFER
        val (picks, photoSet) = fetchCandidates(emptySet(), quota)
        target = want
        queue = picks
        fromPhotos = photoSet
        exhausted = picks.size < quota
        loaded = true
    }

    LaunchedEffect(index, loaded) {
        if (!loaded || exhausted || refilling || added >= target || queue.size - index > REFILL_AT) {
            return@LaunchedEffect
        }
        refilling = true
        // On the screen's scope: the next swipe changes this effect's key, and a cancelled
        // fetch would leave [refilling] stuck on.
        scope.launch {
            val quota = target - added + SKIP_BUFFER
            val (more, photoSet) = fetchCandidates(queue.mapTo(HashSet()) { it.item.itemId }, quota)
            queue = queue + more
            fromPhotos = fromPhotos + photoSet
            exhausted = more.size < quota
            refilling = false
        }
    }

    val current = queue.getOrNull(index)
    val finished = loaded && (added >= target || (current == null && exhausted && !refilling))

    fun answer(verdict: TriageVerdict) {
        val summary = current ?: return
        when (verdict) {
            TriageVerdict.DONT_KNOW -> added++
            TriageVerdict.KNOW -> known++
            TriageVerdict.SKIP -> {}
        }
        index++
        revealed = false
        scope.launch {
            writes.withLock {
                withContext(Dispatchers.IO) { app.studyRepository.triage(summary.item, verdict) }
            }
            PracticeWidgetUpdater.refresh(context)
        }
    }

    val card = current.takeIf { !finished && loaded }
    val outlines = LocalOutlines.current
    LaunchedEffect(queue, index) {
        val next = queue.drop(index).take(4).map { it.text }.filter(::isSingleHan)
        withContext(Dispatchers.IO) { next.forEach(outlines::load) }
    }
    InkScreen(
        header = {
            ScreenHeader("Add new words", onDone) { if (loaded && target > 0) HeaderNote("$added of $target added") }
        },
        bottomBar = {
            if (card != null) {
                VerdictButtons(
                    "Add to deck", { answer(TriageVerdict.DONT_KNOW) }, { answer(TriageVerdict.SKIP) },
                    "I know it", { answer(TriageVerdict.KNOW) },
                )
            }
        },
    ) {
        when {
            finished -> {
                // Say where the words went: they go to the active list, which is not always the
                // deck that was on screen when "Add new words" was tapped.
                val listName by produceState<String?>(null, added) {
                    value = withContext(Dispatchers.IO) {
                        app.studyRepository.activeListId()?.let { id ->
                            app.studyRepository.lists().firstOrNull { it.id == id }?.name
                        }
                    }
                }
                TriageDone(added, known, outOfWords = current == null && added < target, listName, onDone)
            }
            card == null -> Loading()
            else -> SwipeCard(
                key = card.item.itemId,
                rightAction = KnowAction,
                leftAction = DontKnowAction,
                onSwipeRight = { answer(TriageVerdict.KNOW) },
                onSwipeLeft = { answer(TriageVerdict.DONT_KNOW) },
                upAction = SkipAction,
                onSwipeUp = { answer(TriageVerdict.SKIP) },
                modifier = Modifier.fillMaxSize(),
            ) {
                CheckCard(repository, card, revealed, if (card.item.itemId in fromPhotos) "from your photos" else null, app.tts) { revealed = !revealed }
            }
        }
    }
}

/** The three answers of a check or a triage, arrows matching the swipes. */
@Composable
internal fun VerdictButtons(left: String, onLeft: () -> Unit, onSkip: () -> Unit, right: String, onRight: () -> Unit) {
    val colors = Ink.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AnswerButton(left, R.drawable.ic_arrow_left, true, colors.meaning, colors.meaningSoft, colors.meaning, Modifier.weight(1f), onLeft)
        AnswerButton("Skip", R.drawable.ic_arrow_up, true, colors.ink, Color.Transparent, colors.line, Modifier.width(86.dp), onSkip)
        AnswerButton(right, R.drawable.ic_arrow_right, false, colors.ok, colors.okSoft, colors.ok, Modifier.weight(1f), onRight)
    }
}

@Composable
private fun TriageDone(added: Int, known: Int, outOfWords: Boolean, listName: String?, onDone: () -> Unit) {
    val words = if (added == 1) "1 word" else "$added words"
    StateRow(
        if (added > 0) R.drawable.ic_circle_check else R.drawable.ic_layers,
        when {
            added > 0 -> if (listName != null) "$words added to $listName" else "$words added"
            outOfWords -> "No new words left to offer"
            known > 0 -> "Nothing added"
            else -> "Enough words coming up already"
        },
        Modifier.padding(10.dp),
        caption = listOfNotNull(
            "$known marked as known".takeIf { known > 0 },
            "none left to offer".takeIf { outOfWords && added > 0 },
        ).joinToString(", ").ifEmpty { null },
        tint = if (added > 0) Ink.colors.ok else Ink.colors.muted,
        action = "Study",
        onAction = onDone,
    )
}
