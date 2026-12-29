package com.hanzidictionary.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.LessonRow
import com.hanzidictionary.core.LessonStatus
import com.hanzidictionary.core.StudyList
import com.hanzidictionary.core.StudyRepository
import com.hanzidictionary.core.hasLessonLink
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
@Composable
fun LessonScreen(initialText: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var text by rememberSaveable(initialText) { mutableStateOf(initialText) }
    var draft by rememberSaveable(initialText) { mutableStateOf(initialText) }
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
            if (snackbar.snack("$what added to “$targetName”", action = "Undo")) {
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
        ListNameDialog("New list", "Use", initial = newListName.orEmpty(), onDismiss = { namingList = false }) {
            newListName = it
            namingList = false
        }
    }

    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    InkScreen(
        modifier = Modifier.imePadding(),
        snackbar = snackbar,
        header = {
            ScreenHeader("Words from a lesson", onBack) { if (rows.isNotEmpty()) HeaderNote("${rows.size} found") }
        },
        bottomBar = {
            if (rows.any { it.status == LessonStatus.NEW }) {
                val what = if (adding.size == 1) "1 word" else "${adding.size} words"
                InkButton(
                    "Add $what to $targetName", ::add,
                    Modifier.fillMaxWidth().padding(10.dp), primary = true, enabled = adding.isNotEmpty(), height = 46.dp,
                )
            }
        },
    ) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
            item(key = "text") {
                // A link is unreadable, so once its words are listed it keeps to one line.
                val isReadLink = rows.isNotEmpty() && draft == text && hasLessonLink(text)
                InkField(
                    draft, { draft = it }, "The link or the word list from an AI chat",
                    Modifier.fillMaxWidth(), singleLine = false, minLines = if (isReadLink) 1 else 3, maxLines = if (isReadLink) 1 else if (rows.isEmpty()) 8 else 3,
                )
            }
            if (draft != text) {
                item(key = "read") {
                    InkButton(
                        "Find the words",
                        { text = draft; keyboard?.hide(); focus.clearFocus() },
                        Modifier.fillMaxWidth().padding(top = 8.dp), primary = true, enabled = draft.isNotBlank(), height = 42.dp,
                    )
                }
            } else if (text.isNotBlank() && lesson != null && rows.isEmpty()) {
                item(key = "none") { StateRow(R.drawable.ic_search_x, "No Chinese words in that", Modifier.padding(top = 8.dp)) }
            }
            if (rows.isNotEmpty()) {
                item(key = "choices") {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.weight(1f)) {
                            InkButton("To $targetName", { choosingList = true }, trailingIcon = R.drawable.ic_chevron_down, height = 40.dp, onClickLabel = "Choose the list")
                            InkMenu(choosingList, { choosingList = false }) {
                                for (list in lists) {
                                    InkMenuItem(
                                        list.name, { chosenListId = list.id; newListName = null; choosingList = false },
                                        selected = newListName == null && list.id == target?.id,
                                    )
                                }
                                InkMenuItem("New list", { choosingList = false; namingList = true }, R.drawable.ic_plus)
                            }
                        }
                        InkButton("None", { checked = emptySet() }, height = 40.dp, onClickLabel = "Select none")
                        InkButton(
                            "All", { checked = rows.filter { it.status == LessonStatus.NEW }.mapNotNull { it.itemId }.toSet() },
                            height = 40.dp, onClickLabel = "Select all",
                        )
                    }
                }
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
    val on = checked && isNew
    Row(
        Modifier.fillMaxWidth().background(Ink.colors.panel).topRule()
            .checkable(on, enabled = isNew, onToggle = onToggle).heightIn(min = 42.dp).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckMark(on, Modifier.alpha(if (isNew) 1f else 0.5f))
        Hanzi(row.text, 18, Modifier.widthIn(min = 58.dp, max = 140.dp))
        row.summary?.secondaryText?.let { Hanzi(it, 14, color = Ink.colors.muted) }
        row.summary?.pinyin?.let { Pinyin(it, 15, Modifier.widthIn(min = 72.dp, max = 130.dp)) }
        Text(row.summary?.gloss.orEmpty(), Modifier.weight(1f), style = Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        lessonStatusLabel(row.status)?.let { Text(it, style = Type.caption, color = Ink.colors.muted) }
    }
}

private fun lessonStatusLabel(status: LessonStatus): String? = when (status) {
    LessonStatus.NEW -> null
    LessonStatus.SAVED -> "in a list"
    LessonStatus.ARCHIVED -> "archived"
    LessonStatus.NOT_FOUND -> "not in the dictionary"
}
