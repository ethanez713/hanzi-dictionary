package com.hanzidictionary.app

import android.app.Application
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.hanzidictionary.app.ui.StudyHistory
import com.hanzidictionary.app.audio.MandarinTts
import com.hanzidictionary.app.nudge.NudgeNotifier
import com.hanzidictionary.app.nudge.NudgeScheduler
import com.hanzidictionary.app.photo.MediaStorePhotoSource
import com.hanzidictionary.app.photo.MlKitTextRecognizer
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.core.CardPin
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.PhotoScanner
import com.hanzidictionary.core.StudyRepository
import com.hanzidictionary.core.UserRepository
import com.hanzidictionary.core.migrateWordIds
import org.json.JSONObject

open class HanziApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // The channel must exist before the first post, and re-arming the hourly job here
        // (KEEP, so a healthy one isn't reset) revives it after a force-stop wiped the queue.
        NudgeNotifier.ensureChannel(this)
        if (settings.nudgeEnabled) NudgeScheduler.sync(this, enabled = true)
    }

    // Opening the pack also carries user.db over to its word ids (see migrateWordIds): this is
    // the first moment both are available, and it has to happen before anything reads lists.
    val repository: HanziRepository by lazy {
        PackManager.openRepository(this).also {
            if (migrateWordIds(it, studyRepository) > 0) dropCardsDrawnUnderOldIds()
            packOpened = true
        }
    }

    /** The widget and an open reminder show a card by its id, and a grade tapped under a replaced
     * id is lost. The widget re-deals; the reminder is taken down and comes back on its next tick. */
    private fun dropCardsDrawnUnderOldIds() {
        PracticeWidgetUpdater.refresh(this)
        NudgeScheduler.hideForOpenApp(this)
    }

    /** True once [repository] is open, so the UI can tell whether reaching for it would block. */
    @Volatile
    var packOpened: Boolean = false
        private set

    /**
     * The flashcard the Study tab is showing, held for the life of the *process*: the deck is
     * rebuilt often, and re-dealing its top card each time would lose the one being looked at.
     * See [com.hanzidictionary.core.deckOpenedAt].
     *
     * Deliberately *not* persisted: a full app restart deals a fresh card, which is the one
     * moment where starting over is what you want.
     */
    @Volatile
    var practiceCardPin: CardPin? = null

    val studyHistory = StudyHistory()

    /** When the app last went to the background, so a return can tell "I'm still doing this"
     * from "I'm doing something else now" (see `isStaleSession`). Persisted, not only held in
     * the process: after a long absence the process is usually gone, and Android still restores
     * the activity's saved state (tab, query) — so a process-only value read as "never left"
     * and the stale reset never fired on exactly the return it was for. */
    var lastActiveAt: Long?
        get() = getSharedPreferences(SESSION_PREFS, MODE_PRIVATE).getLong(KEY_LAST_ACTIVE, -1L).takeIf { it >= 0 }
        set(value) {
            getSharedPreferences(SESSION_PREFS, MODE_PRIVATE).edit().apply {
                if (value == null) remove(KEY_LAST_ACTIVE) else putLong(KEY_LAST_ACTIVE, value)
            }.apply()
        }

    /** True while an activity of the app is started; the reminder hides itself while it is. */
    @Volatile
    var inForeground: Boolean = false

    val tts: MandarinTts by lazy { MandarinTts(this) }

    /** User-facing preferences (theme, reminders, what the card shows). Observable Compose state. */
    val settings: AppSettings by lazy {
        AppSettings(getSharedPreferences(AppSettings.PREFS, MODE_PRIVATE))
    }

    /** One driver for the whole user database; both repositories are query facades over
     * it, so they see each other's writes immediately (archiving in [userRepository] has
     * to drop the schedule [studyRepository] reads). AndroidSqliteDriver runs the .sqm
     * migrations on open, so an install predating study lists upgrades in place. */
    private val userDriver by lazy {
        AndroidSqliteDriver(UserRepository.Schema, this, "user.db")
    }

    /** Writable, app-owned user state (archive, history). SQLDelight creates user.db from
     * its schema on first open. */
    val userRepository: UserRepository by lazy { UserRepository(userDriver) }

    /** Study lists and FSRS scheduling (spec §17). */
    val studyRepository: StudyRepository by lazy { StudyRepository(userDriver) }

    /** One app-lifetime ML Kit recognizer: each getClient() call allocates a native
     * client that is never closed here, so re-creating one per scan would leak. Lazy so
     * ML Kit is only touched after the user opens the photos screen. */
    private val textRecognizer by lazy { MlKitTextRecognizer(this) }

    /** Photo-library scanner bound to MediaStore + ML Kit. Built on demand (only after
     * the user grants photo permission and opens the photos screen). */
    /** One photo scan at a time. Leaving the Dictionary tab cancels the screen's effect but
     * not the blocking OCR under it, so returning used to start a second full pass over the
     * same photos alongside the first. */
    val scanLock = kotlinx.coroutines.sync.Mutex()

    open fun createPhotoScanner(): PhotoScanner =
        PhotoScanner(
            source = MediaStorePhotoSource(this),
            recognizer = textRecognizer,
            user = userRepository,
            // Look back up to 200 photos, so a big backlog since the last open is still
            // caught. The watermark keeps the actual OCR batch small on a normal open —
            // only photos newer than the last scan are recognized — so this ceiling only
            // matters after a long absence.
            maxPhotos = 200,
        )

    /** HSK level -> glyph ids, from the bundled hsk-levels.json asset, for the import
     * picker (spec §7). Loaded once, lazily. */
    val hskLevels: Map<Int, List<String>> by lazy {
        val json = assets.open("hsk-levels.json").bufferedReader().use { it.readText() }
        val obj = JSONObject(json)
        buildMap {
            for (key in obj.keys()) {
                val arr = obj.getJSONArray(key)
                put(key.toInt(), List(arr.length()) { arr.getString(it) })
            }
        }
    }

    private companion object {
        const val SESSION_PREFS = "session"
        const val KEY_LAST_ACTIVE = "last_active_at"
    }
}
