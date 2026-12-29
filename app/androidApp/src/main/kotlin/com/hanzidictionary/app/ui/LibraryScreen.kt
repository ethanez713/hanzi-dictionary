package com.hanzidictionary.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.DeckSource
import com.hanzidictionary.core.FinalCheckStatus
import com.hanzidictionary.core.ListStats
import com.hanzidictionary.core.StreakState
import com.hanzidictionary.core.Milestone
import com.hanzidictionary.core.StudyList
import com.hanzidictionary.core.UserRepository
import com.hanzidictionary.core.finalCheckStatusLabel
import com.hanzidictionary.core.localDay
import com.hanzidictionary.core.newMilestone
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LibraryState(
    val lists: List<StudyList>,
    val stats: Map<Long, ListStats>,
    val everything: ListStats,
    val activeId: Long?,
    val encounteredCount: Int,
    val known: Set<String>,
    val reviewsToday: Long,
    val finalCheck: FinalCheckStatus,
    val activity: Map<Long, Int>,
    val streak: StreakState,
    val today: Long,
    val milestone: Milestone?,
)

/** Library tab: every deck there is to study, what is archived, and how the studying is going. */
@Composable
fun LibraryScreen(
    userRepository: UserRepository,
    hskLevels: Map<Int, List<String>>,
    onPractice: (DeckSource) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenArchive: () -> Unit,
    onOpenFinalCheck: () -> Unit,
    onEditList: (Long) -> Unit,
    onAddFromLesson: () -> Unit,
    reloadToken: Int = 0,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var refresh by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf<LibraryState?>(null) }
    var showNewList by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<StudyList?>(null) }

    LaunchedEffect(refresh, reloadToken) {
        loaded = withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val tz = TimeZone.getDefault()
            val study = app.studyRepository
            val streak = study.streakState(now, tz)
            LibraryState(
                lists = study.lists(),
                stats = study.statsByList(now),
                everything = study.statsOfEverything(now),
                activeId = study.activeListId(),
                encounteredCount = userRepository.practiceQueue().size,
                known = userRepository.knownIds(),
                reviewsToday = study.reviewsToday(now),
                finalCheck = study.finalCheckStatus(),
                activity = study.activity(now, HEATMAP_LOOKBACK_DAYS, tz),
                streak = streak,
                today = localDay(now, tz),
                milestone = newMilestone(streak.current, userRepository.knownIds().size, study.shownMilestones()),
            )
        }
    }

    fun change(write: () -> Unit) = scope.launch {
        withContext(Dispatchers.IO) { write() }
        refresh++
        PracticeWidgetUpdater.refresh(context)
    }

    confirmDelete?.let { list ->
        DeleteListDialog(list.name, onDismiss = { confirmDelete = null }) {
            confirmDelete = null
            scope.launch {
                change { app.studyRepository.deleteList(list.id) }.join()
                snackbar.snack("“${list.name}” deleted")
            }
        }
    }
    if (showNewList) {
        ListNameDialog("New list", "Create", onDismiss = { showNewList = false }) { name ->
            showNewList = false
            change {
                val id = app.studyRepository.createList(name)
                if (app.studyRepository.activeListId() == null) app.studyRepository.setActiveListId(id)
            }
        }
    }

    InkScreen(
        snackbar = snackbar,
        insetBottom = false,
        header = {
            ScreenHeader("Library") {
                IconAction(R.drawable.ic_plus, "New list", { showNewList = true })
                IconAction(R.drawable.ic_settings, "Settings", onOpenSettings)
            }
        },
    ) {
        val state = loaded
        if (state == null) {
            Loading()
            return@InkScreen
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Stats(
                "${state.reviewsToday}" to "today",
                "${state.known.size}" to "known",
                "${state.everything.learning}" to "learning",
                "${state.streak.current} d" to "streak",
                "${state.streak.longest} d" to "best",
            )
            state.milestone?.let { reached ->
                StateRow(
                    R.drawable.ic_badge_check, reached.message, tint = Ink.colors.ok, action = "Dismiss",
                    onAction = { change { app.studyRepository.markMilestonesShown(setOf(reached.id) + reached.alsoShown) } },
                )
            }
            Panel {
                ColumnTitles()
                for (list in state.lists) {
                    val active = list.id == state.activeId
                    DeckRow(
                        list.name, state.stats[list.id] ?: ListStats(0, 0, 0, 0), active,
                        onClick = { onEditList(list.id) },
                        onStudy = { onPractice(DeckSource.UserList(list.id, list.name)) },
                    ) { close ->
                        InkMenuItem("Edit list", { close(); onEditList(list.id) }, R.drawable.ic_pencil)
                        InkMenuItem(
                            if (active) "Stop using as the active list" else "Make this the active list",
                            { close(); change { app.studyRepository.setActiveListId(if (active) null else list.id) } },
                            R.drawable.ic_badge_check,
                        )
                        InkMenuItem("Delete list", { close(); confirmDelete = list }, R.drawable.ic_trash_2)
                    }
                }
                DeckRow("Everything", state.everything, active = false, onClick = { onPractice(DeckSource.Everything) }, onStudy = { onPractice(DeckSource.Everything) })
                Row(
                    Modifier.fillMaxWidth().topRule().clickable(role = Role.Button, onClick = onAddFromLesson).heightIn(min = 42.dp).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LineIcon(R.drawable.ic_clipboard_check, null, 16.dp, Ink.colors.accent)
                    Text("Add words from a lesson", style = Type.rowStrong, color = Ink.colors.accent)
                }
            }
            Panel {
                PanelTitle("Pools", "known")
                if (state.encounteredCount > 0) {
                    Row(
                        Modifier.fillMaxWidth().topRule().clickable { onPractice(DeckSource.Encountered) }.heightIn(min = 44.dp).padding(start = 12.dp, end = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Encountered", Modifier.weight(1f), style = Type.rowStrong)
                        Text("${state.encounteredCount}", Modifier.padding(end = 6.dp), style = Type.row)
                        StudyButton("Encountered") { onPractice(DeckSource.Encountered) }
                    }
                }
                for (level in hskLevels.keys.sorted()) {
                    val ids = hskLevels[level].orEmpty()
                    if (ids.isNotEmpty()) HskRow(level, ids.count { it in state.known }, ids.size, Modifier.clickable(onClickLabel = "Study ${hskLabel(level)}") { onPractice(DeckSource.Hsk(level)) })
                }
            }
            Panel {
                val ready = state.finalCheck.eligible > 0
                LeadRow("Final check", finalCheckStatusLabel(state.finalCheck), if (ready) Ink.colors.accent else Ink.colors.muted, ruled = false, onOpenFinalCheck)
                LeadRow("Archive", "${state.known.size}", Ink.colors.muted, ruled = true, onOpenArchive)
            }
            ActivityHeatmap(state.activity, state.streak, state.today)
        }
    }
}

@Composable
private fun Stats(vararg cells: Pair<String, String>) {
    val line = Ink.colors.line
    Panel {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(vertical = 6.dp)) {
            cells.forEachIndexed { i, (value, label) ->
                Column(
                    Modifier.weight(1f).fillMaxHeight()
                        .drawBehind { if (i > 0) drawLine(line, Offset.Zero, Offset(0f, size.height), 1.dp.toPx()) }
                        .semantics(mergeDescendants = true) {},
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(value, style = Type.sans(16, 20, FontWeight.Bold), maxLines = 1)
                    Text(label, style = Type.caption, color = Ink.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun PanelTitle(text: String, trailing: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 30.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = Type.section)
        Text(trailing, style = Type.caption, color = Ink.colors.muted)
    }
}

/** The number columns grow with the text, so a heading stays over its figures at any font size. */
@Composable
private fun column(width: Int): Dp = (width * LocalDensity.current.fontScale).dp

private const val NEW_WIDTH = 34
private const val DUE_WIDTH = 34
private const val LEARNING_WIDTH = 58

@Composable
private fun ColumnTitles() {
    Row(Modifier.fillMaxWidth().heightIn(min = 30.dp).padding(start = 12.dp, end = 53.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Lists", Modifier.weight(1f), style = Type.section)
        for ((title, width) in listOf("new" to NEW_WIDTH, "due" to DUE_WIDTH, "learning" to LEARNING_WIDTH)) {
            Text(title, Modifier.width(column(width)), style = Type.caption, color = Ink.colors.muted, textAlign = TextAlign.End, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeckRow(
    name: String,
    stats: ListStats,
    active: Boolean,
    onClick: () -> Unit,
    onStudy: () -> Unit,
    menu: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    val colors = Ink.colors
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().topRule()
                .combinedClickable(onLongClickLabel = "List options", onLongClick = if (menu != null) ({ menuOpen = true }) else null, onClick = onClick)
                .heightIn(min = 44.dp).padding(start = 12.dp, end = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(withCjk(name), Modifier.weight(1f, fill = false), style = Type.rowStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (active) {
                    Text(
                        "active",
                        Modifier.clip(PanelShape).background(colors.accentSoft).padding(horizontal = 6.dp, vertical = 1.dp),
                        style = Type.sans(11, 14, FontWeight.SemiBold), color = colors.accent, maxLines = 1,
                    )
                }
            }
            Count(stats.newItems, "new", NEW_WIDTH, Type.sans(14, 18, FontWeight.Bold), if (stats.newItems > 0) colors.accent else colors.muted)
            Count(stats.due, "due", DUE_WIDTH, Type.sans(14, 18, FontWeight.Bold), colors.ink)
            Count(stats.learning, "learning", LEARNING_WIDTH, Type.row, colors.muted)
            Box(Modifier.width(6.dp))
            StudyButton(name, onStudy)
        }
        if (menu != null) InkMenu(menuOpen, { menuOpen = false }) { menu { menuOpen = false } }
    }
}

@Composable
private fun Count(n: Int, unit: String, width: Int, style: TextStyle, color: Color) = Text(
    "$n", Modifier.width(column(width)).semantics { contentDescription = "$n $unit" },
    style = style, color = color, textAlign = TextAlign.End, maxLines = 1,
)

@Composable
private fun StudyButton(deck: String, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).clip(ControlShape).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(34.dp, 30.dp).clip(PanelShape).background(Ink.colors.control), contentAlignment = Alignment.Center) {
            LineIcon(R.drawable.ic_play, "Study $deck", 14.dp)
        }
    }
}

/** How much of an HSK level is archived as known. */
@Composable
fun HskRow(level: Int, known: Int, total: Int, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val colors = Ink.colors
    Row(
        Modifier.fillMaxWidth().topRule().then(modifier).heightIn(min = 40.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(hskLabel(level), Modifier.width(column(56)), style = Type.sans(13, 17, FontWeight.SemiBold), maxLines = 1)
        Box(Modifier.weight(1f).height(8.dp).clip(CircleShape).background(colors.control)) {
            if (known > 0) Box(Modifier.fillMaxWidth(known.toFloat() / total).fillMaxHeight().background(colors.ok))
        }
        Row(Modifier.widthIn(min = column(72)).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.End) {
            Text("$known", style = Type.sans(13, 17, FontWeight.Bold))
            Text(" / $total", style = Type.body, color = colors.muted)
        }
        trailing()
    }
}

@Composable
private fun LeadRow(title: String, value: String, tint: Color, ruled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(if (ruled) Modifier.topRule() else Modifier).clickable(onClick = onClick).heightIn(min = 42.dp).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = Type.rowStrong)
        Text(value, Modifier.weight(1f), style = Type.button, color = tint, textAlign = TextAlign.End)
        LineIcon(R.drawable.ic_chevron_right, null, 15.dp, Ink.colors.faint)
    }
}
