package com.hanzidictionary.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.ItemSummary
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.UserRepository
import com.hanzidictionary.core.extractHanzi
import com.hanzidictionary.core.glyphIdOfChar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Archive (spec §16): what is marked known, which stays in lists as a record but drops out
 * of practice, with HSK coverage and an importer for what you already know.
 */
@Composable
fun ArchiveScreen(
    userRepository: UserRepository,
    hskLevels: Map<Int, List<String>>,
    onOpenItem: (StudyItem, String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val snackbar = remember { SnackbarHostState() }
    BackHandler(onBack = onBack)

    var refresh by remember { mutableIntStateOf(0) }
    // Characters *and* words: triage's "I know it" and a word card's Archive both archive words.
    // Their ids are "w000123", so decoding every id as a codepoint crashed this screen.
    var archived by remember { mutableStateOf<List<ItemSummary>>(emptyList()) }
    var knownIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pasteText by remember { mutableStateOf("") }
    var confirmImport by remember { mutableStateOf<Pair<String, List<String>>?>(null) }

    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        val (ids, summaries) = withContext(Dispatchers.IO) {
            val items = userRepository.knownItems()
            items.map { it.itemId }.toSet() to app.repository.itemSummaries(items)
        }
        knownIds = ids
        archived = summaries.sortedWith(compareBy({ it.item.isWord }, { it.text }))
        loaded = true
    }

    /** Archives [ids] in one go, with an Undo that puts back every schedule it discarded. */
    fun import(label: String, ids: List<String>) {
        scope.launch {
            val undos = withContext(Dispatchers.IO) {
                app.studyRepository.archiveAll(ids.map { StudyItem.character(it) })
            }
            refresh++
            PracticeWidgetUpdater.refresh(context)
            if (undos.isEmpty()) {
                snackbar.snack("Nothing new in $label")
                return@launch
            }
            val noun = if (undos.size == 1) "character" else "characters"
            if (snackbar.snack("${undos.size} $noun archived from $label", action = "Undo")) {
                withContext(Dispatchers.IO) { app.studyRepository.undoArchives(undos) }
                refresh++
                PracticeWidgetUpdater.refresh(context)
            }
        }
    }

    confirmImport?.let { (label, ids) ->
        val fresh = ids.count { it !in knownIds }
        InkDialog("Archive $label?", "Archive $fresh", { confirmImport = null; import(label, ids) }, { confirmImport = null }, confirmEnabled = fresh > 0) {
            Text(
                "${if (fresh == 1) "1 character leaves" else "$fresh characters leave"} practice everywhere and lose their schedules. Undo is offered straight after.",
                style = Type.row, color = Ink.colors.muted,
            )
        }
    }

    InkScreen(
        snackbar = snackbar,
        header = {
            ScreenHeader("Archive", onBack) {
                if (loaded) HeaderNote(if (archived.size == 1) "1 item" else "${archived.size} items")
            }
        },
    ) {
        BoxWithConstraints(Modifier.imePadding()) {
            val inner = maxWidth - 20.dp
            val (words, characters) = archived.partition { it.item.isWord }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                item(key = "levels") {
                    Panel {
                        for (level in hskLevels.keys.sorted()) {
                            val ids = hskLevels[level].orEmpty()
                            val known = ids.count { it in knownIds }
                            HskRow(level, known, ids.size) {
                                // A whole level is hundreds of characters: confirm first, then offer Undo.
                                IconAction(
                                    R.drawable.ic_archive, "Archive all of ${hskLabel(level)}", { confirmImport = hskLabel(level) to ids },
                                    enabled = known < ids.size, tint = Ink.colors.accent, iconSize = 16.dp,
                                )
                            }
                        }
                    }
                }
                item(key = "paste") {
                    Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        InkField(pasteText, { pasteText = it }, "Paste text you can read, such as a Pleco export", Modifier.fillMaxWidth(), singleLine = false, maxLines = 5)
                        if (pasteText.isNotBlank()) {
                            val pasted = extractHanzi(pasteText)
                            InkButton(
                                if (pasted.size == 1) "Archive 1 character" else "Archive ${pasted.size} characters",
                                { pasteText = ""; import("the pasted text", pasted.map { glyphIdOfChar(it) }) },
                                Modifier.fillMaxWidth(), primary = true, enabled = pasted.isNotEmpty(), height = 42.dp,
                            )
                        }
                    }
                }
                if (loaded && archived.isEmpty()) {
                    item(key = "none") { StateRow(R.drawable.ic_archive, "Nothing archived", caption = "“I know it” on a card or a page puts it here") }
                }
                grid("Characters", characters, (inner / 44.dp).toInt(), onOpenItem)
                grid("Words", words, (inner / 92.dp).toInt(), onOpenItem)
            }
        }
    }
}

private fun LazyListScope.grid(title: String, items: List<ItemSummary>, columns: Int, onOpen: (StudyItem, String) -> Unit) {
    if (items.isEmpty()) return
    item(key = title) { BandTitle(title, trailing = "${items.size}", inset = 2.dp) }
    items(items.chunked(columns.coerceAtLeast(1)), key = { it.first().item.itemId }) { row ->
        Row(Modifier.fillMaxWidth()) {
            for (item in row) {
                Box(
                    Modifier.weight(1f).clip(ControlShape).clickable { onOpen(item.item, item.text) }.heightIn(min = 44.dp),
                    contentAlignment = Alignment.Center,
                ) { Hanzi(item.text, if (item.item.isWord) 19 else 26) }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
