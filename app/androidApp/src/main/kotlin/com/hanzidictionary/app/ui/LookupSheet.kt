package com.hanzidictionary.app.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.audio.MandarinTts
import com.hanzidictionary.core.CharacterPage
import com.hanzidictionary.core.ComponentBreakdown
import com.hanzidictionary.core.ComponentFamily
import com.hanzidictionary.core.ComponentPage
import com.hanzidictionary.core.ComponentRole
import com.hanzidictionary.core.DeckSource
import com.hanzidictionary.core.FAMILY_GROUP_SHOWN
import com.hanzidictionary.core.FamilyGroup
import com.hanzidictionary.core.FamilyMember
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.LookupEntry
import com.hanzidictionary.core.SentenceExample
import com.hanzidictionary.core.SoundRelation
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.UserRepository
import com.hanzidictionary.core.WordPage
import com.hanzidictionary.core.WordView
import com.hanzidictionary.core.decodeTrail
import com.hanzidictionary.core.encodeTrail
import com.hanzidictionary.core.familyRoleOf
import com.hanzidictionary.core.isMeaningBearing
import com.hanzidictionary.core.isSoundBearing
import com.hanzidictionary.core.otherScript
import com.hanzidictionary.core.visibleMembers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The pages the sheet loaded most recently, so going back a level draws at once (and its
 * saved scroll position lands on content rather than on an empty page that clamps it to 0).
 * Read-only pack data, so nothing in it can go stale. */
private val pageCache = object : LinkedHashMap<String, Any?>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any?>?) = size > 12
}

/** Sheet state held per-tab: the trail plus the suspended card's display text.
 * Empty trail means no sheet. [suspendedCardText] is what the return chip labels. */
@Stable
class LookupStack {
    var trail by mutableStateOf<List<LookupEntry>>(emptyList())
    var suspendedCardText by mutableStateOf<String?>(null)

    val isOpen get() = trail.isNotEmpty()

    fun push(entry: LookupEntry) { trail = trail + entry }

    fun pop() {
        trail = trail.dropLast(1)
    }

    fun dismiss() { trail = emptyList() }

    fun popTo(index: Int) { trail = trail.take(index + 1) }

    companion object {
        val Saver = Saver<LookupStack, ArrayList<String?>>(
            save = { ArrayList(listOf(it.suspendedCardText) + encodeTrail(it.trail)) },
            restore = { saved ->
                LookupStack().apply {
                    suspendedCardText = saved.firstOrNull()
                    trail = decodeTrail(saved.drop(1))
                }
            },
        )
    }
}

/**
 * The lookup sheet: a page over a card or over the Dictionary tab, not a place of its own.
 *
 * The trail allows multi-level browsing (好 › 女 › 妈) while keeping the suspended card one tap
 * away. System Back pops one level; when the trail is one deep it dismisses the sheet entirely.
 */
@Composable
fun LookupSheet(
    stack: LookupStack,
    repository: HanziRepository,
    userRepository: UserRepository,
    tts: MandarinTts,
    onStudy: (DeckSource) -> Unit,
) {
    if (!stack.isOpen) return

    val snackbar = remember { SnackbarHostState() }
    // Held by the sheet, not by the page: a tap on any tile replaces the page, and an Undo has
    // to outlive that.
    val filing = rememberFiling(snackbar)
    val pageStates = rememberSaveableStateHolder()

    BackHandler { if (stack.trail.size <= 1) stack.dismiss() else stack.pop() }

    val entry = stack.trail.lastOrNull() ?: return
    // Each trail level gets its own state, keyed by its place in the trail. Without the key, two
    // levels of the same kind (好 › 女, 青 › 氵) shared one composable and the new page showed
    // the old one's sentences, scroll and expanded groups; with the saveable holder, going back
    // a level returns to where you were on it.
    val depth = stack.trail.lastIndex
    key(depth, entry) {
        pageStates.SaveableStateProvider("$depth:$entry") {
            val glyphId = entry.glyphId
            val wordId = entry.wordId
            val componentId = entry.componentId
            when {
                glyphId != null -> CharacterSheet(glyphId, stack, repository, userRepository, tts, filing, snackbar)
                wordId != null -> WordSheet(wordId, stack, repository, tts, filing, snackbar)
                componentId != null -> ComponentSheet(
                    componentId, entry.role, entry.fromGlyphId, stack, repository, tts, filing, snackbar, onStudy,
                )
            }
        }
    }
}

@Composable
private fun SheetPage(
    stack: LookupStack,
    snackbar: SnackbarHostState,
    title: String? = null,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    InkScreen(
        snackbar = snackbar,
        insetBottom = false,
        header = {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 42.dp).padding(start = 2.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (stack.trail.size > 1) IconAction(R.drawable.ic_arrow_left, "Back", stack::pop)
                else IconAction(R.drawable.ic_chevron_down, stack.suspendedCardText?.let { "Back to the card, $it" } ?: "Close", stack::dismiss)
                Text(
                    title.orEmpty(),
                    Modifier.weight(1f).then(if (title != null) Modifier.semantics { heading() } else Modifier),
                    style = Type.page, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
            }
            if (stack.trail.size > 1) Trail(stack)
        },
    ) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 12.dp), content = content)
    }
}

/** The way here, and the card it started from. */
@Composable
private fun Trail(stack: LookupStack) {
    val colors = Ink.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        InkButton(
            stack.suspendedCardText?.let { "Card $it" } ?: "Close", stack::dismiss,
            Modifier.widthIn(max = 150.dp), icon = R.drawable.ic_chevron_down,
        )
        // Scrolls, and keeps its newest crumb in view: past about six levels a fixed row
        // squeezed the current crumb, the one that matters, to nothing.
        val scroll = rememberScrollState()
        LaunchedEffect(stack.trail.size) { scroll.scrollTo(scroll.maxValue) }
        Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
            stack.trail.forEachIndexed { i, step ->
                val current = i == stack.trail.lastIndex
                if (i > 0) LineIcon(R.drawable.ic_chevron_right, null, 13.dp, colors.faint)
                Box(
                    Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 36.dp)
                        .then(if (current) Modifier else Modifier.clickable { stack.popTo(i) })
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) { Hanzi(step.displayText, 16, color = if (current) colors.ink else colors.muted) }
            }
        }
    }
}

@Composable
private fun FilingButtons(item: StudyItem, label: String, filing: Filing, snackbar: SnackbarHostState) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val known = filing.known ?: return
    IconAction(R.drawable.ic_copy, "Copy $label", {
        clipboard.setText(AnnotatedString(label))
        // Android 13 and up say so themselves.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) scope.launch { snackbar.snack("$label copied") }
    }, tint = Ink.colors.muted, iconSize = 18.dp)
    val saved = item.itemId in filing.filed
    val list = filing.activeList?.name ?: "Add to list"
    InkButton(
        list, { filing.add(item, label) },
        Modifier.widthIn(max = 130.dp).semantics { stateDescription = if (saved) "Added" else "Not added" },
        icon = if (saved) R.drawable.ic_check else R.drawable.ic_plus,
        iconTint = if (saved) Ink.colors.ok else Ink.colors.accent,
        height = 36.dp,
        onClickLabel = "Add $label to the list",
    )
    if (item.itemId in known) {
        InkButton("Known", { filing.unarchive(item, label) }, icon = R.drawable.ic_check, iconTint = Ink.colors.ok, height = 36.dp, onClickLabel = "Unarchive $label")
    } else {
        InkButton("I know it", { filing.archive(item, label) }, height = 36.dp, onClickLabel = "Archive $label")
    }
}

/** What a page says before its content arrives, or when there is none. */
@Composable
private fun PageNote(text: String) = Text(text, Modifier.padding(14.dp), style = Type.row, color = Ink.colors.muted)

@Composable
private fun CharacterSheet(
    glyphId: String,
    stack: LookupStack,
    repository: HanziRepository,
    userRepository: UserRepository,
    tts: MandarinTts,
    filing: Filing,
    snackbar: SnackbarHostState,
) {
    var loaded by remember { mutableStateOf(false) }
    val page by produceState(pageCache[glyphId] as CharacterPage?) {
        value = withContext(Dispatchers.IO) { repository.characterPage(glyphId) }.also { pageCache[glyphId] = it }
        loaded = true
    }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { userRepository.logLookup(glyphId) } }

    val p = page
    SheetPage(stack, snackbar, actions = {
        if (p != null) FilingButtons(StudyItem.character(glyphId), p.char, filing, snackbar)
    }) {
        if (p == null) {
            PageNote(if (loaded) "Not in the dictionary" else "Loading")
            return@SheetPage
        }
        CharacterHead(p, tts, stack)

        val parts = p.breakdown.filter { it.displayChar != null }.take(SHOWN_PARTS)
        if (parts.isNotEmpty()) {
            PartTiles(parts.map(::partOf), Modifier.padding(horizontal = 10.dp), onOpen = { stack.openPart(parts[it], glyphId) })
        }
        Senses(p.modernSenses.ifEmpty { listOfNotNull(p.definition) })
        etymologyOf(p)?.let { Etymology(it) }

        WordsBand(glyphId, p.words, repository, stack, filing)

        val sound = p.breakdown.firstOrNull { isSoundBearing(it.function) && it.navigable }
        val meaning = p.breakdown.firstOrNull { isMeaningBearing(it.function) && it.navigable }
        sound?.let { FamilyStrip(it, ComponentRole.SOUND, glyphId, repository, stack) }
        meaning?.let { FamilyStrip(it, ComponentRole.MEANING, glyphId, repository, stack) }
        LinkRow("${p.char} as a part of other characters") {
            stack.push(LookupEntry(componentId = p.char, displayText = p.char))
        }

        // The same sentences the flashcard shows for this character.
        val sentences by produceState(emptyList<SentenceExample>()) {
            value = withContext(Dispatchers.IO) { repository.cardSentences(p.char) }
        }
        Sentences(sentences, p.char, tts)
        Footer(
            listOfNotNull(
                p.strokeCount?.let { if (it == 1L) "1 stroke" else "$it strokes" },
                // glyph.hsk is the lowest level of any HSK word containing this character, not a
                // level for the character itself.
                p.hsk?.let { "in an ${hskLabel(it.toInt())} word" },
                p.freqRank?.let { "${ordinal(it)} most common" },
                formationOf(p),
            ),
        )
    }
}

@Composable
private fun CharacterHead(p: CharacterPage, tts: MandarinTts, stack: LookupStack) {
    val pinyin = p.readings.filter { it.system == "pinyin" }.map { it.value }.distinct()
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrushGlyph(p.char, 104.dp, parts = true)
        AnswerHead(
            p.char, pinyin.firstOrNull(),
            p.modernSenses.take(2).joinToString("; ").ifEmpty { p.definition },
            tts, Modifier.weight(1f),
        ) {
            if (pinyin.size > 1) Pinyin("also ${pinyin.drop(1).joinToString(", ")}", 16, maxLines = 2)
            otherScript(p.glyphId, p.variants)?.let { other ->
                ScriptFormsLine(other.traditional, other.forms.map { it.char }) { i ->
                    val form = other.forms[i]
                    stack.push(LookupEntry(glyphId = form.glyphId, displayText = form.char))
                }
            }
        }
    }
}

/** A meaning part is glossed by what it contributes here, not by what it means alone. */
private fun partOf(c: ComponentBreakdown) =
    CharacterPart(c.displayChar.orEmpty(), c.function, componentLabel(c.displayChar, c.pinyin), c.roleGloss ?: c.definition?.let(::shortGloss))

/**
 * A part opens the family of the job it does here (the sound series, or the meaning family). A
 * part with no such job opens its own character, or its page if it has no character.
 */
private fun LookupStack.openPart(c: ComponentBreakdown, fromGlyphId: String) {
    val label = c.displayChar ?: c.componentId
    val role = familyRoleOf(c)
    val glyphId = c.glyphId
    when {
        role != null -> push(LookupEntry(componentId = c.componentId, displayText = label, role = role, fromGlyphId = fromGlyphId))
        glyphId != null -> push(LookupEntry(glyphId = glyphId, displayText = label))
        c.navigable -> push(LookupEntry(componentId = c.componentId, displayText = label))
    }
}

private fun etymologyOf(p: CharacterPage): String? =
    p.claims.firstOrNull { it.predicate == "etymology_text" }?.value?.let { value ->
        if (value.startsWith("\"")) runCatching { org.json.JSONObject("{\"t\":$value}").getString("t") }.getOrDefault(value) else value
    }

private fun formationOf(p: CharacterPage): String? =
    p.claims.firstOrNull { it.predicate == "component_function" }
        ?.let { runCatching { org.json.JSONObject(it.value).optString("formation_type", "") }.getOrNull() }
        ?.ifEmpty { null }

@Composable
internal fun Senses(senses: List<String>, listSingle: Boolean = false) {
    if (senses.size < if (listSingle) 1 else 2) return
    var all by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
        for ((i, sense) in (if (all) senses else senses.take(SENSES_SHOWN)).withIndex()) {
            Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (senses.size > 1) Text("${i + 1}", Modifier.widthIn(min = 14.dp), style = Type.sans(12, 20, FontWeight.SemiBold), color = Ink.colors.muted)
                Text(withCjk(sense), style = Type.sans(14, 20))
            }
        }
    }
    if (!all && senses.size > SENSES_SHOWN) ShowAll(senses.size) { all = true }
}

private const val SENSES_SHOWN = 8

/** Where the character comes from, cut to its first sentence until asked. */
@Composable
private fun Etymology(text: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    val first = text.substringBefore(".").trimEnd()
    val more = first.length < text.trimEnd().trimEnd('.').length
    Row(
        Modifier.fillMaxWidth()
            .then(if (more) Modifier.clickable(role = Role.Button, onClickLabel = if (open) "Show less" else "Show more") { open = !open } else Modifier)
            .heightIn(min = 36.dp).padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(withCjk(if (open || !more) text else "$first …"), Modifier.weight(1f), style = Type.body, color = Ink.colors.muted)
        if (more) LineIcon(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down, null, 15.dp, Ink.colors.muted)
    }
}

/**
 * The words a character appears in, commonest first. Deduplicated on the word and its reading, so
 * a heteronym (便宜 pián yi "cheap", biàn yí "convenient") keeps a row for each.
 */
@Composable
private fun WordsBand(glyphId: String, first: List<WordView>, repository: HanziRepository, stack: LookupStack, filing: Filing) {
    var all by rememberSaveable { mutableStateOf(false) }
    val words by produceState(first.distinctBy { it.simp to it.pinyin }) {
        value = withContext(Dispatchers.IO) { repository.wordsForGlyph(glyphId, Long.MAX_VALUE).distinctBy { it.simp to it.pinyin } }
    }
    if (words.isEmpty()) return
    BandTitle("In words", trailing = "${words.size}")
    for (word in if (all) words.take(WORDS_MOST) else words.take(WORDS_SHOWN)) {
        WordRow(
            word.simp, word.pinyin, word.gloss, minHeight = 40.dp,
            onClick = { stack.push(LookupEntry(wordId = word.id, displayText = word.simp)) },
        ) { AddMark(filing.has(word.id), word.simp) { filing.add(StudyItem.word(word.id), word.simp) } }
    }
    if (!all && words.size > WORDS_SHOWN) ShowAll(minOf(words.size, WORDS_MOST)) { all = true }
}

private const val WORDS_SHOWN = 8

/** 不 is in more than a thousand words, and this column is not a lazy one. */
private const val WORDS_MOST = 100

@Composable
private fun ShowAll(count: Int, onClick: () -> Unit) = LinkRow("Show $count", R.drawable.ic_chevron_down, onClick)

@Composable
private fun LinkRow(text: String, icon: Int = R.drawable.ic_chevron_right, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().topRule().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 40.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(withCjk(text), Modifier.weight(1f), style = Type.button, color = Ink.colors.accent)
        LineIcon(icon, null, 15.dp, Ink.colors.accent)
    }
}

/** The start of the family one of this character's parts belongs to; the heading opens the rest. */
@Composable
private fun FamilyStrip(part: ComponentBreakdown, role: ComponentRole, glyphId: String, repository: HanziRepository, stack: LookupStack) {
    val members by produceState<List<FamilyMember>>(emptyList()) {
        value = withContext(Dispatchers.IO) {
            val family = repository.componentFamily(part.componentId, glyphId)
            (if (role == ComponentRole.SOUND) family.sound else family.meaning).flatMap { it.members }
        }
    }
    val others = members.filter { it.glyphId != glyphId }
    if (others.isEmpty()) return
    val label = part.displayChar ?: part.componentId
    BandTitle(
        if (role == ComponentRole.SOUND) "Sound series" else "Meaning family",
        Modifier.clickable(role = Role.Button, onClickLabel = "Open the family") {
            stack.push(LookupEntry(componentId = part.componentId, displayText = label, role = role, fromGlyphId = glyphId))
        }.heightIn(min = 40.dp),
        trailing = "${members.size}",
    )
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (member in others.take(STRIP_TILES)) {
            Column(
                Modifier.weight(1f).clip(ControlShape).background(Ink.colors.soundSoft)
                    .clickable { stack.push(LookupEntry(glyphId = member.glyphId, displayText = member.char)) }
                    .heightIn(min = 62.dp).padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BrushGlyph(member.char, 32.dp, parts = role == ComponentRole.SOUND)
                Pinyin(member.pinyin.orEmpty(), 14)
            }
        }
        repeat(STRIP_TILES - others.size) { Spacer(Modifier.weight(1f)) }
    }
}

private const val STRIP_TILES = 7

@Composable
private fun Sentences(sentences: List<SentenceExample>, marked: String, tts: MandarinTts) {
    if (sentences.isEmpty()) return
    BandTitle("Sentences")
    for (sentence in sentences) SentenceRow(sentence, marked, tts, inset = 14.dp)
    Text(
        "Sentences: Tatoeba (CC BY 2.0), TED2020 (CC BY-NC-ND)",
        Modifier.fillMaxWidth().topRule().padding(horizontal = 14.dp, vertical = 6.dp),
        style = Type.small, color = Ink.colors.muted,
    )
}

@Composable
private fun Footer(facts: List<String>) {
    if (facts.isEmpty()) return
    Text(
        facts.joinToString(", "),
        Modifier.fillMaxWidth().topRule().padding(horizontal = 14.dp, vertical = 10.dp),
        style = Type.caption, color = Ink.colors.muted,
    )
}

internal fun ordinal(n: Long): String = "%,d".format(n) + when {
    n % 100 in 11..13 -> "th"
    n % 10 == 1L -> "st"
    n % 10 == 2L -> "nd"
    n % 10 == 3L -> "rd"
    else -> "th"
}

@Composable
private fun WordSheet(
    wordId: String,
    stack: LookupStack,
    repository: HanziRepository,
    tts: MandarinTts,
    filing: Filing,
    snackbar: SnackbarHostState,
) {
    var loaded by remember { mutableStateOf(false) }
    val page by produceState(pageCache["w:$wordId"] as WordPage?) {
        value = withContext(Dispatchers.IO) { repository.wordPage(wordId) }.also { pageCache["w:$wordId"] = it }
        loaded = true
    }
    val p = page
    SheetPage(stack, snackbar, actions = {
        if (p != null) FilingButtons(StudyItem.word(wordId), p.simp, filing, snackbar)
    }) {
        if (p == null) {
            PageNote(if (loaded) "Not in the dictionary" else "Loading")
            return@SheetPage
        }
        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Hanzi(p.simp, if (p.simp.length <= 4) 56 else 34, maxLines = 3)
            AnswerHead(p.simp, p.pinyin, p.senses.take(2).joinToString("; "), tts) {
                if (p.trad != p.simp) ScriptFormsLine(traditional = true, forms = listOf(p.trad))
            }
        }
        if (p.chars.isNotEmpty()) {
            PartTiles(
                p.chars.map { CharacterPart(it.char, "", p.syllableOf(it.char)?.let { s -> ComponentLabel(s, isReading = true) }, it.definition?.let(::shortGloss)) },
                Modifier.padding(horizontal = 10.dp),
                columns = 2,
                onOpen = { i -> stack.push(LookupEntry(glyphId = p.chars[i].glyphId, displayText = p.chars[i].char)) },
            )
        }
        Senses(p.senses)
        Sentences(p.sentences, p.simp, tts)
        Footer(listOfNotNull(p.hsk?.let { hskLabel(it.toInt()) }, p.freqRank?.let { "${ordinal(it)} most common word" }))
    }
}

/**
 * A part's family, sorted into the jobs it does. [role] is the job the reader tapped through for;
 * that side leads and opens expanded, and the other waits collapsed under its heading. With no
 * role (reached from "as a part") both are open, sound first.
 */
@Composable
private fun ComponentSheet(
    componentId: String,
    role: ComponentRole?,
    fromGlyphId: String?,
    stack: LookupStack,
    repository: HanziRepository,
    tts: MandarinTts,
    filing: Filing,
    snackbar: SnackbarHostState,
    onStudy: (DeckSource) -> Unit,
) {
    val app = LocalContext.current.applicationContext as HanziApp
    val page by produceState(pageCache["c:$componentId"] as ComponentPage?) {
        value = withContext(Dispatchers.IO) { repository.componentPage(componentId) }.also { pageCache["c:$componentId"] = it }
    }
    val familyKey = "f:$componentId:$fromGlyphId"
    val family by produceState(pageCache[familyKey] as ComponentFamily?) {
        value = withContext(Dispatchers.IO) { repository.componentFamily(componentId, fromGlyphId) }.also { pageCache[familyKey] = it }
    }
    val deck = DeckSource.Series(componentId, role)
    // How many cards the button would deal: archived characters and the day's cap on new cards
    // both make that fewer than the family has.
    val studyCount by produceState(0, filing.known, family) {
        if (family != null) {
            value = withContext(Dispatchers.IO) {
                app.studyRepository.buildDeck(resolveCandidates(app, repository, emptyMap(), deck)).size
            }
        }
    }
    val p = page
    val f = family
    SheetPage(
        stack, snackbar,
        title = when (role) {
            ComponentRole.SOUND -> "Sound series"
            ComponentRole.MEANING -> "Meaning family"
            null -> "As a part"
        },
        actions = { if (studyCount > 0) InkButton("Study $studyCount", { onStudy(deck) }, height = 36.dp) },
    ) {
        if (p == null || f == null) {
            PageNote("Loading")
            return@SheetPage
        }
        val char = p.char ?: componentId
        FamilyHead(p, char, f, tts, stack)
        val sides = if (role == ComponentRole.MEANING) listOf(ComponentRole.MEANING, ComponentRole.SOUND)
        else listOf(ComponentRole.SOUND, ComponentRole.MEANING)
        for (side in sides) FamilySide(side, titled = side != role, f, char, startsOpen = role == null || role == side, fromGlyphId, stack, filing)
        if (f.sound.isEmpty() && f.meaning.isEmpty()) PageNote("In no common characters")
    }
}

@Composable
private fun FamilyHead(p: ComponentPage, char: String, family: ComponentFamily, tts: MandarinTts, stack: LookupStack) {
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrushGlyph(char, 64.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // A combining form is named, not pronounced (氵 = 三点水), exactly as on its tile.
            componentLabel(p.char, p.ownReadings.firstOrNull { it.system == "pinyin" }?.value)?.let { label ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (label.isReading) {
                        Pinyin(label.text, 24)
                        SpeakButton(tts, char)
                    } else {
                        Text(withCjk(label.text), style = Type.section)
                    }
                }
            }
            p.definition?.let { Text(it, style = Type.row, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            val otherForms = family.forms.filter { it != p.componentId }
            if (otherForms.isNotEmpty()) {
                Text(withCjk("also written ${otherForms.joinToString(" ")}"), style = Type.caption, color = Ink.colors.muted)
            }
        }
        if (p.glyphId != null) {
            InkButton("Open $char", { stack.push(LookupEntry(glyphId = p.glyphId, displayText = char)) }, height = 36.dp, onClickLabel = "Open the character page")
        }
    }
}

/** One side of a family, the sound series or the meaning family. */
@Composable
private fun FamilySide(
    side: ComponentRole,
    titled: Boolean,
    family: ComponentFamily,
    componentChar: String,
    startsOpen: Boolean,
    fromGlyphId: String?,
    stack: LookupStack,
    filing: Filing,
) {
    val sound = side == ComponentRole.SOUND
    val groups = if (sound) family.sound else family.meaning
    if (groups.isEmpty()) return
    var open by rememberSaveable(side) { mutableStateOf(startsOpen) }

    if (titled) {
        Row(
            Modifier.fillMaxWidth().topRule()
                .clickable(role = Role.Button, onClickLabel = if (open) "Collapse" else "Expand") { open = !open }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .heightIn(min = 40.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (sound) "Sound series" else "Meaning family", Modifier.weight(1f).semantics { heading() }, style = Type.section)
            LineIcon(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down, null, 16.dp, Ink.colors.muted)
        }
    }
    if (!open) return
    for (group in groups) {
        val named = groups.size > 1
        FamilyRows(
            group = group,
            caption = when {
                sound -> relationNote(group.relation, componentChar) ?: "other sounds".takeIf { group.leftovers && named }
                group.leftovers -> "other uses"
                named -> group.label
                else -> (group.label ?: family.roleGloss)?.let { "as “$it”" }
            },
            // In the leftovers a row has to say for itself what it is; a sound row's pinyin
            // already does, a meaning row needs its hint spelled out.
            showHints = !sound && group.leftovers,
            byReading = sound,
            fromGlyphId = fromGlyphId,
            stack = stack,
            filing = filing,
        )
    }
}

private fun relationNote(relation: SoundRelation?, componentChar: String): String? = when (relation) {
    SoundRelation.SAME -> "same as $componentChar"
    SoundRelation.SAME_INITIAL -> "starts like $componentChar"
    SoundRelation.RHYME -> "rhymes with $componentChar"
    SoundRelation.DIFFERENT -> "sound has drifted"
    null -> null
}

/** One use of the part, a syllable or a meaning, and its commonest characters. */
@Composable
private fun FamilyRows(
    group: FamilyGroup,
    caption: String?,
    showHints: Boolean,
    byReading: Boolean,
    fromGlyphId: String?,
    stack: LookupStack,
    filing: Filing,
) {
    var showAll by rememberSaveable(group.label, group.members.size) { mutableStateOf(false) }
    val shown = if (showAll) group.members else visibleMembers(group, FAMILY_GROUP_SHOWN, fromGlyphId)
    val rows = if (byReading) shown.groupBy { it.pinyin }.values.flatten() else shown

    caption?.let {
        Text(
            withCjk(it),
            Modifier.fillMaxWidth().topRule().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp).semantics { heading() },
            style = Type.caption, color = Ink.colors.muted,
        )
    }
    rows.forEachIndexed { i, member ->
        val sameReading = byReading && i > 0 && rows[i - 1].pinyin == member.pinyin
        FamilyRow(member, !sameReading, ruled = !sameReading && !(i == 0 && caption != null), member.glyphId == fromGlyphId, showHints, stack, filing)
    }
    if (group.members.size > rows.size) ShowAll(group.members.size) { showAll = true }
}

/**
 * A family member, its first sense, and the word it is best known from (请, 请问). The row opens
 * the character; the word at its right opens the word.
 */
@Composable
private fun FamilyRow(
    m: FamilyMember,
    showReading: Boolean,
    ruled: Boolean,
    isOrigin: Boolean,
    showHint: Boolean,
    stack: LookupStack,
    filing: Filing,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (ruled) Modifier.topRule() else Modifier)
            // The character the reader came from, so they can see where it sits: shaded, and said
            // aloud, since a shade alone says nothing to a screen reader.
            .background(if (isOrigin) Ink.colors.control else Color.Transparent)
            .clickable(onClickLabel = "Open ${m.char}") { stack.push(LookupEntry(glyphId = m.glyphId, displayText = m.char)) }
            .semantics { if (isOrigin) stateDescription = "the character you came from" }
            .heightIn(min = 43.dp).padding(start = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(54.dp)) { if (showReading) Pinyin(m.pinyin.orEmpty(), 17) }
        BrushGlyph(m.char, 34.dp, parts = true)
        Text(
            listOfNotNull(m.hint?.takeIf { showHint }?.let { "[$it]" }, m.gloss).joinToString(" "),
            Modifier.weight(1f), style = Type.sans(15, 19), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        m.word?.let { word ->
            Box(
                // Its own full-height target: a near miss on the word opened the character.
                Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 43.dp)
                    .clickable(onClickLabel = "Open the word ${word.simp}") { stack.push(LookupEntry(wordId = word.id, displayText = word.simp)) },
                contentAlignment = Alignment.CenterEnd,
            ) { Hanzi(word.simp, 16, color = Ink.colors.muted) }
        }
        AddMark(filing.has(m.glyphId), m.char) { filing.add(StudyItem.character(m.glyphId), m.char) }
    }
}
