package com.hanzidictionary.app.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.core.content.res.ResourcesCompat
import android.graphics.Paint
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanzidictionary.app.audio.MandarinTts
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.LookupEntry
import com.hanzidictionary.core.PhotoSort
import com.hanzidictionary.core.SearchResult
import com.hanzidictionary.core.sortFinds
import com.hanzidictionary.core.SourceInfo
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.WordHit
import com.hanzidictionary.core.displayGloss
import com.hanzidictionary.core.extractComposeParts
import com.hanzidictionary.core.hanziRun
import com.hanzidictionary.core.filterScripts
import com.hanzidictionary.core.isTraditionalOnly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    repository: HanziRepository,
    query: String,
    onQueryChange: (String) -> Unit,
    lookupStack: LookupStack,
    tts: MandarinTts,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    // Which density the home feed is in. Saveable so flipping to definitions, opening a
    // character and coming back doesn't silently snap you into tiles again.
    var showDefinitions by rememberSaveable { mutableStateOf(false) }

    var showAttributions by remember { mutableStateOf(false) }
    if (showAttributions) {
        AttributionsDialog(repository, onDismiss = { showAttributions = false })
    }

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

    // Swipe-right anywhere on this screen files the item into the active list, creating
    // the default one the first time so the gesture always has a destination (spec §17).
    var activeListName by remember { mutableStateOf<String?>(null) }
    var listRefresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(listRefresh) {
        activeListName = withContext(Dispatchers.IO) {
            app.studyRepository.activeListId()?.let { id ->
                app.studyRepository.lists().firstOrNull { it.id == id }?.name
            }
        }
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
        withContext(Dispatchers.IO) {
            app.scanLock.withLock {
                app.createPhotoScanner().scanNewPhotos { done, total -> scanProgress = done to total }
            }
        }
        photoFinds = loadPhotoFinds()
    }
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

    // Filing a search hit into the active list. Undo lives in the snackbar here because the
    // row itself doesn't change — nothing leaves the results list when you save from it.
    fun fileAway(item: StudyItem, label: String) {
        scope.launch {
            val (list, added) = withContext(Dispatchers.IO) {
                val list = app.studyRepository.ensureActiveList()
                list to app.studyRepository.addToListIfAbsent(list.id, item)
            }
            if (!added) {
                snackbar.snack("$label is already in ${list.name}")
                return@launch
            }
            photoFinds = photoFinds?.filterNot { it.glyphId == item.itemId }
            listRefresh++
            PracticeWidgetUpdater.refresh(context)
            if (snackbar.snack("Added $label to ${list.name}", action = "Undo")) {
                withContext(Dispatchers.IO) {
                    app.studyRepository.removeFromList(list.id, item.itemId)
                }
                photoFinds = loadPhotoFinds()
                PracticeWidgetUpdater.refresh(context)
            }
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
            listRefresh++
            PracticeWidgetUpdater.refresh(context)
            pending = pending + (
                find.glyphId to PendingTriage(AddAction) {
                    if (added) withContext(Dispatchers.IO) {
                        app.studyRepository.removeFromList(list.id, item.itemId)
                    }
                    listRefresh++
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
        if (items.size == 1) "$verb ${items[0].char}" else "$verb ${items.size} items"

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
            listRefresh++
            PracticeWidgetUpdater.refresh(context)
            if (snackbar.snack(describeFinds("Added", items), "Undo")) {
                withContext(Dispatchers.IO) {
                    for (f in added) app.studyRepository.removeFromList(list.id, f.glyphId)
                }
                photoFinds = loadPhotoFinds()
                listRefresh++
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
            if (snackbar.snack(describeFinds("Archived", items), "Undo")) {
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
            if (snackbar.snack(describeFinds("Dismissed", items), "Undo")) {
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
    var composeMode by remember { mutableStateOf(false) }
    val composeParts = remember(query) { extractComposeParts(query) }

    // Characters and words are queried together so both sections land in the same frame:
    // if they raced, a words-first frame would put the words header at the top of the
    // LazyColumn and the character rows would then be inserted above the viewport.
    // Carries the query it answers: until the next answer lands the previous results stay up,
    // and "No results" is said only about a finished search.
    val (answered, results, wordHits) = produceState(
        initialValue = Triple<String?, List<SearchResult>, List<WordHit>>(null, emptyList(), emptyList()),
        query, composeMode,
    ) {
        val q = query
        value = when {
            q.isBlank() -> Triple(q, emptyList(), emptyList())
            composeMode && composeParts.isNotEmpty() -> withContext(Dispatchers.IO) {
                Triple(q, repository.composeSearch(composeParts).filter { glyphPaint.hasGlyph(it.char) }, emptyList())
            }
            else -> withContext(Dispatchers.IO) {
                Triple(q, repository.search(q).filter { glyphPaint.hasGlyph(it.char) }, repository.searchWords(q))
            }
        }
    }.value
    // Opening a result puts the keyboard away: it otherwise sat over the lower results and the
    // lower half of the sheet until dismissed by hand.
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    fun openResult(entry: LookupEntry) {
        keyboard?.hide()
        focus.clearFocus()
        lookupStack.push(entry)
    }

    val bulkCount = visibleFinds.orEmpty().count { it.glyphId in selected }
    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbar) },
        bottomBar = {
            if (selecting && query.isBlank()) {
                // Already laid out above the nav bar by the tab scaffold, so the default
                // bar insets would pad for a system bar that isn't behind this one.
                BottomAppBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
                    BulkBarButton(AddAction, "Add", bulkCount, ::addSelected)
                    BulkBarButton(ArchiveAction, "Archive", bulkCount, ::archiveSelected)
                    BulkBarButton(RemoveAction, "Dismiss", bulkCount, ::dismissSelected)
                }
            }
        },
        topBar = {
            val eth = EthanTheme.colors
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = eth.paper1,
                    titleContentColor = eth.ink900,
                ),
                title = {
                    Text(
                        "Dictionary",
                        fontFamily = Piazzolla,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        fontSize = 20.sp,
                        color = eth.ink900,
                    )
                },
                actions = {
                    IconButton(onClick = { showAttributions = true }) {
                        Icon(Icons.Filled.Info, contentDescription = "Data sources", tint = eth.textFaint)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = FEED_EDGE_PADDING)) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                label = { Text("Character, pinyin, or English") },
                singleLine = true,
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            )
            // The compose-mode chip appears only when the query holds usable parts
            // (spec §9's "compose-search as mode chip").
            if (composeParts.isNotEmpty()) {
                FilterChip(
                    selected = composeMode,
                    onClick = { composeMode = !composeMode },
                    label = { Text(if (composeMode) "Contains parts: ${composeParts.joinToString(" ")}" else "Find by parts") },
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }

            if (query.isBlank()) {
                PhotoFeed(
                    listState = feedState,
                    granted = photosGranted,
                    finds = visibleFinds,
                    pending = pending,
                    scanProgress = scanProgress,
                    recentlyViewed = recentlyViewed,
                    activeListName = activeListName,
                    clipSuggestion = clipSuggestion,
                    showDefinitions = showDefinitions,
                    onToggleDefinitions = { showDefinitions = !showDefinitions },
                    sort = app.settings.photoSort,
                    onSortChange = { next ->
                        if (next != app.settings.photoSort) {
                            app.settings.updatePhotoSort(next)
                            anchorIndex = 0
                            anchorOffset = 0
                            scrollPhotoFeedToTop = true
                        }
                    },
                    showTraditional = showTraditional,
                    hiddenTraditional = hiddenTraditional,
                    onToggleTraditional = {
                        // Same as a re-sort: the saved anchor indexes a list that just
                        // changed, and a hidden character can't stay selected.
                        settleTriage()
                        app.settings.updateShowTraditionalFinds(!showTraditional)
                        if (showTraditional) {
                            val hidden = photoFinds.orEmpty().filter { it.isTraditionalOnly }.map { it.glyphId }
                            selected = selected - hidden.toSet()
                        }
                        anchorIndex = 0
                        anchorOffset = 0
                        scrollPhotoFeedToTop = true
                    },
                    repository = repository,
                    tts = tts,
                    lookupStack = lookupStack,
                    onArchived = { label ->
                        scope.launch { snackbar.snack("Archived $label") }
                    },
                    onUseClipboard = { onQueryChange(it) },
                    onAllow = { requestOrOpenSettings(context, photoPermission) { permissionLauncher.launch(it) } },
                    onRescan = { rescans++ },
                    onAdd = ::triageAdd,
                    onDismiss = ::triageDismiss,
                    onUndo = ::undoTriage,
                    selecting = selecting,
                    selected = selected,
                    onLongPress = ::onPhotoLongPress,
                    onToggle = ::toggleSelected,
                    onExitSelect = ::exitSelect,
                    onToggleSelectAll = ::toggleSelectAll,
                )
            } else if (answered != query && results.isEmpty() && wordHits.isEmpty()) {
                Text(
                    "Searching…",
                    modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
                    textAlign = TextAlign.Center,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (results.isEmpty() && wordHits.isEmpty()) {
                Text(
                    "No results for “$query”.",
                    modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
                    textAlign = TextAlign.Center,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                // Spec §9 ranking: characters (exact/pinyin/English) first, then words.
                // The two searches land at different times; if word hits render first,
                // LazyColumn anchors scroll to the words header and character rows added
                // above it end up off-screen — so re-pin to the top on every result change.
                val listState = rememberLazyListState()
                LaunchedEffect(results, wordHits) { listState.scrollToItem(0) }
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    items(results, key = { it.glyphId }) { r ->
                        SwipeRow(
                            rightAction = AddAction,
                            onSwipeRight = { fileAway(StudyItem.character(r.glyphId), r.char) },
                        ) {
                            ItemRow(
                                text = r.char,
                                secondaryText = r.tradChar,
                                pinyin = r.primaryPinyin,
                                gloss = r.definition?.let { displayGloss(it) },
                                onClick = { openResult(LookupEntry(glyphId = r.glyphId, displayText = r.char)) },
                            )
                        }
                        HorizontalDivider()
                    }
                    if (wordHits.isNotEmpty()) {
                        item(key = "words-header") {
                            Text(
                                "Words",
                                Modifier.padding(top = 10.dp, bottom = 2.dp),
                                fontSize = 12.sp,
                                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        items(wordHits, key = { it.id }) { w ->
                            SwipeRow(
                                rightAction = AddAction,
                                onSwipeRight = { fileAway(StudyItem.word(w.id), w.simp) },
                            ) {
                                ItemRow(
                                    text = w.simp,
                                    secondaryText = w.trad.takeIf { it != w.simp },
                                    pinyin = w.pinyin,
                                    gloss = w.gloss,
                                    glossLines = 1,
                                    onClick = { openResult(LookupEntry(wordId = w.id, displayText = w.simp)) },
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

private fun hasPhotoPermission(context: Context) =
    ContextCompat.checkSelfPermission(context, photoPermission) == PackageManager.PERMISSION_GRANTED

/** The screen's own horizontal padding. Named because the photo feed has to know how much
 * of the system's gesture strip this already clears (see [PhotoFeed]). */
private val FEED_EDGE_PADDING = 16.dp

/** Characters per row in the compact tile grid. Four rather than five because these tiles are
 * *dragged*, not just tapped: a wider tile lets the finger go down further from the screen
 * edge, and how much room it has on that side is exactly what decides whether the swipe can
 * reach its commit distance (see [SwipeTile]). */
private const val FEED_COLUMNS = 4

/** How long the feed must sit still — no swipe, no undo — before the cards that have been
 * triaged actually leave, when nothing else has settled them first. Long enough to reconsider
 * a mis-swipe, and long enough that a run of quick swipes reflows the grid **once**, at the
 * end, rather than shuffling every remaining tile into a new position under the finger after
 * each one. Leaving the feed — a search, a rescan, another screen, another app — settles it
 * sooner, because by then you are no longer looking at the cards. */
private const val TRIAGE_SETTLE_MS = 10_000L

/** The undo affordance on a triaged card. A glyph rather than a Material icon: the swipe
 * verbs are already drawn as text marks (＋, ✕), and material-icons-extended isn't a
 * dependency. */
private const val UNDO_MARK = "↺"

/**
 * A photo find that has been triaged but is still on screen: the write already happened, the
 * tile is holding its slot greyed out under an Undo target, and [undo] reverses the write if
 * the user takes it back before the feed settles.
 */
private data class PendingTriage(val action: SwipeAction, val undo: suspend () -> Unit)

/**
 * The opening screen: everything the camera roll turned up, plus what you looked at recently.
 *
 * Two densities, one switch. By default each character is a bare **tile** — the glyph and
 * nothing else — because this feed is a triage queue: you are deciding *keep or drop* on
 * characters you photographed minutes ago, and you recognise them by shape. A full-width row
 * per character spent an entire line on one glyph and a word of pinyin. **Show definitions**
 * flips both sections back to rows carrying pinyin *and* meaning, for when you're reading
 * rather than triaging.
 *
 * Section headers stick to the top as you scroll, so a screen of bare glyphs always says
 * which pile you're looking at.
 *
 * A triaged card doesn't vanish: it stays in [finds], listed in [pending], greyed out under
 * an Undo target until the queue settles (see [TRIAGE_SETTLE_MS]). So the grid you are
 * swiping across holds still while you swipe it.
 *
 * finds == null means the scan is still running.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoFeed(
    listState: LazyListState,
    granted: Boolean,
    finds: List<SearchResult>?,
    pending: Map<String, PendingTriage>,
    scanProgress: Pair<Int, Int>?,
    recentlyViewed: List<SearchResult>,
    activeListName: String?,
    clipSuggestion: String?,
    showDefinitions: Boolean,
    onToggleDefinitions: () -> Unit,
    sort: PhotoSort,
    onSortChange: (PhotoSort) -> Unit,
    showTraditional: Boolean,
    hiddenTraditional: Int,
    onToggleTraditional: () -> Unit,
    repository: HanziRepository,
    tts: MandarinTts,
    lookupStack: LookupStack,
    onArchived: (String) -> Unit,
    onUseClipboard: (String) -> Unit,
    onAllow: () -> Unit,
    onRescan: () -> Unit,
    onAdd: (SearchResult) -> Unit,
    onDismiss: (SearchResult) -> Unit,
    onUndo: (String) -> Unit,
    selecting: Boolean,
    selected: Set<String>,
    onLongPress: (SearchResult) -> Unit,
    onToggle: (String) -> Unit,
    onExitSelect: () -> Unit,
    onToggleSelectAll: () -> Unit,
) {
    // Back leaves the selection first. The query-clearing handler above this feed only
    // applies once the feed itself is gone.
    BackHandler(enabled = selecting) { onExitSelect() }
    val orderedFinds = finds?.let { sortFinds(it, sort) }
    val visibleIds = orderedFinds?.map { it.glyphId }.orEmpty()
    val selectedCount = visibleIds.count { it in selected }
    val allSelected = visibleIds.isNotEmpty() && selectedCount == visibleIds.size
    val openFind: (SearchResult) -> Unit = { f ->
        lookupStack.push(LookupEntry(glyphId = f.glyphId, displayText = f.char))
    }
    val muted = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
    // Android's back-gesture strip owns the outer ~28dp of both screen edges: a drag that
    // STARTS there belongs to the system, which is why the first and last tile columns could
    // not be swiped at all however far you dragged them — the app never saw the gesture.
    // Inset the feed by whatever this device actually reserves (0 on 3-button navigation) so
    // no tile ever sits under the strip. Reserving it in the feed is better than asking for
    // it back with systemGestureExclusion(), which is capped at 200dp per edge for the whole
    // window — nowhere near a scrolling grid's worth of rows.
    val gestureInsets = WindowInsets.systemGestures.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val edgeInset = maxOf(
        gestureInsets.calculateLeftPadding(layoutDirection),
        gestureInsets.calculateRightPadding(layoutDirection),
    ) - FEED_EDGE_PADDING
    val gestureGap = edgeInset.coerceAtLeast(0.dp)
    // Bottom inset so the last row of tiles can be scrolled clear of the floating Practice
    // button instead of sitting permanently underneath it.
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = gestureGap, end = gestureGap, bottom = 76.dp),
    ) {
        clipSuggestion?.let { s ->
            item(key = "clipboard") {
                AssistChip(
                    onClick = { onUseClipboard(s) },
                    label = { Text("From clipboard: $s") },
                )
            }
        }
        stickyHeader(key = "photos-header") {
            // The sort joins this pinned header on its own row: the title row already
            // holds the definitions switch and the rescan button, and a third control
            // doesn't fit beside them. The select chrome replaces that title row rather
            // than becoming its own list item — a row inserted above the finds would
            // shift the saved scroll anchor onto a different character.
            Column(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background),
            ) {
                if (selecting && orderedFinds != null) {
                    SelectModeHeader(selectedCount, allSelected, onExitSelect, onToggleSelectAll)
                } else {
                    FeedHeader("From your photos") {
                        // The one control that changes what every row below looks like sits in the
                        // header that's pinned while you scroll them.
                        FilterChip(
                            selected = showDefinitions,
                            onClick = onToggleDefinitions,
                            label = { Text("Definitions", fontSize = 12.sp) },
                        )
                        IconButton(onClick = onRescan, enabled = granted && orderedFinds != null) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Scan photos again")
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PhotoSortButton(sort, onSortChange)
                    Spacer(Modifier.weight(1f))
                    // Checked = traditional-only characters are listed. Off, the count says
                    // how many are being held back, so nothing vanishes without a trace.
                    FilterChip(
                        selected = showTraditional,
                        onClick = onToggleTraditional,
                        label = {
                            Text(
                                if (showTraditional || hiddenTraditional == 0) "Traditional"
                                else "Traditional · $hiddenTraditional hidden",
                                fontSize = 12.sp,
                            )
                        },
                    )
                }
            }
        }
        when {
            !granted -> item(key = "grant") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Scan recent photos for characters.", fontSize = 13.sp, color = muted)
                    TextButton(onClick = onAllow) { Text("Allow") }
                }
            }
            orderedFinds == null -> item(key = "scanning") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val p = scanProgress
                    if (p != null && p.second > 0) {
                        LinearProgressIndicator(
                            progress = p.first.toFloat() / p.second,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("Scanning photo ${p.first} of ${p.second}…", fontSize = 12.sp, color = muted)
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Scanning recent photos…", fontSize = 12.sp, color = muted)
                    }
                }
            }
            orderedFinds.isEmpty() -> item(key = "empty") {
                Text(
                    "No characters in recent photos yet. Photograph something with Chinese " +
                        "text on it, then tap ↻.",
                    fontSize = 13.sp,
                    color = muted,
                )
            }
            else -> {
                item(key = "swipe-hint") {
                    val destination = activeListName?.let { "“$it”" } ?: "your list"
                    Text(
                        when {
                            selecting -> "Tap a character to select or deselect it."
                            showDefinitions ->
                                "Swipe right to add to $destination, left to remove. " +
                                    "Tap $UNDO_MARK to undo. Hold to select several."
                            else ->
                                "Drag a character to the edge of the screen — right adds it to " +
                                    "$destination, left removes it. Tap $UNDO_MARK to undo. " +
                                    "Hold to select several."
                        },
                        fontSize = 12.sp,
                        color = muted,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                if (showDefinitions) {
                    items(orderedFinds, key = { it.glyphId }) { f ->
                        val triaged = pending[f.glyphId]
                        if (triaged != null) {
                            ItemRow(
                                text = f.char,
                                pinyin = f.primaryPinyin,
                                gloss = f.definition?.let { displayGloss(it) },
                                glossLines = 1,
                                dimmed = true,
                                onClick = { onUndo(f.glyphId) },
                                trailing = {
                                    TextButton(onClick = { onUndo(f.glyphId) }) {
                                        Text("$UNDO_MARK Undo", color = triaged.action.color)
                                    }
                                },
                            )
                        } else {
                            val swiping = !selecting
                            SwipeRow(
                                rightAction = if (swiping) AddAction else null,
                                leftAction = if (swiping) RemoveAction else null,
                                onSwipeRight = if (swiping) { { onAdd(f) } } else null,
                                onSwipeLeft = if (swiping) { { onDismiss(f) } } else null,
                                onClick = { if (selecting) onToggle(f.glyphId) else openFind(f) },
                                onLongClick = { onLongPress(f) },
                            ) {
                                SelectableRow(selecting, f.glyphId in selected, { onToggle(f.glyphId) }) {
                                    ItemRow(
                                        text = f.char,
                                        pinyin = f.primaryPinyin,
                                        gloss = f.definition?.let { displayGloss(it) },
                                        glossLines = 1,
                                        onClick = { if (selecting) onToggle(f.glyphId) else openFind(f) },
                                        ownClick = false,
                                    )
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                } else {
                    // Chunked into fixed rows rather than a LazyVerticalGrid: a grid can't
                    // nest inside this LazyColumn (unbounded height), and the column is what
                    // gives the section headers their stickiness.
                    items(orderedFinds.chunked(FEED_COLUMNS), key = { it.first().glyphId }) { row ->
                        TileRow(row) { f ->
                            val triaged = pending[f.glyphId]
                            if (triaged != null) {
                                TriagedTile(f.char, triaged.action) { onUndo(f.glyphId) }
                            } else {
                                val swiping = !selecting
                                val chosen = f.glyphId in selected
                                SwipeTile(
                                    key = f.glyphId,
                                    rightAction = if (swiping) AddAction else null,
                                    leftAction = if (swiping) RemoveAction else null,
                                    onSwipeRight = if (swiping) { { onAdd(f) } } else null,
                                    onSwipeLeft = if (swiping) { { onDismiss(f) } } else null,
                                    onClick = { if (selecting) onToggle(f.glyphId) else openFind(f) },
                                    onLongClick = { onLongPress(f) },
                                    modifier = if (selecting) {
                                        Modifier.semantics { this.selected = chosen }
                                    } else {
                                        Modifier
                                    },
                                ) {
                                    Box {
                                        CharacterTile(f.char)
                                        if (selecting) TileCheck(chosen)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (recentlyViewed.isNotEmpty()) {
            stickyHeader(key = "recent-header") { FeedHeader("Recently viewed") }
            if (showDefinitions) {
                items(recentlyViewed, key = { "recent-${it.glyphId}" }) { r ->
                    ItemRow(
                        text = r.char,
                        pinyin = r.primaryPinyin,
                        gloss = r.definition?.let { displayGloss(it) },
                        glossLines = 1,
                        onClick = { lookupStack.push(LookupEntry(glyphId = r.glyphId, displayText = r.char)) },
                    )
                    HorizontalDivider()
                }
            } else {
                // No swipe verbs here: this section is a way back to what you were reading,
                // not a queue to triage.
                items(
                    recentlyViewed.chunked(FEED_COLUMNS),
                    key = { "recent-${it.first().glyphId}" },
                ) { row ->
                    TileRow(row) { r -> CharacterTile(r.char) { lookupStack.push(LookupEntry(glyphId = r.glyphId, displayText = r.char)) } }
                }
            }
        }
        item(key = "hint") {
            Column {
                Text(
                    "Type a character (请), pinyin (qing), or English (feeling).",
                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                    textAlign = TextAlign.Center,
                    color = muted,
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

private val PhotoSort.label: String
    get() = when (this) {
        PhotoSort.RECENT -> "Recent"
        PhotoSort.HSK -> "HSK"
        PhotoSort.FREQUENCY -> "Frequency"
    }

@Composable
private fun PhotoSortButton(sort: PhotoSort, onSortChange: (PhotoSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text("${sort.label} ▾", fontSize = 13.sp)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (option in PhotoSort.entries) {
                DropdownMenuItem(
                    text = {
                        Text(
                            option.label,
                            fontWeight = if (option == sort) FontWeight.Bold else FontWeight.Normal,
                        )
                    },
                    onClick = {
                        onSortChange(option)
                        open = false
                    },
                )
            }
        }
    }
}

/** A pinned section header. Opaque on purpose — a transparent sticky header lets the tiles
 * scroll through the title behind it. */
@Composable
private fun FeedHeader(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth()
            .background(androidx.compose.material3.MaterialTheme.colorScheme.background)
            .padding(top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionTitle(title)
        Spacer(Modifier.weight(1f))
        actions()
    }
}

/** One row of the tile grid, padded out so a short last row's tiles keep their size instead
 * of stretching to fill the width. */
@Composable
private fun <T> TileRow(items: List<T>, tile: @Composable (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (item in items) Box(Modifier.weight(1f)) { tile(item) }
        repeat(FEED_COLUMNS - items.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** A character on its own — the whole tile. Square so the grid reads as a grid.
 *  No [onClick] when a parent [SwipeTile] owns the press, so a long-press can reach it. */
@Composable
private fun CharacterTile(char: String, onClick: (() -> Unit)? = null) {
    val base = Modifier.fillMaxWidth().aspectRatio(1f)
    Card(if (onClick != null) base.clickable(onClick = onClick) else base) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(char, fontSize = 30.sp)
        }
    }
}

/** Corner mark plus a wash on the chosen tiles, so a selection stays readable as glyphs. */
@Composable
private fun BoxScope.TileCheck(checked: Boolean) {
    if (checked) {
        Box(
            Modifier.matchParentSize()
                .clip(RoundedCornerShape(12.dp))
                .background(AddAction.color.copy(alpha = 0.18f)),
        )
    }
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .padding(4.dp)
            .size(18.dp)
            .clip(CircleShape)
            .background(if (checked) AddAction.color else MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
            .border(
                1.dp,
                if (checked) AddAction.color else MaterialTheme.colorScheme.outline,
                CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Text("✓", color = Color.White, fontSize = 11.sp)
    }
}

@Composable
private fun SelectModeHeader(
    count: Int,
    allSelected: Boolean,
    onClose: () -> Unit,
    onToggleAll: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, contentDescription = "Done selecting")
        }
        Text(
            "·  $count selected  ·",
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = onToggleAll,
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Text(if (allSelected && count > 0) "Select none" else "Select all", maxLines = 1)
        }
    }
}

@Composable
private fun RowScope.BulkBarButton(
    action: SwipeAction,
    label: String,
    count: Int,
    onClick: () -> Unit,
) {
    val on = count > 0
    TextButton(
        enabled = on,
        onClick = onClick,
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(horizontal = 4.dp),
    ) {
        Text(
            "${action.icon} $label" + if (on) " ($count)" else "",
            color = if (on) action.color else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            maxLines = 1,
        )
    }
}

/**
 * A tile whose character has been triaged and is waiting to leave.
 *
 * It keeps its slot, and the character stays visible under the wash — faded, not replaced, so
 * you can still see *which* one you just swiped — with the undo mark over it in the colour of
 * the verb that fired: green for added, red for removed. Tapping anywhere on it takes the
 * action back.
 */
@Composable
private fun TriagedTile(char: String, action: SwipeAction, onUndo: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().aspectRatio(1f)
            .clickable(onClickLabel = "Undo") { onUndo() },
    ) {
        Box(
            Modifier.fillMaxSize().background(action.color.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(char, fontSize = 30.sp, color = LocalContentColor.current.copy(alpha = 0.28f))
            Text(UNDO_MARK, fontSize = 30.sp, color = action.color.copy(alpha = 0.85f))
        }
    }
}

/** The ⓘ attributions element (spec §15/§16): every data source in the pack with its
 * license, straight from the pack's own source table, plus the bundled font. */
@Composable
private fun AttributionsDialog(repository: HanziRepository, onDismiss: () -> Unit) {
    val sources by produceState(initialValue = emptyList<SourceInfo>()) {
        value = withContext(Dispatchers.IO) { repository.sources() }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Data sources") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (s in sources) {
                    Column {
                        Text(s.name, fontSize = 14.sp)
                        Text(
                            "${s.license} · ${s.version}",
                            fontSize = 12.sp,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    "Scheduling: FSRS-6 (Open Spaced Repetition, MIT). UI typeface: Noto " +
                        "Sans CJK SC (SIL OFL 1.1). App icon strokes: makemeahanzi/" +
                        "hanzi-writer-data, from Arphic KaiTi fonts (Arphic Public " +
                        "License). Full license texts ship in the project's LICENSES/ " +
                        "directory.",
                    fontSize = 12.sp,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}
