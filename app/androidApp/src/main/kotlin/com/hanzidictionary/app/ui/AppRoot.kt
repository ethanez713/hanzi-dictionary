package com.hanzidictionary.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.audio.MandarinTts
import com.hanzidictionary.core.CardPin
import com.hanzidictionary.core.DeckSource
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.LookupEntry
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.UserRepository
import com.hanzidictionary.core.decodeDeckSource
import com.hanzidictionary.core.encoded
import com.hanzidictionary.core.glyphIdOfChar
import com.hanzidictionary.core.hanziRun
import com.hanzidictionary.core.hasLessonLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private suspend fun activeDeckSource(app: HanziApp): DeckSource = withContext(Dispatchers.IO) {
    val activeId = app.studyRepository.activeListId() ?: return@withContext DeckSource.Everything
    val name = app.studyRepository.lists().firstOrNull { it.id == activeId }?.name
    DeckSource.UserList(activeId, name.orEmpty())
}

private enum class Tab(val label: String, @DrawableRes val icon: Int) {
    STUDY("Study", R.drawable.ic_layers),
    DICTIONARY("Dictionary", R.drawable.ic_search),
    LIBRARY("Library", R.drawable.ic_list),
}

/** Full-screen surfaces layered above the tabs (and the nav bar) without a NavHost. */
private sealed interface AppOverlay {
    data object Settings : AppOverlay
    data object Archive : AppOverlay
    data class ListEdit(val listId: Long) : AppOverlay

    /**
     * New-word triage. A null [batch] asks the thin-deck rule how many to offer; a number
     * is the manual batch from the Study menu, which does not wait on that rule.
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

    var selectedTab by rememberSaveable { mutableStateOf(Tab.STUDY) }

    // Shared search query — lifted so a share intent can prefill it
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchByParts by rememberSaveable { mutableStateOf(false) }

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
        app.studyHistory.clear()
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
                    searchByParts = false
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

    fun study(source: DeckSource) {
        studyLookupStack.dismiss()
        dictLookupStack.dismiss()
        studySource = source
        selectedTab = Tab.STUDY
    }

    val outlines = remember(repository) { OutlineStore(repository) }
    CompositionLocalProvider(LocalOutlines provides outlines) {
    Column(Modifier.fillMaxSize().background(Ink.colors.paper)) {
        Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))) {
            // Each tab keeps its saveable state while another is showing. Without the holder,
            // leaving a tab discarded its rememberSaveable values, so the Dictionary feed came
            // back at the top, in tiles, and rescanning after a visit to Study.
            tabStates.SaveableStateProvider(selectedTab.name) {
                when (selectedTab) {
                    Tab.STUDY -> {
                        Covered(studyLookupStack.isOpen) {
                            PracticeScreen(
                                repository = repository,
                                hskLevels = hskLevels,
                                tts = tts,
                                source = studySource ?: DeckSource.Everything,
                                resumeToken = studyResumeToken,
                                lookupStack = studyLookupStack,
                                onEditList = { listId -> overlay = AppOverlay.ListEdit(listId) },
                                onAddNewWords = { batch -> overlay = AppOverlay.Triage(batch) },
                                onFinalCheck = { overlay = AppOverlay.FinalCheck },
                                onChooseDeck = { studySource = it },
                                onOpenLibrary = { selectedTab = Tab.LIBRARY },
                            )
                        }
                        LookupSheet(studyLookupStack, repository, userRepository, tts, onStudy = ::study)
                    }
                    Tab.DICTIONARY -> {
                        Covered(dictLookupStack.isOpen) {
                            SearchScreen(
                                repository = repository,
                                query = searchQuery,
                                onQueryChange = { searchQuery = it },
                                byParts = searchByParts,
                                onByParts = { searchByParts = !searchByParts },
                                lookupStack = dictLookupStack,
                            )
                        }
                        LookupSheet(dictLookupStack, repository, userRepository, tts, onStudy = ::study)
                    }
                    Tab.LIBRARY -> LibraryScreen(
                        userRepository = userRepository,
                        hskLevels = hskLevels,
                        onPractice = ::study,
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
        TabBar(selectedTab) { tab ->
            // The tab already showing puts its lookup away.
            if (tab == selectedTab) {
                if (tab == Tab.STUDY) studyLookupStack.dismiss() else dictLookupStack.dismiss()
            }
            selectedTab = tab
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
                    study(src)
                },
                onBack = ::closeOverlay,
            )
    }
    }
}

/** Keeps a screen composed, with its state, while hiding it from TalkBack under a lookup page. */
@Composable
private fun Covered(covered: Boolean, content: @Composable () -> Unit) {
    Box(if (covered) Modifier.clearAndSetSemantics {} else Modifier) { content() }
}

@Composable
private fun TabBar(selected: Tab, onSelect: (Tab) -> Unit) {
    val colors = Ink.colors
    Row(
        Modifier.fillMaxWidth().topRule().background(colors.sheet.copy(alpha = 0.4f))
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .selectableGroup(),
    ) {
        for (tab in Tab.entries) {
            val on = tab == selected
            val tint = if (on) colors.accent else colors.muted
            Column(
                Modifier.weight(1f).heightIn(min = 54.dp).selectable(on, role = Role.Tab) { onSelect(tab) }.padding(top = 7.dp, bottom = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
            ) {
                LineIcon(tab.icon, null, 20.dp, tint)
                Text(tab.label, style = Type.sans(11, 13, if (on) FontWeight.Bold else FontWeight.Medium), color = tint, maxLines = 1)
            }
        }
    }
}
