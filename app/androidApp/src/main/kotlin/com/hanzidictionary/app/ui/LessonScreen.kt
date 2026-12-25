package com.hanzidictionary.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.LessonRow
import com.hanzidictionary.core.LessonStatus
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.StudyList
import com.hanzidictionary.core.StudyRepository
import com.hanzidictionary.core.lessonRows
import com.hanzidictionary.core.parseLesson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class LoadedLesson(val rows: List<LessonRow>, val lists: List<StudyList>, val activeId: Long?)

private val LessonRow.itemId: String? get() = summary?.item?.itemId

/**
 * Looks over the words in [initialText] (a lesson link, or any text) before any of them is saved.
 * Anyone can write a link, so opening one only ever gets this far: adding takes the button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LessonScreen(initialText: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var text by rememberSaveable(initialText) { mutableStateOf(initialText) }
    var draft by rememberSaveable(initialText) { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var lesson by remember { mutableStateOf<LoadedLesson?>(null) }
    var checked by remember(text) { mutableStateOf<Set<String>?>(null) }
    var chosenListId by rememberSaveable { mutableStateOf<Long?>(null) }
    var newListName by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingList by remember { mutableStateOf(false) }
    var namingList by remember { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    LaunchedEffect(text, refresh) {
        val loaded = withContext(Dispatchers.IO) {
            val study = app.studyRepository
            val rows = lessonRows(
                parseLesson(text),
                app.repository,
                saved = study.allListItems().mapTo(HashSet()) { it.itemId },
                archived = app.userRepository.knownIds().toSet(),
            )
            LoadedLesson(rows, study.lists(), study.activeListId())
        }
        lesson = loaded
        if (checked == null) checked = loaded.rows.filter { it.suggested }.mapNotNull { it.itemId }.toSet()
    }

    val rows = lesson?.rows.orEmpty()
    val lists = lesson?.lists.orEmpty()
    val target = lists.firstOrNull { it.id == chosenListId }
        ?: lists.firstOrNull { it.id == lesson?.activeId }
        ?: lists.firstOrNull()
    val targetName = newListName ?: target?.name ?: StudyRepository.DEFAULT_LIST_NAME
    val adding = rows.filter { it.status == LessonStatus.NEW && it.itemId in checked.orEmpty() }.mapNotNull { it.summary }

    fun add() {
        val existing = target.takeIf { newListName == null }
        scope.launch {
            val (listId, added) = withContext(Dispatchers.IO) {
                val id = existing?.id ?: app.studyRepository.createList(targetName)
                id to adding.map { it.item }.filter { app.studyRepository.addToListIfAbsent(id, it) }
            }
            chosenListId = listId
            newListName = null
            refresh++
            PracticeWidgetUpdater.refresh(context)
            val what = if (added.size == 1) "1 word" else "${added.size} words"
            if (snackbar.snack("Added $what to $targetName", action = "Undo")) {
                withContext(Dispatchers.IO) {
                    added.forEach { app.studyRepository.removeFromList(listId, it.itemId) }
                    if (existing == null && app.studyRepository.itemsInList(listId).isEmpty()) {
                        app.studyRepository.deleteList(listId)
                    }
                }
                refresh++
                PracticeWidgetUpdater.refresh(context)
            }
        }
    }

    if (namingList) {
        var name by remember { mutableStateOf(newListName.orEmpty()) }
        AlertDialog(
            onDismissRequest = { namingList = false },
            title = { Text("New list") },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = { newListName = name.trim(); namingList = false },
                ) { Text("Use") }
            },
            dismissButton = { TextButton(onClick = { namingList = false }) { Text("Cancel") } },
        )
    }

    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text("Words from a lesson") }, navigationIcon = { BackButton(onBack) })
        },
        bottomBar = {
            if (rows.any { it.status == LessonStatus.NEW }) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        TextButton(onClick = { choosingList = true }) {
                            Text("To $targetName ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        DropdownMenu(expanded = choosingList, onDismissRequest = { choosingList = false }) {
                            for (list in lists) {
                                DropdownMenuItem(
                                    text = { Text(list.name) },
                                    onClick = { chosenListId = list.id; newListName = null; choosingList = false },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("New list…") },
                                onClick = { choosingList = false; namingList = true },
                            )
                        }
                    }
                    Button(enabled = adding.isNotEmpty(), onClick = ::add) {
                        Text(if (adding.isEmpty()) "Add" else "Add ${adding.size}")
                    }
                }
            }
        },
    ) { padding ->
        when {
            lesson == null -> {}
            rows.isEmpty() -> PasteLesson(
                nothingFound = text.isNotBlank(),
                draft = draft,
                onDraft = { draft = it },
                onReview = { text = draft },
                modifier = Modifier.padding(padding),
            )
            else -> LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
                items(rows, key = { it.itemId ?: it.text }) { row ->
                    LessonWordRow(row, checked = row.itemId in checked.orEmpty()) {
                        row.itemId?.let { id ->
                            val now = checked.orEmpty()
                            checked = if (id in now) now - id else now + id
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LessonWordRow(row: LessonRow, checked: Boolean, onToggle: () -> Unit) {
    val isNew = row.status == LessonStatus.NEW
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked && isNew, onCheckedChange = { onToggle() }, enabled = isNew)
        ItemRow(
            text = row.text,
            pinyin = row.summary?.pinyin,
            gloss = row.summary?.gloss,
            secondaryText = row.summary?.secondaryText,
            onClick = { if (isNew) onToggle() },
            dimmed = !isNew,
            ownClick = isNew,
            trailing = lessonStatusLabel(row.status)?.let { label ->
                { Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            },
        )
    }
}

private fun lessonStatusLabel(status: LessonStatus): String? = when (status) {
    LessonStatus.NEW -> null
    LessonStatus.SAVED -> "In a list"
    LessonStatus.ARCHIVED -> "Archived"
    LessonStatus.NOT_FOUND -> "Not in the dictionary"
}

@Composable
private fun PasteLesson(
    nothingFound: Boolean,
    draft: String,
    onDraft: (String) -> Unit,
    onReview: () -> Unit,
    modifier: Modifier,
) {
    Column(modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        Text(
            if (nothingFound) "No Chinese words found in that. Paste the link or the word list from the chat."
            else "Paste the link or the word list an AI chat gave you. You choose what to keep before anything is added.",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = draft,
            onValueChange = onDraft,
            label = { Text("Link or words") },
            minLines = 3,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Button(enabled = draft.isNotBlank(), onClick = onReview) { Text("Look them over") }
    }
}
