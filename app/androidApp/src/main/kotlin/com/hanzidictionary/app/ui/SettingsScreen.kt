package com.hanzidictionary.app.ui

import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.hanzidictionary.app.AppSettings
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.PackManager
import com.hanzidictionary.app.R
import com.hanzidictionary.app.ThemeMode
import com.hanzidictionary.app.nudge.NudgeScheduler
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.NudgeMode
import com.hanzidictionary.core.SourceInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** App settings (spec §15). A full-screen overlay above the tab that launched it. */
@Composable
fun SettingsScreen(settings: AppSettings, repository: HanziRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    var showSources by rememberSaveable { mutableStateOf(false) }
    if (showSources) {
        SourcesScreen(repository) { showSources = false }
        return
    }
    BackHandler(onBack = onBack)

    InkScreen(header = { ScreenHeader("Settings", onBack) }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 10.dp, end = 10.dp, bottom = 12.dp)) {
            Group("Study") {
                SettingRow("Daily goal", ruled = false) {
                    Segmented(AppSettings.DAILY_GOAL_CHOICES.map { it to "$it" }, settings.dailyGoal) {
                        settings.updateDailyGoal(it)
                        PracticeWidgetUpdater.refresh(context)
                    }
                }
                SettingRow("New words per batch") {
                    Segmented(AppSettings.NEW_WORDS_BATCH_CHOICES.map { it to "$it" }, settings.newWordsPerBatch) { settings.updateNewWordsPerBatch(it) }
                }
                SwitchRow("Answer buttons under the card", settings.showAnswerButtons) { settings.updateShowAnswerButtons(it) }
                SwitchRow("Cards left, at the top", settings.showCardsLeft) { settings.updateShowCardsLeft(it) }
            }
            Reminders(settings)
            Group("Dictionary") {
                SettingRow("Theme", ruled = false) {
                    Segmented(listOf(ThemeMode.AUTO to "Auto", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark"), settings.themeMode) { settings.updateThemeMode(it) }
                }
                SettingRow("Script in the photo grid") {
                    Segmented(listOf(false to "Simplified", true to "Both"), settings.showTraditionalFinds) { settings.updateShowTraditionalFinds(it) }
                }
                SwitchRow("Definitions in the photo grid", settings.showFindDefinitions) { settings.updateShowFindDefinitions(it) }
                PhotoScanRow()
            }
            Group("Data") {
                val characters by produceState<Long?>(null) { value = withContext(Dispatchers.IO) { repository.characterCount() } }
                SettingRow("Content pack", ruled = false) {
                    Value("v${PackManager.BUNDLED_PACK_VERSION}" + characters?.let { ", %,d characters".format(it) }.orEmpty())
                }
                SettingRow("Sources and licences", Modifier.clickable(role = Role.Button) { showSources = true }) {
                    LineIcon(R.drawable.ic_chevron_right, null, 15.dp, Ink.colors.faint)
                }
            }
        }
    }
}

/**
 * The study-reminder notification: a flashcard you can grade from the shade. Off by default
 * (it's a notification), and switching it on is what asks for the notification permission on
 * Android 13+; a denial leaves the switch off rather than pretending it worked.
 */
@Composable
private fun Reminders(settings: AppSettings) {
    val context = LocalContext.current
    fun enable() {
        settings.updateNudgeEnabled(true)
        NudgeScheduler.sync(context, enabled = true)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) enable()
    }
    Group("Reminders") {
        SwitchRow("Flashcard, answered from the notification", settings.nudgeEnabled, ruled = false) { on ->
            when {
                !on -> {
                    settings.updateNudgeEnabled(false)
                    NudgeScheduler.sync(context, enabled = false)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED ->
                    requestOrOpenSettings(context, Manifest.permission.POST_NOTIFICATIONS) { permission.launch(it) }
                else -> enable()
            }
        }
        if (!settings.nudgeEnabled) return@Group
        val daily = settings.nudgeMode == NudgeMode.ADAPTIVE
        SettingRow("When", caption = if (daily) "around when you usually study" else "whenever cards are waiting") {
            Segmented(listOf(NudgeMode.ADAPTIVE to "Daily", NudgeMode.INTERVAL to "Interval"), settings.nudgeMode) { settings.updateNudgeMode(it) }
        }
        SettingRow(if (daily) "Back after a swipe" else "Every") {
            Segmented(listOf(2 to "2 h", 4 to "4 h", 8 to "8 h"), settings.nudgeIntervalHours) { settings.updateNudgeIntervalHours(it) }
        }
        SettingRow("Only between") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TimeButton("From", settings.nudgeWindowStartMin) { settings.updateNudgeWindowStart(it) }
                Text("to", style = Type.body, color = Ink.colors.muted)
                TimeButton("Until", settings.nudgeWindowEndMin) { settings.updateNudgeWindowEnd(it) }
            }
        }
        SwitchRow("Streak, near the end of the day", settings.nudgeStreakReminder) { settings.updateNudgeStreakReminder(it) }
    }
}

/** A time of day, in minutes after midnight. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeButton(label: String, minutes: Int, onPick: (Int) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    InkButton("%02d:%02d".format(minutes / 60, minutes % 60), { picking = true }, onClickLabel = "$label, change the time")
    if (!picking) return
    val state = rememberTimePickerState(minutes / 60, minutes % 60, is24Hour = true)
    val colors = Ink.colors
    InkDialog("$label", "Set", { picking = false; onPick(state.hour * 60 + state.minute) }, { picking = false }) {
        TimeInput(
            state,
            colors = TimePickerDefaults.colors(
                timeSelectorSelectedContainerColor = colors.accentSoft,
                timeSelectorUnselectedContainerColor = colors.control,
                timeSelectorSelectedContentColor = colors.ink,
                timeSelectorUnselectedContentColor = colors.ink,
            ),
        )
    }
}

/** How far the photo scan has got, and a scan from here; opening the Dictionary runs one too. */
@Composable
private fun PhotoScanRow() {
    val context = LocalContext.current
    val app = context.applicationContext as HanziApp
    val scope = rememberCoroutineScope()
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, photoPermission) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            // Permission granted in the system settings comes back with no callback of its own.
            if (event == Lifecycle.Event.ON_START) {
                granted = ContextCompat.checkSelfPermission(context, photoPermission) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var progress by remember { mutableStateOf<String?>(null) }
    val scannedTo by produceState(0L, progress) { value = withContext(Dispatchers.IO) { app.userRepository.lastScanTimestamp() } }
    val until = remember(scannedTo) {
        if (scannedTo > 0) "to " + SimpleDateFormat("d MMM HH:mm", Locale.ENGLISH).format(Date(scannedTo)) else "none"
    }
    SettingRow("Photos scanned") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Value(if (!granted) "access is off" else progress ?: until)
            if (!granted) {
                InkButton("Allow", { requestOrOpenSettings(context, photoPermission) { permission.launch(it) } })
            } else {
                InkButton("Scan", {
                    progress = "looking"
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            app.scanLock.withLock { app.createPhotoScanner().scanNewPhotos { done, total -> if (total > 0) progress = "$done of $total" } }
                        }
                        progress = null
                    }
                }, enabled = progress == null)
            }
        }
    }
}

@Composable
private fun SourcesScreen(repository: HanziRepository, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val sources by produceState(emptyList<SourceInfo>()) { value = withContext(Dispatchers.IO) { repository.sources() } }
    InkScreen(header = { ScreenHeader("Sources and licences", onBack) }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 10.dp, end = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Panel { sources.forEachIndexed { i, s -> SourceRow(s.name, "${s.license}, ${s.version}", ruled = i > 0) } }
            Panel { BUNDLED.forEachIndexed { i, (name, licence) -> SourceRow(name, licence, ruled = i > 0) } }
            Text("Full licence texts are in the project's LICENSES folder.", Modifier.padding(horizontal = 4.dp), style = Type.caption, color = Ink.colors.muted)
        }
    }
}

private val BUNDLED = listOf(
    "FSRS-6 scheduling" to "Open Spaced Repetition, MIT",
    "Noto Sans CJK SC, Piazzolla, Instrument Sans" to "SIL Open Font License 1.1",
    "Brush strokes and app icon" to "makemeahanzi and hanzi-writer-data, from Arphic fonts, Arphic Public License",
    "Lucide icons" to "ISC",
)

@Composable
private fun SourceRow(name: String, licence: String, ruled: Boolean) {
    Column(Modifier.fillMaxWidth().then(if (ruled) Modifier.topRule() else Modifier).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text(name, style = Type.row)
        Text(licence, style = Type.caption, color = Ink.colors.muted)
    }
}

@Composable
private fun Group(title: String, rows: @Composable ColumnScope.() -> Unit) {
    Text(title, Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp).semantics { heading() }, style = Type.section)
    Panel(content = rows)
}

@Composable
private fun SettingRow(
    title: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    ruled: Boolean = true,
    control: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().then(if (ruled) Modifier.topRule() else Modifier).then(modifier)
            .heightIn(min = 42.dp).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.row)
            caption?.let { Text(it, style = Type.caption, color = Ink.colors.muted) }
        }
        control()
    }
}

@Composable
private fun SwitchRow(title: String, on: Boolean, ruled: Boolean = true, onChange: (Boolean) -> Unit) =
    SettingRow(title, Modifier.toggleable(on, role = Role.Switch, onValueChange = onChange), ruled = ruled) { SwitchMark(on) }

@Composable
private fun Value(text: String) = Text(text, style = Type.body, color = Ink.colors.muted, textAlign = TextAlign.End)
