package com.hanzidictionary.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.audio.MandarinTts
import com.hanzidictionary.core.CardPin
import com.hanzidictionary.core.DeckSource
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.LookupEntry
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.UserRepository
import com.hanzidictionary.core.decodeDeckSource
import com.hanzidictionary.core.encoded
import com.hanzidictionary.core.hanziRun
import com.hanzidictionary.core.hasLessonLink
import com.hanzidictionary.core.glyphIdOfChar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.List
import androidx.compose.ui.platform.LocalContext

private suspend fun activeDeckSource(app: HanziApp): DeckSource = withContext(Dispatchers.IO) {
    val activeId = app.studyRepository.activeListId() ?: return@withContext DeckSource.Everything
    val name = app.studyRepository.lists().firstOrNull { it.id == activeId }?.name
    DeckSource.UserList(activeId, name.orEmpty())
}

private enum class Tab { STUDY, DICTIONARY, LIBRARY }

/** Full-screen surfaces layered above the tabs (and the nav bar) without a NavHost. */
private sealed interface AppOverlay {
    data object Settings : AppOverlay
    data object Archive : AppOverlay
    data class ListEdit(val listId: Long) : AppOverlay

    /**
     * New-word triage. A null [batch] asks the thin-deck rule how many to offer; a number
     * is the manual batch from the Study strip, which does not wait on that rule.
     */
    data class Triage(val batch: Int?) : AppOverlay

    /** Words from an AI lesson, to look over; blank [text] asks for a paste. */
    data class Lesson(val text: String) : AppOverlay

    /** Retirement candidates, then a spot-check of the archive. */
    data object FinalCheck : AppOverlay
}

private val DeckSourceSaver = Saver<DeckSource?, String>(save = { it?.encoded() }, restore = { decodeDeckSource(it) })

private val AppOverlaySaver = Saver<AppOverlay?, String>(
    save = { overlay ->
        when (overlay) {
            null -> null
            AppOverlay.Settings -> "settings"
            AppOverlay.Archive -> "archive"
            AppOverlay.FinalCheck -> "final"
            is AppOverlay.ListEdit -> "list:${overlay.listId}"
            is AppOverlay.Lesson -> "lesson:${overlay.text}"
            is AppOverlay.Triage -> "triage:${overlay.batch ?: ""}"
        }
    },
    restore = { saved ->
        val value = saved.substringAfter(':', "")
        when (saved.substringBefore(':')) {
            "settings" -> AppOverlay.Settings
            "archive" -> AppOverlay.Archive
            "final" -> AppOverlay.FinalCheck
            "list" -> value.toLongOrNull()?.let { AppOverlay.ListEdit(it) }
            "lesson" -> AppOverlay.Lesson(value)
            "triage" -> AppOverlay.Triage(value.toIntOrNull())
            else -> null
        }
    },
)

@Composable
fun AppRoot(
    repository: HanziRepository,
    userRepository: UserRepository,
    hskLevels: Map<Int, List<String>>,
    tts: MandarinTts,
    sharedText: String? = null,
    onSharedTextConsumed: () -> Unit = {},
    widgetItem: StudyItem? = null,
    onWidgetItemConsumed: () -> Unit = {},
    widgetOpensSheet: Boolean = true,
    staleSessionKey: Int = 0,
    returnKey: Int = 0,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val eth = EthanTheme.colors

    var selectedTab by rememberSaveable { mutableStateOf(Tab.STUDY) }

    // Shared search query — lifted so a share intent can prefill it
    var searchQuery by rememberSaveable { mutableStateOf("") }

    // Initial deck source for Study tab (set by widget deep link)
    var studySource by rememberSaveable(stateSaver = DeckSourceSaver) { mutableStateOf<DeckSource?>(null) }

    // Bumped whenever a widget tap re-pins the study card. PracticeScreen keys its deck
    // (re)load on this so it repositions to the pinned card even when the deck *source* is
    // unchanged — a widget into the already-active list wouldn't otherwise re-open the deck.
    var studyResumeToken by remember { mutableIntStateOf(0) }

    // Library stays composed under an overlay opened from that tab, so closing a final
    // check has to tell it to re-read the archive row. A later visit remounts anyway.
    var libraryReload by remember { mutableIntStateOf(0) }

    // Per-tab lookup stacks: incidental lookups open a sheet over the current tab
    val tabStates = rememberSaveableStateHolder()
    val studyLookupStack = rememberSaveable(saver = LookupStack.Saver) { LookupStack() }
    val dictLookupStack = rememberSaveable(saver = LookupStack.Saver) { LookupStack() }

    // Full-screen surfaces (Settings, Archive, list editor) layered above the tabs.
    var overlay by rememberSaveable(stateSaver = AppOverlaySaver) { mutableStateOf<AppOverlay?>(null) }

    // Load the active deck source on first open
    LaunchedEffect(Unit) {
        if (studySource == null) {
            studySource = withContext(Dispatchers.IO) { activeDeckSource(app) }
        }
    }

    // Stale session: clear pins, query, stacks, go to Study — and deal a fresh deck, or
    // yesterday's would still be on screen.
    LaunchedEffect(staleSessionKey) {
        if (staleSessionKey == 0) return@LaunchedEffect
        app.practiceCardPin = null
        searchQuery = ""
        studyLookupStack.dismiss()
        dictLookupStack.dismiss()
        overlay = null
        selectedTab = Tab.STUDY
        studyResumeToken++
    }

    // Back from the background: re-read the deck, keeping the pinned card. Cards graded on the
    // widget or the reminder meanwhile are no longer due, and must not be dealt again.
    LaunchedEffect(returnKey) {
        if (returnKey > 0) studyResumeToken++
    }

    // The Study sheet closing: anything done on the pages in it (archive, add, unarchive) may
    // have changed the deck under the suspended card, so re-read it. The pin keeps the card.
    var studySheetWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(studyLookupStack.isOpen) {
        if (studySheetWasOpen && !studyLookupStack.isOpen) studyResumeToken++
        studySheetWasOpen = studyLookupStack.isOpen
    }

    /** Every overlay closes through here. Whatever it was may have changed what is due and
     * what the lists hold, so Study re-reads its deck and Library its lists; a Study source
     * that names a list that was deleted or renamed meanwhile is re-resolved. */
    fun closeOverlay() {
        overlay = null
        libraryReload++
        scope.launch {
            val src = studySource
            if (src is DeckSource.UserList) {
                val now = withContext(Dispatchers.IO) { app.studyRepository.lists().firstOrNull { it.id == src.listId } }
                val resolved = when {
                    now == null -> withContext(Dispatchers.IO) { activeDeckSource(app) }
                    now.name != src.name -> DeckSource.UserList(now.id, now.name)
                    else -> src
                }
                // A deck chosen while the lists were being read wins.
                if (studySource == src) studySource = resolved
            }
            studyResumeToken++
        }
    }

    // Shared text intent → Dictionary tab with prefilled query or direct lookup
    LaunchedEffect(sharedText) {
        if (sharedText != null) {
            val hanzi = hanziRun(sharedText)
            when {
                hasLessonLink(sharedText) -> {
                    dictLookupStack.dismiss()
                    studyLookupStack.dismiss()
                    overlay = AppOverlay.Lesson(sharedText)
                }
                hanzi.size == 1 -> {
                    val gid = glyphIdOfChar(hanzi[0])
                    // An arriving intent wins: it closes whatever overlay was up and starts a
                    // clean trail rather than stacking onto the one left behind.
                    overlay = null
                    selectedTab = Tab.DICTIONARY
                    dictLookupStack.dismiss()
                    dictLookupStack.push(LookupEntry(glyphId = gid, displayText = hanzi[0]))
                }
                hanzi.isNotEmpty() -> {
                    overlay = null
                    dictLookupStack.dismiss()
                    searchQuery = hanzi.joinToString("")
                    selectedTab = Tab.DICTIONARY
                }
            }
            onSharedTextConsumed()
        }
    }

    // Widget tap → go to Study with the tapped item pinned (and, unless the hand-off says
    // otherwise, its page open over it)
    LaunchedEffect(widgetItem) {
        val item = widgetItem ?: return@LaunchedEffect
        val pin = CardPin(item.itemId, revealed = true)
        app.practiceCardPin = pin
        val loaded = withContext(Dispatchers.IO) {
            val text = repository.itemSummaries(listOf(item)).firstOrNull()?.text
            val activeId = app.studyRepository.activeListId()
            val name = activeId?.let { id ->
                app.studyRepository.lists().firstOrNull { it.id == id }?.name
            }
            val src = if (activeId != null) DeckSource.UserList(activeId, name.orEmpty())
                      else DeckSource.Everything
            text to src
        }
        studySource = loaded.second
        overlay = null
        studyLookupStack.dismiss()
        if (widgetOpensSheet) {
            // Open the character/word in a lookup sheet over Study
            val displayText = loaded.first ?: item.itemId
            studyLookupStack.suspendedCardText = displayText
            studyLookupStack.push(
                if (item.isWord) LookupEntry(wordId = item.itemId, displayText = displayText)
                else LookupEntry(glyphId = item.itemId, displayText = displayText)
            )
        } else {
            // Reminder tap: the revealed card alone — clear any sheet left open over Study.
            studyLookupStack.dismiss()
        }
        selectedTab = Tab.STUDY
        studyResumeToken++
        onWidgetItemConsumed()
    }

    // Labels stay hidden to keep the bar condensed, and flash for a moment after any tap so
    // the icon set stays learnable without a permanent strip of text.
    var labelTick by remember { mutableIntStateOf(0) }
    var labelsShown by remember { mutableStateOf(false) }
    LaunchedEffect(labelTick) {
        if (labelTick == 0) return@LaunchedEffect
        labelsShown = true
        kotlinx.coroutines.delay(1500)
        labelsShown = false
    }

    Scaffold(
        containerColor = eth.paper1,
        bottomBar = {
            NavigationBar(
                modifier = Modifier.height(64.dp),
                containerColor = eth.paper0,
                tonalElevation = 0.dp,
            ) {
                val itemColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = eth.accent,
                    selectedTextColor = eth.accent,
                    unselectedIconColor = eth.textFaint,
                    unselectedTextColor = eth.textFaint,
                    indicatorColor = eth.surfaceAccentSoft,
                )
                fun label(text: String): (@Composable () -> Unit)? =
                    if (labelsShown) {
                        { Text(text, fontFamily = InstrumentSans, fontSize = 11.sp) }
                    } else {
                        null
                    }
                NavigationBarItem(
                    selected = selectedTab == Tab.STUDY,
                    onClick = {
                        labelTick++
                        if (selectedTab == Tab.STUDY) studyLookupStack.dismiss()
                        else selectedTab = Tab.STUDY
                    },
                    icon = { Icon(Icons.Filled.PlayArrow, contentDescription = "Study") },
                    label = label("Study"),
                    alwaysShowLabel = false,
                    colors = itemColors,
                )
                NavigationBarItem(
                    selected = selectedTab == Tab.DICTIONARY,
                    onClick = {
                        labelTick++
                        if (selectedTab == Tab.DICTIONARY) dictLookupStack.dismiss()
                        else selectedTab = Tab.DICTIONARY
                    },
                    icon = { Icon(Icons.Outlined.Search, contentDescription = "Dictionary") },
                    label = label("Dictionary"),
                    alwaysShowLabel = false,
                    colors = itemColors,
                )
                NavigationBarItem(
                    selected = selectedTab == Tab.LIBRARY,
                    onClick = { labelTick++; selectedTab = Tab.LIBRARY },
                    icon = { Icon(Icons.Outlined.List, contentDescription = "Library") },
                    label = label("Library"),
                    alwaysShowLabel = false,
                    colors = itemColors,
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            // Each tab keeps its saveable state while another is showing. Without the holder,
            // leaving a tab discarded its rememberSaveable values, so the Dictionary feed came
            // back at the top, in tiles, and rescanning after a visit to Study.
            tabStates.SaveableStateProvider(selectedTab.name) {
                when (selectedTab) {
                    Tab.STUDY -> {
                        val src = studySource ?: DeckSource.Everything
                        PracticeScreen(
                            repository = repository,
                            hskLevels = hskLevels,
                            tts = tts,
                            source = src ?: DeckSource.Everything,
                            resumeToken = studyResumeToken,
                            lookupStack = studyLookupStack,
                            onSwitchToDictionary = { selectedTab = Tab.DICTIONARY },
                            onEditList = { listId -> overlay = AppOverlay.ListEdit(listId) },
                            onAddNewWords = { batch -> overlay = AppOverlay.Triage(batch) },
                            onFinalCheck = { overlay = AppOverlay.FinalCheck },
                            onChooseDeck = { selectedTab = Tab.LIBRARY },
                        )
                        if (studyLookupStack.isOpen) {
                            LookupSheet(
                                stack = studyLookupStack,
                                repository = repository,
                                userRepository = userRepository,
                                tts = tts,
                            )
                        }
                    }
                    Tab.DICTIONARY -> {
                        SearchScreen(
                            repository = repository,
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            lookupStack = dictLookupStack,
                            tts = tts,
                        )
                        if (dictLookupStack.isOpen) {
                            LookupSheet(
                                stack = dictLookupStack,
                                repository = repository,
                                userRepository = userRepository,
                                tts = tts,
                            )
                        }
                    }
                    Tab.LIBRARY -> {
                        LibraryScreen(
                            repository = repository,
                            userRepository = userRepository,
                            hskLevels = hskLevels,
                            onPractice = { src ->
                                studySource = src
                                selectedTab = Tab.STUDY
                            },
                            onLookup = { entry ->
                                dictLookupStack.push(entry)
                                selectedTab = Tab.DICTIONARY
                            },
                            onOpenSettings = { overlay = AppOverlay.Settings },
                            onOpenArchive = { overlay = AppOverlay.Archive },
                            onOpenFinalCheck = { overlay = AppOverlay.FinalCheck },
                            onEditList = { listId -> overlay = AppOverlay.ListEdit(listId) },
                            onAddFromLesson = { overlay = AppOverlay.Lesson("") },
                            reloadToken = libraryReload,
                        )
                    }
                }
            }
        }
    }

    when (val o = overlay) {
        null -> {}
        AppOverlay.Settings ->
            SettingsScreen(app.settings, repository, onBack = ::closeOverlay)
        AppOverlay.Archive ->
            ArchiveScreen(
                userRepository = userRepository,
                hskLevels = hskLevels,
                onOpenItem = { item, text ->
                    dictLookupStack.push(
                        if (item.isWord) LookupEntry(wordId = item.itemId, displayText = text)
                        else LookupEntry(glyphId = item.itemId, displayText = text),
                    )
                    closeOverlay()
                    selectedTab = Tab.DICTIONARY
                },
                onBack = ::closeOverlay,
            )
        is AppOverlay.Lesson -> LessonScreen(initialText = o.text, onBack = ::closeOverlay)
        is AppOverlay.Triage ->
            TriageScreen(
                repository = repository,
                batch = o.batch,
                // The deck changed under the Study tab; bumping the token reloads it (the
                // pinned card, if any, stays put) so the new words are there on return.
                onDone = ::closeOverlay,
            )
        AppOverlay.FinalCheck ->
            FinalCheckScreen(
                repository = repository,
                // Archiving and sending words back both change what's due. The token is
                // what PracticeScreen reloads on; Library reads reloadToken for the same
                // reason, because that tab stays composed under this overlay.
                onDone = ::closeOverlay,
            )
        is AppOverlay.ListEdit ->
            ListDetailScreen(
                listId = o.listId,
                onOpenItem = { item ->
                    scope.launch {
                        // The trail shows the item, not its id ("好", not "U+597D").
                        val text = withContext(Dispatchers.IO) {
                            repository.itemSummaries(listOf(item)).firstOrNull()?.text
                        } ?: item.itemId
                        dictLookupStack.push(
                            if (item.isWord) LookupEntry(wordId = item.itemId, displayText = text)
                            else LookupEntry(glyphId = item.itemId, displayText = text),
                        )
                    }
                    closeOverlay()
                    selectedTab = Tab.DICTIONARY
                },
                onPractice = { src ->
                    closeOverlay()
                    studySource = src
                    selectedTab = Tab.STUDY
                },
                onBack = ::closeOverlay,
            )
    }
}
