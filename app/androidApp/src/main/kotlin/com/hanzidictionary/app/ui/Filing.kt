package com.hanzidictionary.app.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.StudyList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Filing an item from a page or a result: into the active list (created if there is none) or into the
 * archive, each with an Undo. Pokes the widget after every write, since a placed widget follows
 * the active list. [filed] and [known] drive the marks on every row, so one tap updates them all.
 */
@Stable
class Filing(
    private val app: HanziApp,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val onChanged: suspend () -> Unit,
) {
    var activeList by mutableStateOf<StudyList?>(null)
        private set
    var filed by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Null until read, so a page never offers the wrong one of "I know it" and its reverse. */
    var known by mutableStateOf<Set<String>?>(null)
        private set

    fun has(itemId: String) = itemId in filed || itemId in known.orEmpty()

    suspend fun reload() {
        val (list, members, archived) = withContext(Dispatchers.IO) {
            val list = app.studyRepository.activeListId()?.let { id -> app.studyRepository.lists().firstOrNull { it.id == id } }
            Triple(
                list,
                list?.let { app.studyRepository.itemsInList(it.id) }.orEmpty().mapTo(HashSet()) { it.itemId },
                app.userRepository.knownIds(),
            )
        }
        activeList = list
        filed = members
        known = archived
    }

    private suspend fun <T> write(change: () -> T): T =
        withContext(Dispatchers.IO) { change() }.also {
            reload()
            onChanged()
            PracticeWidgetUpdater.refresh(app)
        }

    fun add(item: StudyItem, label: String) = scope.launch {
        val (list, added) = write {
            val list = app.studyRepository.ensureActiveList()
            list to app.studyRepository.addToListIfAbsent(list.id, item)
        }
        if (!added) {
            snackbar.snack("$label is already in “${list.name}”")
            return@launch
        }
        if (snackbar.snack("$label added to “${list.name}”", action = "Undo")) {
            // The list it went into, even if the active list has changed since.
            write { app.studyRepository.removeFromList(list.id, item.itemId) }
        }
    }

    fun archive(item: StudyItem, label: String) = scope.launch {
        val undo = write { app.studyRepository.archive(item) }
        if (undo.wasKnown) return@launch
        if (snackbar.snack("$label archived everywhere", action = "Undo")) write { app.studyRepository.undoArchive(undo) }
    }

    fun unarchive(item: StudyItem, label: String) = scope.launch {
        // Un-archiving starts the item fresh (UserRepository.setKnown): the schedule went when it
        // was archived. Undo re-archives it, which loses nothing.
        write { app.userRepository.setKnown(item.itemId, false, item.kind) }
        if (snackbar.snack("$label is back in practice", action = "Undo")) write { app.studyRepository.archive(item) }
    }
}

@Composable
fun rememberFiling(snackbar: SnackbarHostState, onChanged: suspend () -> Unit = {}): Filing {
    val app = LocalContext.current.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val changed by rememberUpdatedState(onChanged)
    val filing = remember(app) { Filing(app, scope, snackbar) { changed() } }
    LaunchedEffect(filing) { filing.reload() }
    return filing
}
