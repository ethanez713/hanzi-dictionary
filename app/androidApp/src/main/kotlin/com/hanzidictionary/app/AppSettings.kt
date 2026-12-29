package com.hanzidictionary.app

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hanzidictionary.core.NudgeMode
import com.hanzidictionary.core.NudgeSettings
import com.hanzidictionary.core.PhotoSort
import kotlin.math.abs

/** How the app picks light vs dark: follow the system, or force one. */
enum class ThemeMode { AUTO, LIGHT, DARK }

/**
 * User-facing app preferences, backed by SharedPreferences and exposed as Compose state so a
 * change from the Settings screen recomposes the whole tree live (the theme flips, the
 * answer buttons go) without an activity restart. One instance lives on [HanziApp].
 */
class AppSettings(private val prefs: SharedPreferences) {
    /** Again, Skip and Knew under the study card. The swipes work either way. */
    var showAnswerButtons by mutableStateOf(prefs.getBoolean(KEY_ANSWER_BUTTONS, true))
        private set

    /** "42 left" at the top of Study, the only status that screen shows. */
    var showCardsLeft by mutableStateOf(prefs.getBoolean(KEY_CARDS_LEFT, true))
        private set
    var themeMode by mutableStateOf(readThemeMode())
        private set
    var photoSort by mutableStateOf(readPhotoSort())
        private set

    /** Whether the photo feed lists traditional-only characters (輕, 後). */
    var showTraditionalFinds by mutableStateOf(prefs.getBoolean(KEY_PHOTO_TRADITIONAL, true))
        private set

    /** Pinyin and a first sense under each character in the photo grid. */
    var showFindDefinitions by mutableStateOf(prefs.getBoolean(KEY_PHOTO_DEFINITIONS, true))
        private set

    /** Reviews per day the user is aiming for. Display only: the streak counts days. */
    var dailyGoal by mutableStateOf(readDailyGoal())
        private set

    /** Size of a manual new-word batch. The thin-deck prompt sizes itself. */
    var newWordsPerBatch by mutableStateOf(readNewWordsPerBatch())
        private set

    // Study reminders (the notification). Defaults match NudgeSettings, except that it ships
    // off: a notification is something you opt into, and enabling it is also what asks for
    // the POST_NOTIFICATIONS permission.
    var nudgeEnabled by mutableStateOf(prefs.getBoolean(KEY_NUDGE_ON, false))
        private set
    var nudgeMode by mutableStateOf(readNudgeMode())
        private set
    var nudgeIntervalHours by mutableStateOf(prefs.getInt(KEY_NUDGE_INTERVAL, NudgeSettings().intervalHours))
        private set
    var nudgeWindowStartMin by mutableStateOf(prefs.getInt(KEY_NUDGE_FROM, NudgeSettings().windowStartMin))
        private set
    var nudgeWindowEndMin by mutableStateOf(prefs.getInt(KEY_NUDGE_TO, NudgeSettings().windowEndMin))
        private set
    var nudgeStreakReminder by mutableStateOf(prefs.getBoolean(KEY_NUDGE_STREAK, NudgeSettings().streakReminder))
        private set

    /** A plain snapshot for the background job, which runs outside Compose. */
    fun nudgeSettings() = NudgeSettings(
        enabled = nudgeEnabled,
        mode = nudgeMode,
        intervalHours = nudgeIntervalHours,
        windowStartMin = nudgeWindowStartMin,
        windowEndMin = nudgeWindowEndMin,
        streakReminder = nudgeStreakReminder,
    )

    fun updateNudgeEnabled(value: Boolean) {
        nudgeEnabled = value
        prefs.edit().putBoolean(KEY_NUDGE_ON, value).apply()
    }

    fun updateNudgeMode(mode: NudgeMode) {
        nudgeMode = mode
        prefs.edit().putString(KEY_NUDGE_MODE, mode.name).apply()
    }

    fun updateNudgeIntervalHours(hours: Int) {
        nudgeIntervalHours = hours
        prefs.edit().putInt(KEY_NUDGE_INTERVAL, hours).apply()
    }

    fun updateNudgeWindowStart(minutes: Int) {
        nudgeWindowStartMin = minutes
        prefs.edit().putInt(KEY_NUDGE_FROM, minutes).apply()
    }

    fun updateNudgeWindowEnd(minutes: Int) {
        nudgeWindowEndMin = minutes
        prefs.edit().putInt(KEY_NUDGE_TO, minutes).apply()
    }

    fun updateNudgeStreakReminder(value: Boolean) {
        nudgeStreakReminder = value
        prefs.edit().putBoolean(KEY_NUDGE_STREAK, value).apply()
    }

    fun updateShowAnswerButtons(value: Boolean) {
        showAnswerButtons = value
        prefs.edit().putBoolean(KEY_ANSWER_BUTTONS, value).apply()
    }

    fun updateShowCardsLeft(value: Boolean) {
        showCardsLeft = value
        prefs.edit().putBoolean(KEY_CARDS_LEFT, value).apply()
    }

    fun updateShowFindDefinitions(value: Boolean) {
        showFindDefinitions = value
        prefs.edit().putBoolean(KEY_PHOTO_DEFINITIONS, value).apply()
    }

    fun updateThemeMode(mode: ThemeMode) {
        themeMode = mode
        prefs.edit().putString(KEY_THEME, mode.name).apply()
    }

    fun updatePhotoSort(sort: PhotoSort) {
        photoSort = sort
        prefs.edit().putString(KEY_PHOTO_SORT, sort.name).apply()
    }

    fun updateShowTraditionalFinds(value: Boolean) {
        showTraditionalFinds = value
        prefs.edit().putBoolean(KEY_PHOTO_TRADITIONAL, value).apply()
    }

    fun updateDailyGoal(goal: Int) {
        val coerced = coerceDailyGoal(goal)
        dailyGoal = coerced
        prefs.edit().putInt(KEY_DAILY_GOAL, coerced).apply()
    }

    fun updateNewWordsPerBatch(count: Int) {
        val coerced = coerceNewWordsPerBatch(count)
        newWordsPerBatch = coerced
        prefs.edit().putInt(KEY_NEW_WORDS_BATCH, coerced).apply()
    }

    private fun readThemeMode(): ThemeMode =
        runCatching { ThemeMode.valueOf(prefs.getString(KEY_THEME, null) ?: ThemeMode.AUTO.name) }
            .getOrDefault(ThemeMode.AUTO)

    private fun readPhotoSort(): PhotoSort =
        runCatching { PhotoSort.valueOf(prefs.getString(KEY_PHOTO_SORT, null) ?: PhotoSort.RECENT.name) }
            .getOrDefault(PhotoSort.RECENT)

    private fun readNudgeMode(): NudgeMode =
        runCatching { NudgeMode.valueOf(prefs.getString(KEY_NUDGE_MODE, null) ?: NudgeMode.ADAPTIVE.name) }
            .getOrDefault(NudgeMode.ADAPTIVE)

    private fun readDailyGoal(): Int = coerceDailyGoal(prefs.getInt(KEY_DAILY_GOAL, DEFAULT_DAILY_GOAL))

    private fun readNewWordsPerBatch(): Int =
        coerceNewWordsPerBatch(prefs.getInt(KEY_NEW_WORDS_BATCH, DEFAULT_NEW_WORDS_BATCH))

    companion object {
        const val PREFS = "app_settings"
        val DAILY_GOAL_CHOICES = listOf(10, 20, 30, 50)
        const val DEFAULT_DAILY_GOAL = 20
        val NEW_WORDS_BATCH_CHOICES = listOf(5, 10, 15)
        const val DEFAULT_NEW_WORDS_BATCH = 5
        private const val KEY_ANSWER_BUTTONS = "answer_buttons"
        private const val KEY_CARDS_LEFT = "cards_left"
        private const val KEY_PHOTO_DEFINITIONS = "photo_definitions"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_PHOTO_SORT = "photo_sort"
        private const val KEY_PHOTO_TRADITIONAL = "photo_show_traditional"
        private const val KEY_DAILY_GOAL = "daily_goal"
        private const val KEY_NEW_WORDS_BATCH = "new_words_per_batch"
        private const val KEY_NUDGE_ON = "nudge_enabled"
        private const val KEY_NUDGE_MODE = "nudge_mode"
        private const val KEY_NUDGE_INTERVAL = "nudge_interval_hours"
        private const val KEY_NUDGE_FROM = "nudge_window_start_min"
        private const val KEY_NUDGE_TO = "nudge_window_end_min"
        private const val KEY_NUDGE_STREAK = "nudge_streak_reminder"

        fun coerceDailyGoal(value: Int): Int = DAILY_GOAL_CHOICES.minBy { abs(it - value) }

        fun coerceNewWordsPerBatch(value: Int): Int = NEW_WORDS_BATCH_CHOICES.minBy { abs(it - value) }
    }
}
