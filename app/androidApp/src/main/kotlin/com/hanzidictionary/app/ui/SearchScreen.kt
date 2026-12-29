package com.hanzidictionary.app.ui

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.LookupEntry
import com.hanzidictionary.core.PhotoSort
import com.hanzidictionary.core.SearchResult
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.WordHit
import com.hanzidictionary.core.displayGloss
import com.hanzidictionary.core.extractComposeParts
import com.hanzidictionary.core.filterScripts
import com.hanzidictionary.core.hanziRun
import com.hanzidictionary.core.sortFinds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The Dictionary tab: search, the way back to recent lookups, and the characters in your photos. */
@Composable
fun SearchScreen(
    repository: HanziRepository,
    query: String,
    onQueryChange: (String) -> Unit,
    lookupStack: LookupStack,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    // Back with an active query clears it instead of exiting the app — mid-search the
    // user's mental "back" is "leave these results", not "leave the dictionary".
    BackHandler(enabled = query.isNotBlank()) { onQueryChange("") }

    // Paste-on-open (spec §9 capture): if the clipboard holds hanzi when the window
    // gains focus (clipboard is only readable while focused on API 29+), offer it as a
    // one-tap search. Checked once per screen life; declining just means not tapping.
    val clipboard = LocalClipboardManager.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var clipSuggestion by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(windowFocused) {
        if (windowFocused && clipSuggestion == null && query.isBlank()) {
            val text = clipboard.getText()?.text ?: return@LaunchedEffect
            val hanzi = hanziRun(text)
            if (hanzi.isNotEmpty()) clipSuggestion = hanzi.take(12).joinToString("")
        }
    }

    // The pack includes ultra-rare characters (unranked CJK Ext-B/C/D) that the bundled
    // Noto font has no glyph for; they'd render as tofu boxes. Drop them from results by
    // testing each against Noto so search only ever shows characters we can actually draw.
    val glyphPaint = remember {
        Paint().apply { typeface = ResourcesCompat.getFont(context, R.font.noto_sans_cjk_sc) }
    }

    // "From your photos": kick the (watermark-deduped) scan off immediately so the search
    // box is usable while OCR runs; null = still scanning. Re-entering with no new photos
    // costs one MediaStore metadata query and zero OCR.
    var photosGranted by remember {
        mutableStateOf(hasPhotoPermission(context))
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        photosGranted = it
    }
    var rescans by remember { mutableIntStateOf(0) }
    var photoFinds by remember { mutableStateOf<List<SearchResult>?>(null) }
    // Photo finds that have been triaged but are still on screen, holding their slot until
    // the feed settles. See [TRIAGE_SETTLE_MS] for why the removal is deferred at all.
    var pending by remember { mutableStateOf<Map<String, PendingTriage>>(emptyMap()) }
    // Long-press selection over the photo feed. Kept apart from [pending]: a tile still
    // holding its own undo and a bulk selection never share the screen (see onPhotoLongPress).
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    // (scanned, total) of the current OCR pass, for a determinate progress bar; null before
    // the batch size is known.
    var scanProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var stopScan by remember { mutableStateOf<(() -> Unit)?>(null) }
    // The live (non-dismissed) photo finds, resolved to drawable rows — used both after a
    // scan and to rebuild the feed when an Undo un-dismisses a row.
    suspend fun loadPhotoFinds(): List<SearchResult> = withContext(Dispatchers.IO) {
        val rows = app.userRepository.recentPhotoFinds()
        repository.glyphSummaries(rows.map { it.glyphId }).filter { glyphPaint.hasGlyph(it.char) }
    }
    LaunchedEffect(photosGranted, rescans) {
        selecting = false
        selected = emptySet()
        if (!photosGranted) return@LaunchedEffect
        photoFinds = null
        scanProgress = null
        // A rescan rebuilds the feed from scratch, which settles everything still pending:
        // the writes already happened, so a triaged character simply doesn't come back.
        pending = emptyMap()
        val scan = launch(Dispatchers.IO) {
            app.scanLock.withLock {
                app.createPhotoScanner().scanNewPhotos { done, total ->
                    ensureActive()
                    scanProgress = done to total
                }
            }
        }
        stopScan = { scan.cancel() }
        scan.join()
        stopScan = null
        photoFinds = loadPhotoFinds()
    }

    // Swipe-right and the add marks file into the active list, creating the default one the
    // first time so the gesture always has a destination (spec §17). A triaged tile still
    // holding its slot keeps it, or the grid would shift under the finger.
    val filing = rememberFiling(snackbar) {
        val finds = loadPhotoFinds()
        val held = photoFinds.orEmpty().filter { it.glyphId in pending }
        photoFinds = if (held.isEmpty()) finds else photoFinds
    }
    LaunchedEffect(lookupStack.isOpen) { if (!lookupStack.isOpen) filing.reload() }
    // Let the triaged cards go. The writes happened when they were swiped, so this decides
    // one thing only: when the grid is allowed to reflow. Every path that gets you here has
    // the same precondition — you are no longer looking at the cards in question.
    fun settleTriage() {
        if (pending.isEmpty()) return
        photoFinds = photoFinds?.filterNot { it.glyphId in pending }
        pending = emptyMap()
    }
    // The backstop: a settle timer, restarted by every swipe and every undo (both mutate
    // `pending`, which is the effect's key). One reflow, once you've stopped, instead of the
    // whole grid shuffling under your finger after each card. The paths below usually get
    // there first — this is for the case where you swipe and then just keep looking.
    LaunchedEffect(pending) {
        if (pending.isEmpty()) return@LaunchedEffect
        delay(TRIAGE_SETTLE_MS)
        settleTriage()
    }
    // Searching hides the feed. Coming back to a blank query should be a clean queue, not a
    // screen of tombstones under a timer that has been running the whole time you were
    // reading a definition.
    LaunchedEffect(query.isBlank()) {
        if (query.isNotBlank()) {
            settleTriage()
            selecting = false
            selected = emptySet()
        }
    }
    // Leaving the app does the same. Navigating *within* it — opening a character page,
    // starting Practice — needs no observer: the destination is disposed, `pending` goes with
    // it, and the rescan on re-entry rebuilds the feed without the characters you triaged.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) settleTriage()
            // Permission granted in the system settings comes back with no callback of its own.
            if (event == Lifecycle.Event.ON_START) photosGranted = hasPhotoPermission(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Where the feed was scrolled to, kept across a trip into a character page and back.
    //
    // The LazyColumn's own saved state can't do this on its own: coming back re-runs the photo
    // scan, so the feed is empty at the moment the state is restored, the index clamps to 0,
    // and by the time the rows arrive the position is gone. Tapping a character out of
    // "recently viewed" therefore always dumped you at the top of the screen, several
    // scrolls above the section you were working through. So the anchor is held separately
    // and re-applied once the feed has actually been rebuilt.
    val feedState = rememberLazyListState()
    var anchorIndex by rememberSaveable { mutableIntStateOf(0) }
    var anchorOffset by rememberSaveable { mutableIntStateOf(0) }
    val feedReady = photoFinds != null
    LaunchedEffect(feedReady) {
        if (!feedReady) return@LaunchedEffect
        if (anchorIndex > 0 || anchorOffset > 0) feedState.scrollToItem(anchorIndex, anchorOffset)
        // Track from here on, never while the feed is still building — a "position" measured
        // against a placeholder is what overwrote the real one.
        snapshotFlow { feedState.firstVisibleItemIndex to feedState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                anchorIndex = index
                anchorOffset = offset
            }
    }
    // The feed keeps its place by row key, so a new order would stay parked on whichever
    // tile was on screen — and the saved anchor is an index into the order that just
    // stopped existing. A changed sort opens at the top. Entering the screen is not a
    // change: that would throw away the anchor the effect above just restored.
    var scrollPhotoFeedToTop by remember { mutableStateOf(false) }
    LaunchedEffect(scrollPhotoFeedToTop) {
        if (!scrollPhotoFeedToTop) return@LaunchedEffect
        anchorIndex = 0
        anchorOffset = 0
        feedState.scrollToItem(0)
        anchorIndex = 0
        anchorOffset = 0
        scrollPhotoFeedToTop = false
    }

    // Characters the user recently opened, so the home screen is a quick way back to what
    // they were studying. Re-queried on each entry (navigating back re-enters composition).
    val recentlyViewed by produceState(emptyList<SearchResult>(), rescans) {
        value = withContext(Dispatchers.IO) {
            repository.glyphSummaries(app.userRepository.recentLookups()).filter { glyphPaint.hasGlyph(it.char) }
        }
    }

    // The photo feed's two verbs. Both write immediately — the character really is filed, or
    // really is out of the queue, and the widget hears about it now — but the card stays put,
    // greyed under an Undo target, until the feed settles. Undo is *on the card* rather than
    // in a snackbar: during a run of swipes a snackbar is showing the previous card's message
    // by the time you notice the mistake, and there is only ever one of it.
    //
    // Filing a character also takes it out of the feed, which is a triage queue: a character
    // you've saved is triaged. `recentPhotoFinds` keeps it out on every later load (and would
    // drop it just the same had it been filed from its own page).
    fun triageAdd(find: SearchResult) {
        scope.launch {
            val item = StudyItem.character(find.glyphId)
            val (list, added) = withContext(Dispatchers.IO) {
                val list = app.studyRepository.ensureActiveList()
                list to app.studyRepository.addToListIfAbsent(list.id, item)
            }
            filing.reload()
            PracticeWidgetUpdater.refresh(context)
            pending = pending + (
                find.glyphId to PendingTriage(AddAction) {
                    if (added) withContext(Dispatchers.IO) {
                        app.studyRepository.removeFromList(list.id, item.itemId)
                    }
                    filing.reload()
                    PracticeWidgetUpdater.refresh(context)
                }
                )
        }
    }

    // Swipe-left removes a character from the photo feed without saving it — looked up and
    // discarded, or simply not worth studying. Re-photographing the character brings it back
    // regardless of the undo.
    fun triageDismiss(find: SearchResult) {
        scope.launch {
            val ts = withContext(Dispatchers.IO) { app.userRepository.dismissPhotoWord(find.glyphId) }
            pending = pending + (
                find.glyphId to PendingTriage(RemoveAction) {
                    withContext(Dispatchers.IO) {
                        app.userRepository.undismissPhotoWord(find.glyphId, ts)
                    }
                }
                )
        }
    }

    fun undoTriage(glyphId: String) {
        val triage = pending[glyphId] ?: return
        pending = pending - glyphId          // also restarts the settle timer
        scope.launch { triage.undo() }
    }

    fun exitSelect() {
        selecting = false
        selected = emptySet()
    }

    fun toggleSelected(glyphId: String) {
        selected = if (glyphId in selected) selected - glyphId else selected + glyphId
    }

    // Tombstones carry their own undo. Drop them before a selection exists so a bulk
    // undo isn't racing a tile that's still holding its slot.
    fun onPhotoLongPress(find: SearchResult) {
        if (selecting) {
            toggleSelected(find.glyphId)
            return
        }
        settleTriage()
        selecting = true
        selected = setOf(find.glyphId)
    }

    // What the feed actually shows: the Traditional toggle hides traditional-only characters
    // without touching them, so every bulk verb works on this, never on the hidden ones.
    val showTraditional = app.settings.showTraditionalFinds
    val visibleFinds = photoFinds?.let { filterScripts(it, showTraditional) }
    val hiddenTraditional = photoFinds.orEmpty().size - visibleFinds.orEmpty().size

    // Only the photo feed. Recently viewed is a way back, not part of this queue.
    fun toggleSelectAll() {
        val visible = visibleFinds.orEmpty().map { it.glyphId }
        val all = visible.isNotEmpty() && visible.all { it in selected }
        selected = if (all) emptySet() else visible.toSet()
    }

    fun describeFinds(verb: String, items: List<SearchResult>) =
        if (items.size == 1) "${items[0].char} $verb" else "${items.size} characters $verb"

    fun currentSelection(): List<SearchResult> =
        visibleFinds.orEmpty().filter { it.glyphId in selected }

    fun beginBulk(items: List<SearchResult>) {
        val ids = items.map { it.glyphId }.toSet()
        selecting = false
        selected = emptySet()
        photoFinds = photoFinds?.filterNot { it.glyphId in ids }
    }

    fun addSelected() {
        val items = currentSelection()
        if (items.isEmpty()) return
        beginBulk(items)
        scope.launch {
            // Only what this tap actually added is undone; anything already in the list stays.
            val (list, added) = withContext(Dispatchers.IO) {
                val list = app.studyRepository.ensureActiveList()
                list to items.filter { f -> app.studyRepository.addToListIfAbsent(list.id, StudyItem.character(f.glyphId)) }
            }
            photoFinds = loadPhotoFinds()
            filing.reload()
            PracticeWidgetUpdater.refresh(context)
            if (snackbar.snack(describeFinds("added", items), "Undo")) {
                withContext(Dispatchers.IO) {
                    for (f in added) app.studyRepository.removeFromList(list.id, f.glyphId)
                }
                photoFinds = loadPhotoFinds()
                filing.reload()
                PracticeWidgetUpdater.refresh(context)
            }
        }
    }

    fun archiveSelected() {
        val items = currentSelection()
        if (items.isEmpty()) return
        beginBulk(items)
        scope.launch {
            val undos = withContext(Dispatchers.IO) {
                items.map { f -> app.studyRepository.archive(StudyItem.character(f.glyphId)) }
            }
            photoFinds = loadPhotoFinds()
            PracticeWidgetUpdater.refresh(context)
            if (snackbar.snack(describeFinds("archived everywhere", items), "Undo")) {
                withContext(Dispatchers.IO) { undos.forEach { app.studyRepository.undoArchive(it) } }
                photoFinds = loadPhotoFinds()
                PracticeWidgetUpdater.refresh(context)
            }
        }
    }

    fun dismissSelected() {
        val items = currentSelection()
        if (items.isEmpty()) return
        beginBulk(items)
        scope.launch {
            val stamps = withContext(Dispatchers.IO) {
                items.map { it.glyphId to app.userRepository.dismissPhotoWord(it.glyphId) }
            }
            photoFinds = loadPhotoFinds()
            PracticeWidgetUpdater.refresh(context)
            if (snackbar.snack(describeFinds("dismissed", items), "Undo")) {
                withContext(Dispatchers.IO) {
                    for ((id, ts) in stamps) app.userRepository.undismissPhotoWord(id, ts)
                }
                photoFinds = loadPhotoFinds()
                PracticeWidgetUpdater.refresh(context)
            }
        }
    }

    // Component-compose mode (spec §9 / M3.7): the query's CJK characters are read as
    // PARTS and results are the characters containing all of them (氵青 → 清).
    var composeMode by rememberSaveable { mutableStateOf(false) }
    val composeParts = remember(query) { extractComposeParts(query) }

    // Characters and words are queried together so both sections land in the same frame: if they
    // raced, a words-first frame would put the words header at the top of the LazyColumn and the
    // character rows would then be inserted above the viewport. Carries the query it answers:
    // until the next answer lands the previous results stay up, and "No results" is said only
    // about a finished search.
    val found by produceState(Found(), query, composeMode) {
        val q = query
        fun characters(text: String) = repository.search(text, SEARCH_CHARACTERS).filter { glyphPaint.hasGlyph(it.char) }
        value = when {
            q.isBlank() -> Found(q)
            composeMode && composeParts.isNotEmpty() -> withContext(Dispatchers.IO) {
                Found(q, repository.composeSearch(composeParts, SEARCH_CHARACTERS).filter { glyphPaint.hasGlyph(it.char) })
            }
            else -> withContext(Dispatchers.IO) {
                val hits = Found(q, characters(q), repository.searchWords(q, SEARCH_WORDS))
                if (!hits.isEmpty) hits
                else hits.copy(close = shorterQueries(q).firstOrNull { characters(it).isNotEmpty() || repository.searchWords(it, 1).isNotEmpty() })
            }
        }
    }
    // Opening a result puts the keyboard away: it otherwise sat over the lower results and the
    // lower half of the sheet until dismissed by hand.
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    fun openResult(entry: LookupEntry) {
        keyboard?.hide()
        focus.clearFocus()
        lookupStack.push(entry)
    }

    val searching = query.isNotBlank()
    InkScreen(
        snackbar = snackbar,
        insetBottom = false,
        header = {
            SearchBar(query, onQueryChange, composeMode, composeParts) { composeMode = !composeMode }
        },
        bottomBar = {
            if (selecting && !searching) {
                val count = visibleFinds.orEmpty().count { it.glyphId in selected }
                BulkBar {
                    BulkButton(AddAction, "Add", count, ::addSelected)
                    BulkButton(ArchiveAction, "Archive", count, ::archiveSelected)
                    BulkButton(RemoveAction, "Dismiss", count, ::dismissSelected)
                }
            }
        },
    ) {
        when {
            !searching -> Column(Modifier.fillMaxSize()) {
                val finds = visibleFinds?.let { sortFinds(it, app.settings.photoSort) }
                if (selecting) {
                    // Back leaves the selection first.
                    BackHandler { exitSelect() }
                    val visible = finds.orEmpty()
                    val count = visible.count { it.glyphId in selected }
                    SelectHeader(count, count == visible.size && count > 0, ::exitSelect, ::toggleSelectAll)
                } else {
                    clipSuggestion?.let { clip ->
                        InkButton(
                            "Search the copied $clip", { onQueryChange(clip) },
                            Modifier.padding(start = 10.dp, end = 10.dp, bottom = 6.dp),
                            icon = R.drawable.ic_clipboard_paste, height = 40.dp,
                        )
                    }
                    RecentStrip(recentlyViewed) { lookupStack.push(LookupEntry(glyphId = it.glyphId, displayText = it.char)) }
                    PhotoHeader(
                        count = visibleFinds?.size,
                        sort = app.settings.photoSort,
                        onSort = { next ->
                            if (next != app.settings.photoSort) {
                                app.settings.updatePhotoSort(next)
                                scrollPhotoFeedToTop = true
                            }
                        },
                        definitions = app.settings.showFindDefinitions,
                        onDefinitions = { app.settings.updateShowFindDefinitions(!app.settings.showFindDefinitions) },
                        showTraditional = showTraditional,
                        hiddenTraditional = hiddenTraditional,
                        onTraditional = {
                            // Same as a re-sort: the saved anchor indexes a list that just changed.
                            settleTriage()
                            app.settings.updateShowTraditionalFinds(!showTraditional)
                            scrollPhotoFeedToTop = true
                        },
                        canScan = photosGranted && photoFinds != null,
                        onScan = { rescans++ },
                    )
                }
                PhotoGrid(
                    listState = feedState,
                    granted = photosGranted,
                    finds = finds,
                    hiddenTraditional = hiddenTraditional,
                    pending = pending,
                    scanProgress = scanProgress,
                    definitions = app.settings.showFindDefinitions,
                    onAllow = { requestOrOpenSettings(context, photoPermission) { permissionLauncher.launch(it) } },
                    onStopScan = stopScan,
                    onOpen = { lookupStack.push(LookupEntry(glyphId = it.glyphId, displayText = it.char)) },
                    onAdd = ::triageAdd,
                    onDismiss = ::triageDismiss,
                    onUndo = ::undoTriage,
                    selecting = selecting,
                    selected = selected,
                    onLongPress = ::onPhotoLongPress,
                    onToggle = ::toggleSelected,
                    modifier = Modifier.weight(1f),
                )
                if (!finds.isNullOrEmpty()) {
                    Text(
                        if (selecting) "tap to select or deselect" else "hold to select, drag right to add, left to dismiss",
                        Modifier.fillMaxWidth().topRule().padding(horizontal = 12.dp, vertical = 6.dp),
                        style = Type.caption, color = Ink.colors.muted, textAlign = TextAlign.End,
                    )
                }
            }
            found.isEmpty && found.query != query -> Loading("Searching")
            found.isEmpty -> StateRow(
                R.drawable.ic_search_x,
                "No results for “$query”",
                Modifier.padding(10.dp),
                caption = when {
                    composeMode && composeParts.isNotEmpty() -> "no character has all of these parts"
                    else -> found.close?.let { "close: $it" }
                },
                action = if (found.close != null) "Search" else null,
                onAction = { found.close?.let(onQueryChange) },
            )
            else -> Results(found, filing, ::openResult)
        }
    }
}

private data class Found(
    val query: String? = null,
    val characters: List<SearchResult> = emptyList(),
    val words: List<WordHit> = emptyList(),
    /** A shorter query that does find something, when this one finds nothing. */
    val close: String? = null,
) {
    val isEmpty get() = characters.isEmpty() && words.isEmpty()
}

private const val SEARCH_CHARACTERS = 50
private const val SEARCH_WORDS = 50

private fun shorterQueries(query: String): List<String> =
    (1..3).map { query.trim().dropLast(it).trim() }.filter { it.length >= 2 }

private fun hasPhotoPermission(context: Context) =
    ContextCompat.checkSelfPermission(context, photoPermission) == PackageManager.PERMISSION_GRANTED

/** How long the feed must sit still — no swipe, no undo — before the cards that have been
 * triaged actually leave, when nothing else has settled them first. Long enough to reconsider
 * a mis-swipe, and long enough that a run of quick swipes reflows the grid **once**, at the
 * end, rather than shuffling every remaining tile into a new position under the finger after
 * each one. Leaving the feed — a search, a rescan, another screen, another app — settles it
 * sooner, because by then you are no longer looking at the cards. */
private const val TRIAGE_SETTLE_MS = 10_000L

/**
 * A photo find that has been triaged but is still on screen: the write already happened, the
 * tile is holding its slot greyed out under an Undo target, and [undo] reverses the write if
 * the user takes it back before the feed settles.
 */
private data class PendingTriage(val action: SwipeAction, val undo: suspend () -> Unit)

@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit, byParts: Boolean, parts: List<String>, onByParts: () -> Unit) {
    val colors = Ink.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InkField(
            query, onQuery,
            if (byParts) "Parts, such as 氵青" else "Character, pinyin or English",
            Modifier.weight(1f), icon = R.drawable.ic_search, onClear = { onQuery("") },
        )
        Box(
            Modifier.size(42.dp).clip(ControlShape).background(if (byParts) colors.accent else colors.control)
                .toggleable(byParts, role = Role.Switch) { onByParts() },
            contentAlignment = Alignment.Center,
        ) { LineIcon(R.drawable.ic_blocks, "Find by parts", 18.dp, if (byParts) colors.onAccent else colors.ink) }
    }
    if (byParts && query.isNotBlank()) {
        Text(
            withCjk(if (parts.isEmpty()) "No parts typed yet, so this searches as usual" else "Characters that contain ${parts.joinToString(" and ")}"),
            Modifier.padding(start = 14.dp, end = 14.dp, bottom = 6.dp), style = Type.body, color = colors.muted,
        )
    }
}

private enum class Kind(val label: String) { ALL("All"), CHARACTERS("Characters"), WORDS("Words") }

/** A search stops at a limit, and a count that reached it says so. */
private fun counted(n: Int, limit: Int) = if (n >= limit) "$limit+" else "$n"

@Composable
private fun Results(found: Found, filing: Filing, onOpen: (LookupEntry) -> Unit) {
    var kind by rememberSaveable { mutableStateOf(Kind.ALL) }
    var sort by rememberSaveable { mutableStateOf(PhotoSort.RECENT) }
    val characters = if (kind == Kind.WORDS) emptyList() else sortFinds(found.characters, sort)
    val words = when {
        kind == Kind.CHARACTERS -> emptyList()
        // The other two orders are the one the words arrive in, commonest first.
        sort == PhotoSort.HSK -> found.words.sortedWith(compareBy(nullsLast()) { it.hsk })
        else -> found.words
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val counts = mapOf(
                    Kind.ALL to "", Kind.CHARACTERS to " " + counted(found.characters.size, SEARCH_CHARACTERS),
                    Kind.WORDS to " " + counted(found.words.size, SEARCH_WORDS),
                )
                for (option in Kind.entries) {
                    val on = option == kind
                    Box(
                        Modifier.heightIn(min = 36.dp).clip(ControlShape)
                            .background(if (on) Ink.colors.accent else Ink.colors.control)
                            .selectable(on, role = Role.Tab) { kind = option }.padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(option.label + counts[option], style = Type.button, color = if (on) Ink.colors.onAccent else Ink.colors.ink) }
                }
            }
            SortChoice(sort, { sort = it }, relevance = true)
        }
        // Re-pinned to the top on every change: the list otherwise keeps its place by row key, and
        // rows added above that row end up off screen.
        val listState = rememberLazyListState()
        LaunchedEffect(found, kind, sort) { listState.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            items(characters, key = { it.glyphId }) { r ->
                val add = { filing.add(StudyItem.character(r.glyphId), r.char); Unit }
                SwipeRow(rightAction = AddAction, onSwipeRight = add) { CharacterResult(r, filing.has(r.glyphId), add, onOpen) }
            }
            if (words.isNotEmpty()) {
                if (characters.isNotEmpty()) item(key = "words") { BandTitle("Words", inset = 12.dp) }
                items(words, key = { it.id }) { w ->
                    val add = { filing.add(StudyItem.word(w.id), w.simp); Unit }
                    SwipeRow(rightAction = AddAction, onSwipeRight = add) {
                        WordRow(
                            w.simp, w.pinyin, w.gloss, minHeight = 40.dp, otherForm = w.trad.takeIf { it != w.simp },
                            onClick = { onOpen(LookupEntry(wordId = w.id, displayText = w.simp)) },
                        ) { AddMark(filing.has(w.id), w.simp, add) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CharacterResult(r: SearchResult, filed: Boolean, onAdd: () -> Unit, onOpen: (LookupEntry) -> Unit) {
    Row(
        Modifier.fillMaxWidth().topRule().clickable { onOpen(LookupEntry(glyphId = r.glyphId, displayText = r.char)) }
            .heightIn(min = 46.dp).padding(start = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrushGlyph(r.char, 34.dp, parts = true)
        r.tradChar?.let { Hanzi(it, 17, color = Ink.colors.muted) }
        Pinyin(r.primaryPinyin.orEmpty(), 16, Modifier.widthIn(min = 44.dp, max = 90.dp))
        Text(r.definition?.let { displayGloss(it) }.orEmpty(), Modifier.weight(1f), style = Type.row, maxLines = 1, overflow = TextOverflow.Ellipsis)
        AddMark(filed, r.char, onAdd)
    }
}

@Composable
private fun RecentStrip(recent: List<SearchResult>, onOpen: (SearchResult) -> Unit) {
    if (recent.isEmpty()) return
    LazyRow(
        Modifier.fillMaxWidth().padding(bottom = 6.dp).semantics { contentDescription = "Recently viewed" },
        contentPadding = PaddingValues(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(recent, key = { it.glyphId }) { r ->
            Box(
                Modifier.size(width = 44.dp, height = 40.dp).clip(ControlShape).border(1.dp, Ink.colors.line, ControlShape).clickable { onOpen(r) },
                contentAlignment = Alignment.Center,
            ) { Hanzi(r.char, 20) }
        }
    }
}

@Composable
private fun PhotoHeader(
    count: Int?,
    sort: PhotoSort,
    onSort: (PhotoSort) -> Unit,
    definitions: Boolean,
    onDefinitions: () -> Unit,
    showTraditional: Boolean,
    hiddenTraditional: Int,
    onTraditional: () -> Unit,
    canScan: Boolean,
    onScan: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().topRule().heightIn(min = 40.dp).padding(start = 12.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("From your photos", Modifier.weight(1f, fill = false), style = Type.rowStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (count != null && count > 0) Text("$count", style = Type.rowStrong, color = Ink.colors.muted)
        }
        SortChoice(sort, onSort) { close ->
            InkMenuItem("Pinyin and meaning", { close(); onDefinitions() }, R.drawable.ic_list, selected = definitions)
            InkMenuItem(
                if (!showTraditional && hiddenTraditional > 0) "Traditional, $hiddenTraditional hidden" else "Traditional",
                { close(); onTraditional() }, R.drawable.ic_layers, selected = showTraditional,
            )
        }
        IconAction(R.drawable.ic_refresh_cw, "Scan photos again", onScan, tint = Ink.colors.muted, enabled = canScan, iconSize = 17.dp)
    }
}

private fun PhotoSort.label(relevance: Boolean): String = when (this) {
    PhotoSort.RECENT -> if (relevance) "Best match" else "Recent"
    PhotoSort.HSK -> "HSK"
    PhotoSort.FREQUENCY -> "Frequency"
}

@Composable
private fun SortChoice(
    sort: PhotoSort,
    onSort: (PhotoSort) -> Unit,
    relevance: Boolean = false,
    more: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        ChoiceText(sort.label(relevance), { open = true }, "Sort")
        InkMenu(open, { open = false }) {
            for (option in PhotoSort.entries) {
                InkMenuItem(option.label(relevance), { open = false; onSort(option) }, selected = option == sort)
            }
            if (more != null) {
                Box(Modifier.fillMaxWidth().topRule().padding(top = 1.dp))
                more { open = false }
            }
        }
    }
}

@Composable
private fun SelectHeader(count: Int, all: Boolean, onClose: () -> Unit, onToggleAll: () -> Unit) {
    Row(Modifier.fillMaxWidth().topRule().heightIn(min = 42.dp).padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(R.drawable.ic_x, "Done selecting", onClose)
        Text("$count selected", Modifier.weight(1f), style = Type.rowStrong, maxLines = 1)
        InkButton(if (all) "None" else "All", onToggleAll, onClickLabel = if (all) "Select none" else "Select all")
    }
}

/**
 * What the camera roll turned up, as a triage queue: keep or drop, on characters photographed
 * minutes ago.
 *
 * A triaged tile doesn't vanish: it stays in [finds], listed in [pending], greyed out under an
 * Undo target until the queue settles (see [TRIAGE_SETTLE_MS]). So the grid you are swiping
 * across holds still while you swipe it. [finds] is null while the scan is still running.
 */
@Composable
private fun PhotoGrid(
    listState: LazyListState,
    granted: Boolean,
    finds: List<SearchResult>?,
    hiddenTraditional: Int,
    pending: Map<String, PendingTriage>,
    scanProgress: Pair<Int, Int>?,
    definitions: Boolean,
    onAllow: () -> Unit,
    onStopScan: (() -> Unit)?,
    onOpen: (SearchResult) -> Unit,
    onAdd: (SearchResult) -> Unit,
    onDismiss: (SearchResult) -> Unit,
    onUndo: (String) -> Unit,
    selecting: Boolean,
    selected: Set<String>,
    onLongPress: (SearchResult) -> Unit,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = Modifier.padding(horizontal = 10.dp)
    if (!granted) {
        Box(modifier) { StateRow(R.drawable.ic_image_off, "Photo access is off", state, tint = Ink.colors.warn, action = "Allow", onAction = onAllow) }
        return
    }
    if (finds == null) {
        val title = scanProgress?.takeIf { it.second > 0 }?.let { (done, total) -> "Scanning photo $done of $total" } ?: "Looking for new photos"
        Box(modifier) {
            StateRow(R.drawable.ic_loader_circle, title, state, tint = Ink.colors.accent, action = onStopScan?.let { "Stop" }, onAction = { onStopScan?.invoke() })
        }
        return
    }
    if (finds.isEmpty()) {
        Box(modifier) {
            StateRow(
                R.drawable.ic_image,
                if (hiddenTraditional > 0) "Only traditional characters, hidden" else "No new characters in your photos",
                state,
                caption = if (hiddenTraditional > 0) "$hiddenTraditional of them, shown from the sort menu" else "photos taken from here on are read when this tab opens",
            )
        }
        return
    }

    // Android's back-gesture strip owns the outer edge of both sides of the screen: a drag that
    // STARTS there belongs to the system, so a tile under it could not be swiped at all. Inset
    // the grid by whatever this device actually reserves (0 on 3-button navigation). Reserving
    // it here is better than asking for it back with systemGestureExclusion(), which is capped
    // at 200dp per edge for the whole window.
    val gestures = WindowInsets.systemGestures.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val edge = maxOf(gestures.calculateLeftPadding(direction), gestures.calculateRightPadding(direction)) / 2
    val line = Ink.colors.line
    BoxWithConstraints(modifier) {
        val columns = ((maxWidth - edge * 2) / TILE_WIDTH).toInt().coerceAtLeast(4)
        // Chunked rows rather than a LazyVerticalGrid, so the anchor that restores the scroll
        // position is one index into one column.
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(horizontal = edge)) {
            items(finds.chunked(columns), key = { it.first().glyphId }) { row ->
                Row(Modifier.fillMaxWidth().topRule().height(IntrinsicSize.Min)) {
                    row.forEachIndexed { i, find ->
                        Box(
                            Modifier.weight(1f).fillMaxHeight().drawBehind {
                                if (i > 0) drawLine(line, Offset.Zero, Offset(0f, size.height), 1.dp.toPx())
                            },
                        ) {
                            val triaged = pending[find.glyphId]
                            val chosen = find.glyphId in selected
                            if (triaged != null) {
                                TriagedTile(find, definitions, triaged.action) { onUndo(find.glyphId) }
                            } else {
                                SwipeTile(
                                    key = find.glyphId,
                                    rightAction = AddAction.takeIf { !selecting },
                                    leftAction = RemoveAction.takeIf { !selecting },
                                    onSwipeRight = if (selecting) null else ({ onAdd(find) }),
                                    onSwipeLeft = if (selecting) null else ({ onDismiss(find) }),
                                    onClick = { if (selecting) onToggle(find.glyphId) else onOpen(find) },
                                    onLongClick = { onLongPress(find) },
                                    modifier = if (selecting) Modifier.semantics { this.selected = chosen } else Modifier,
                                ) {
                                    Box(if (selecting && chosen) Modifier.background(Ink.colors.accentSoft) else Modifier) {
                                        FindTile(find, definitions)
                                        if (selecting) CheckMark(chosen, Modifier.align(Alignment.TopEnd).padding(3.dp))
                                    }
                                }
                            }
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

private val TILE_WIDTH = 60.dp

@Composable
private fun FindTile(find: SearchResult, definitions: Boolean) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = if (definitions) 74.dp else 54.dp).padding(horizontal = 2.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Hanzi(find.char, 30)
        if (definitions) {
            Pinyin(find.primaryPinyin.orEmpty(), 13)
            Text(
                find.definition?.let { shortGloss(displayGloss(it)) }.orEmpty(),
                style = Type.small, color = Ink.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * A tile whose character has been triaged and is waiting to leave. It keeps its slot, and the
 * character stays visible under the wash, faded rather than replaced, so you can still see
 * *which* one you just swiped. Tapping anywhere on it takes the action back.
 */
@Composable
private fun TriagedTile(find: SearchResult, definitions: Boolean, action: SwipeAction, onUndo: () -> Unit) {
    Box(
        Modifier.background(action.color.copy(alpha = 0.16f)).clickable(onClickLabel = "Undo ${action.label}", onClick = onUndo),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.alpha(0.28f)) { FindTile(find, definitions) }
        LineIcon(R.drawable.ic_undo_2, "Undo", 26.dp, action.color)
    }
}
