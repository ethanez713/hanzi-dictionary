package com.hanzidictionary.app.ui

import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.produceState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.hanzidictionary.app.audio.MandarinTts
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.ItemSummary
import com.hanzidictionary.core.SentenceExample
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.otherScript

/** The back of a card: everything worth teaching once the answer is out. */
internal data class CardBack(
    val pinyin: String?,
    val senses: List<String>,
    val components: List<CharacterPart>,
    val wordsLabel: String,
    val words: List<BackWord>,
    val sentences: List<SentenceExample>,
    val speakText: String,
    /** The item in the other script (轻 → 輕); empty when both scripts write it alike.
     * [otherIsTraditional] says which script [otherForms] are in. */
    val otherForms: List<String> = emptyList(),
    val otherIsTraditional: Boolean = true,
)

/** One line in the card's word list. */
internal data class BackWord(val text: String, val pinyin: String?, val gloss: String?)

internal suspend fun loadBack(repository: HanziRepository, item: StudyItem): CardBack? =
    if (item.isWord) {
        repository.wordPage(item.itemId)?.let { w ->
            CardBack(
                pinyin = w.pinyin,
                senses = w.senses,
                components = emptyList(),
                wordsLabel = "Made of",
                words = w.chars.filter { it.char in w.simp }.map { BackWord(it.char, w.syllableOf(it.char), it.definition?.let(::shortGloss)) },
                sentences = repository.cardSentences(w.simp),
                speakText = w.simp,
                otherForms = listOfNotNull(w.trad.takeIf { it != w.simp }),
            )
        }
    } else {
        repository.characterPage(item.itemId)?.let { c ->
            val other = otherScript(item.itemId, c.variants)
            CardBack(
                pinyin = c.readings.filter { it.system == "pinyin" }
                    .distinctBy { it.value }
                    .joinToString("  ") { it.value }
                    .ifBlank { null },
                senses = c.modernSenses.ifEmpty { listOfNotNull(c.definition) },
                components = c.breakdown.mapNotNull { b ->
                    b.displayChar?.let { ch ->
                        CharacterPart(
                            ch,
                            b.function,
                            componentLabel(ch, b.pinyin),
                            b.definition?.let(::shortGloss),
                        )
                    }
                },
                wordsLabel = "In words",
                words = repository.wordsForGlyph(item.itemId, CARD_WORDS)
                    .map { BackWord(it.simp, it.pinyin, it.gloss) },
                sentences = repository.cardSentences(c.char),
                speakText = c.char,
                otherForms = other?.forms?.map { it.char }.orEmpty(),
                otherIsTraditional = other?.traditional ?: true,
            )
        }
    }

/** Parts shown on a card and at the head of a character page. */
internal const val SHOWN_PARTS = 4

/** Words to offer on a character card. The revealed side scrolls, so this is a ceiling on
 * how much a common character (的, 一) can pour out, not a target every card reaches. */
internal const val CARD_WORDS = 24L

/** The study card's page: a panel that is opaque, so nothing shows through it during a swipe. */
@Composable
fun Leaf(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = Ink.colors
    Box(
        modifier.clip(PanelShape).background(colors.paper).background(colors.panel).border(1.dp, colors.line, PanelShape),
    ) { content() }
}

/**
 * A card that turns over in place: the character alone on the front, and on the back
 * small in the corner beside its answer. [cardKey] is the deal, so the next card starts from its own front.
 * [note] stays at the foot on both sides.
 */
@Composable
fun FlipLeaf(
    cardKey: Any?,
    text: String?,
    revealed: Boolean,
    onTap: () -> Unit,
    tapLabel: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    answer: @Composable () -> Unit,
    below: @Composable (landed: () -> Boolean) -> Unit = {},
) = key(cardKey) {
    val flip = remember { Animatable(if (revealed) 1f else 0f) }
    // Composing a long list mid-turn drops frames, so both faces are laid out at the deal and the
    // turn only chooses which one to place.
    var landed by remember { mutableStateOf(revealed) }
    LaunchedEffect(revealed) {
        flip.animateTo(if (revealed) 1f else 0f, tween(FLIP_MS))
        landed = revealed
    }
    val quiet = remember { MutableInteractionSource() }
    val showingBack by remember { derivedStateOf { flip.value >= 0.5f } }
    // The back face is drawn from a quarter turn the other way, so it never appears mirrored.
    val turning = Modifier.graphicsLayer {
        val t = flip.value
        rotationY = 180f * if (t < 0.5f) t else t - 1f
        cameraDistance = 16f * density
    }

    Leaf(modifier.then(turning).clickable(quiet, indication = null, onClickLabel = tapLabel, onClick = onTap)) {
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                if (text == null) return@BoxWithConstraints
                val single = isSingleHan(text)
                val frontSize = if (single) min(FRONT_GLYPH, min(maxWidth, maxHeight) * 0.92f) else min(min(maxWidth * 0.94f / text.length, maxHeight * 0.8f), 150.dp)
                val backSize = if (single) BACK_GLYPH else min(BACK_WORD, maxWidth * 0.5f / text.length)
                CardText(text, frontSize, parts = false, Modifier.align(Alignment.Center).placedWhen { !showingBack })
                Column(Modifier.fillMaxSize().placedWhen { showingBack }.verticalScroll(rememberScrollState())) {
                    Row(
                        Modifier.fillMaxWidth().padding(CORNER_X, CORNER_Y),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CardText(text, backSize, parts = true)
                        Box(Modifier.weight(1f)) { answer() }
                    }
                    below { landed }
                }
            }
            note?.let {
                Text(
                    withCjk(it), Modifier.fillMaxWidth().topRule().padding(horizontal = 12.dp, vertical = 8.dp),
                    style = Type.caption, color = Ink.colors.muted, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Measured either way, but drawn, touchable and read aloud only while [shown]. */
private fun Modifier.placedWhen(shown: () -> Boolean) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { if (shown()) placeable.place(0, 0) }
}

private const val FLIP_MS = 320
private val FRONT_GLYPH = 300.dp
private val BACK_GLYPH = 104.dp
private val BACK_WORD = 48.dp
private val CORNER_X = 10.dp
private val CORNER_Y = 8.dp

/** One character in brush strokes, or a word in the font with each character [size] wide. */
@Composable
private fun CardText(text: String, size: Dp, parts: Boolean, modifier: Modifier = Modifier) {
    if (isSingleHan(text)) {
        BrushGlyph(text, size, modifier, parts = parts)
        return
    }
    val fontSize = with(LocalDensity.current) { (size * 0.98f).toSp() }
    Text(
        text, modifier.centredByBaseline(size, size * 0.98f),
        style = cjkStyle(LocalCjk.current, 40).copy(fontSize = fontSize, lineHeight = fontSize * 1.02f),
        maxLines = 1, softWrap = false,
    )
}

/**
 * Makes a line of Chinese [height] tall with its characters in the middle. Fonts disagree about the
 * space above a character, but its middle is always about 0.38 em over the baseline.
 */
private fun Modifier.centredByBaseline(height: Dp, em: Dp) = layout { measurable, _ ->
    val line = measurable.measure(Constraints())
    val tall = height.roundToPx()
    layout(line.width, tall) { line.place(0, tall / 2 + (em * 0.38f).roundToPx() - line[FirstBaseline]) }
}

/** The flashcard. The first tap turns it over, the second opens the full page. */
@Composable
internal fun PracticeCard(
    cardKey: Any?,
    summary: ItemSummary?,
    back: CardBack?,
    showAnswer: Boolean,
    tts: MandarinTts,
    onReveal: () -> Unit,
    onOpenFull: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlipLeaf(
        cardKey = cardKey,
        text = summary?.text,
        revealed = showAnswer,
        onTap = { if (showAnswer) onOpenFull() else onReveal() },
        tapLabel = if (showAnswer) "Open the full page" else "Show the answer",
        modifier = modifier,
        answer = {
            AnswerHead(
                text = back?.speakText ?: summary?.text.orEmpty(),
                pinyin = back?.pinyin ?: summary?.pinyin,
                gloss = null,
                tts = tts,
                note = missingSensesNote(back),
            ) { back?.let { ScriptFormsLine(it.otherIsTraditional, it.otherForms) } }
        },
    ) {
        if (back != null) CardBands(back, tts, landed = it)
    }
}

/**
 * The study card for a sitting that isn't practice (adding new words, the final check). [note]
 * says why the card is here, on both sides; a second tap turns it face down again.
 */
@Composable
internal fun CheckCard(
    repository: HanziRepository,
    summary: ItemSummary,
    revealed: Boolean,
    note: String?,
    tts: MandarinTts,
    onTurn: () -> Unit,
) {
    val outlines = LocalOutlines.current
    val back by produceState<CardBack?>(null, summary.item) {
        value = null
        value = withContext(Dispatchers.IO) {
            loadBack(repository, summary.item).also { back -> back?.components?.take(SHOWN_PARTS)?.forEach { outlines.load(it.char) } }
        }
    }
    FlipLeaf(
        cardKey = summary.item.itemId,
        text = summary.text,
        revealed = revealed,
        onTap = onTurn,
        tapLabel = if (revealed) "Hide the answer" else "Show the answer",
        modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
        note = note,
        answer = { AnswerHead(summary.text, summary.pinyin, gloss = null, tts, note = missingSensesNote(back)) },
        below = { landed -> back?.let { CardBands(it, tts, landed) } },
    )
}

private fun missingSensesNote(back: CardBack?) = if (back?.senses?.isEmpty() == true) "No English gloss" else null

@Composable
private fun CardBands(back: CardBack, tts: MandarinTts, landed: () -> Boolean) {
    if (back.components.isNotEmpty()) {
        PartTiles(back.components.take(SHOWN_PARTS), Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp))
    }
    key(back.speakText) { Senses(back.senses, listSingle = true) }
    Column(Modifier.placedWhen(landed)) {
        if (back.words.isNotEmpty()) {
            BandTitle(back.wordsLabel, inset = 12.dp)
            for (word in back.words) WordRow(word.text, word.pinyin, word.gloss)
        }
        if (back.sentences.isNotEmpty()) {
            BandTitle("Sentences", inset = 12.dp)
            for (sentence in back.sentences) SentenceRow(sentence, back.speakText, tts)
        }
    }
}
