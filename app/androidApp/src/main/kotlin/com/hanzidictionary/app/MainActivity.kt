package com.hanzidictionary.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import com.hanzidictionary.app.nudge.NudgeScheduler
import com.hanzidictionary.app.ui.AppRoot
import com.hanzidictionary.app.ui.AppTheme
import com.hanzidictionary.app.ui.isDark
import com.hanzidictionary.app.widget.PracticeWidgetProvider
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.isStaleSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    // Text arriving via the SEND share target; consumed (nulled) once routed.
    private val sharedText = mutableStateOf<String?>(null)

    // The card the home-screen widget was showing when its middle was tapped.
    private val widgetItem = mutableStateOf<StudyItem?>(null)

    // Whether that hand-off also opens the lookup sheet (widget) or just the card (reminder).
    private val widgetOpensSheet = mutableStateOf(true)

    // Bumped when the app is reopened after a long enough gap that the browse trail it left
    // behind is stale; AppRoot watches this and starts the user back at home.
    private val staleSessionKey = mutableIntStateOf(0)

    // Bumped on every return to the foreground after the first start. The Study deck reloads on
    // it, because cards graded on the widget or the reminder while the app was away were still
    // sitting in it, and got graded a second time.
    private val returnKey = mutableIntStateOf(0)
    private var startedOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // A return after a long enough gap starts fresh, saved state and all: restoring the old
        // tab and query is exactly what a stale return should not do (the in-process reset in
        // onStart can't see this case — the process is usually gone by then).
        val stale = savedInstanceState != null &&
            isStaleSession((application as HanziApp).lastActiveAt, System.currentTimeMillis())
        super.onCreate(if (stale) null else savedInstanceState)
        // Let the window run under the system bars, then hand the *bottom* one to the app so
        // the navigation bar's background reaches the screen edge instead of stopping above a
        // black strip holding the gesture pill. The status bar deliberately keeps the theme's
        // opaque colour: drawing the app under it too is what makes the top of every screen
        // read as one tall band of chrome.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.navigationBarColor = Color.TRANSPARENT
        // Only a genuinely new launch carries an errand. getIntent() stays the intent that first
        // created the task, so reading it again on a rotation, a dark-mode switch or a restore
        // after process death replayed the old widget card or share over whatever the user
        // had moved on to. (onNewIntent covers every later arrival.)
        val fromHistory = (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) {
            sharedText.value = extractSharedText(intent)
            widgetOpensSheet.value = intent?.getBooleanExtra(PracticeWidgetProvider.EXTRA_PRACTICE_SHEET, true) ?: true
            widgetItem.value = extractWidgetItem(intent)
        }
        val app = application as HanziApp
        setContent {
            // Reading the mode (Compose state) here makes a Settings change flip the theme
            // live. Keep the system bars' icon contrast in step with the resolved choice.
            val dark = app.settings.themeMode.isDark()
            val view = androidx.compose.ui.platform.LocalView.current
            androidx.compose.runtime.SideEffect {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            // The first launch (or the first after a pack update) copies the pack out of the
            // APK. That used to happen on the main thread the moment AppRoot touched the
            // repository, freezing a blank window for the whole copy.
            var packReady by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(app.packOpened) }
            // Opening an installed pack is a blink; only the copy is worth a message.
            val installing = androidx.compose.runtime.remember { !app.packOpened && PackManager.needsInstall(app) }
            androidx.compose.runtime.LaunchedEffect(Unit) {
                if (!packReady) {
                    kotlinx.coroutines.withContext(Dispatchers.IO) { app.repository }
                    packReady = true
                    // The widget skipped its redraws while the pack wasn't there; catch it up.
                    com.hanzidictionary.app.widget.PracticeWidgetUpdater.refresh(this@MainActivity)
                }
            }
            AppTheme(darkTheme = dark) {
                if (!packReady) {
                    if (installing) com.hanzidictionary.app.ui.PackInstalling()
                    return@AppTheme
                }
                AppRoot(
                    repository = app.repository,
                    userRepository = app.userRepository,
                    hskLevels = app.hskLevels,
                    tts = app.tts,
                    sharedText = sharedText.value,
                    onSharedTextConsumed = { sharedText.value = null },
                    widgetItem = widgetItem.value,
                    widgetOpensSheet = widgetOpensSheet.value,
                    onWidgetItemConsumed = { widgetItem.value = null },
                    staleSessionKey = staleSessionKey.intValue,
                    returnKey = returnKey.intValue,
                )
            }
        }
    }

    // singleTask: a share (or a widget tap) while the app is already open lands here,
    // not in onCreate.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractSharedText(intent)?.let { sharedText.value = it }
        extractWidgetItem(intent)?.let {
            // Flag first: the AppRoot effect reads both once the item changes.
            widgetOpensSheet.value = intent.getBooleanExtra(PracticeWidgetProvider.EXTRA_PRACTICE_SHEET, true)
            widgetItem.value = it
        }
    }

    /**
     * Decide, once per return to the foreground, whether the app is resuming the same errand
     * or starting a new one.
     *
     * An intent that is *already* pending routes itself onto a clean stack (widget and share
     * both rebuild it), so there is nothing here to decide and forcing a reset would only race
     * them. Which of [onNewIntent] and [onStart] runs first isn't contractual across versions,
     * so AppRoot's effect ordering covers the other direction.
     */
    override fun onStart() {
        super.onStart()
        val app = application as HanziApp
        app.inForeground = true
        NudgeScheduler.hideForOpenApp(this)
        val arriving = sharedText.value != null || widgetItem.value != null
        if (!arriving && isStaleSession(app.lastActiveAt, System.currentTimeMillis())) {
            staleSessionKey.intValue++
        }
        if (startedOnce) returnKey.intValue++
        startedOnce = true
    }

    override fun onStop() {
        super.onStop()
        val app = application as HanziApp
        app.lastActiveAt = System.currentTimeMillis()
        app.inForeground = false
        // A rotation stops and restarts the activity; that isn't leaving the app.
        if (!isChangingConfigurations) {
            CoroutineScope(Dispatchers.IO).launch { NudgeScheduler.reshowOnLeave(app) }
        }
    }

    private fun extractSharedText(intent: Intent?): String? = when {
        intent?.action == Intent.ACTION_SEND && intent.type == "text/plain" ->
            intent.getStringExtra(Intent.EXTRA_TEXT)
        intent?.action == Intent.ACTION_VIEW -> intent.dataString
        else -> null
    }

    private fun extractWidgetItem(intent: Intent?): StudyItem? {
        val itemId = intent?.getStringExtra(PracticeWidgetProvider.EXTRA_PRACTICE_ITEM) ?: return null
        val kind = intent.getStringExtra(PracticeWidgetProvider.EXTRA_PRACTICE_KIND)
            ?: StudyItem.KIND_CHARACTER
        return StudyItem(itemId, kind)
    }
}
