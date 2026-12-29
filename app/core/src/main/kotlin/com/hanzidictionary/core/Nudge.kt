package com.hanzidictionary.core

import java.util.TimeZone
import kotlin.random.Random

/**
 * The study-reminder notification's brains, pulled out of the WorkManager job and the
 * receiver so every rule is a pure function a unit test can drive without a device — the
 * same split as [WidgetState]. The Android side owns the NotificationManager, the prefs and
 * the FSRS write; this file owns *whether to nudge* and *which card comes next*.
 *
 * A reminder is **open** from its first post until nothing is owed. [shouldNudge] decides when
 * one opens; [shouldReshow] decides when an open one that is no longer on screen (swiped away)
 * comes back. The opening cadence follows Yancey & Settles (KDD 2020, Duolingo): send around the
 * hour the learner last studied. Persisting until the deck is clear is a deliberate choice of
 * this app's user over that study's caution about repeated nudges.
 *
 * [shouldStreakNudge] is the exception to "open until nothing is owed": with the deck already
 * clear, one ahead card still keeps a live streak, and that reminder stays up until a review
 * lands today rather than closing on the same tick that posted it.
 */

enum class NudgeMode {
    /** Opens ~a day after the last review; after studying today, only if cards are still owed
     * an interval later. */
    ADAPTIVE,

    /** Opens once [NudgeSettings.intervalHours] hours have passed since the last nudge and review. */
    INTERVAL,
}

data class NudgeSettings(
    val enabled: Boolean = false,
    val mode: NudgeMode = NudgeMode.ADAPTIVE,
    /** Gap between opening nudges (interval mode) and how soon a swiped-away reminder returns
     * (both modes). */
    val intervalHours: Int = 4,
    /** Waking window, minutes after local midnight. Nothing is posted outside it. */
    val windowStartMin: Int = 9 * 60,
    val windowEndMin: Int = 21 * 60,
    /** Evening "your streak is at risk" reminder. Defaults on; [enabled] is still the master
     * switch and still ships off, so this never posts until reminders themselves are opted into. */
    val streakReminder: Boolean = true,
)

private const val HOUR_MS = 3_600_000L

/** How close to the window's end the streak reminder may speak. */
private const val STREAK_TAIL_MIN = 3 * 60

/** Adaptive mode waits this long after the last review, so the nudge lands near the hour
 * you habitually study rather than at a fixed clock time (Duolingo uses ~23.5h). */
internal const val ADAPTIVE_GAP_HOURS = 23L

/**
 * Should the hourly job open a reminder right now?
 *
 * [lastReviewAt] is the newest `review_log` row from *any* origin (app, widget,
 * notification); [lastNudgeAt] is when the previous reminder opened.
 */
fun shouldNudge(
    now: Long,
    settings: NudgeSettings,
    lastReviewAt: Long?,
    lastNudgeAt: Long?,
    hasDue: Boolean,
    tz: TimeZone = TimeZone.getDefault(),
): Boolean {
    if (!settings.enabled || !hasDue) return false
    if (!inWindow(now, settings, tz)) return false

    val sinceReview = lastReviewAt?.let { now - it }
    val sinceNudge = lastNudgeAt?.let { now - it }
    val interval = settings.intervalHours.coerceAtLeast(1) * HOUR_MS

    return when (settings.mode) {
        NudgeMode.ADAPTIVE -> {
            // Studied today with cards still owed: the habit happened, but the work didn't finish.
            val studiedToday = lastReviewAt != null && localDay(lastReviewAt, tz) == localDay(now, tz)
            val gap = if (studiedToday) interval else ADAPTIVE_GAP_HOURS * HOUR_MS
            // The worker ticks hourly. Someone who studied late yesterday (21:30, window to
            // 21:00) reaches the day-long gap only after today's window has shut, and used to
            // hear nothing until tomorrow morning — a whole day skipped. So the last tick
            // inside the window speaks for a day with no study in it, gap or no gap.
            val lastChanceToday = !studiedToday && !inWindow(now + HOUR_MS, settings, tz)
            (sinceReview == null || sinceReview >= gap || lastChanceToday) &&
                (sinceNudge == null || sinceNudge >= gap || (lastChanceToday && sinceNudge >= interval))
        }
        NudgeMode.INTERVAL ->
            (sinceReview == null || sinceReview >= interval) && (sinceNudge == null || sinceNudge >= interval)
    }
}

/**
 * Should an already-open reminder that isn't on screen be posted again? [dismissedAt] is when
 * the user swiped it away, or null if it was only hidden (the app came to the foreground).
 */
fun shouldReshow(
    now: Long,
    settings: NudgeSettings,
    dismissedAt: Long?,
    tz: TimeZone = TimeZone.getDefault(),
): Boolean {
    if (!settings.enabled || !inWindow(now, settings, tz)) return false
    return dismissedAt == null || now - dismissedAt >= settings.intervalHours.coerceAtLeast(1) * HOUR_MS
}

internal fun inWindow(now: Long, settings: NudgeSettings, tz: TimeZone): Boolean {
    val minuteOfDay = minuteOfDay(now, tz)
    val start = settings.windowStartMin
    val end = settings.windowEndMin
    return if (start <= end) minuteOfDay in start until end
    // A window that wraps midnight (e.g. 22:00–06:00).
    else minuteOfDay >= start || minuteOfDay < end
}

/**
 * Once-a-day evening nudge when a live streak has not been kept today. [shouldNudge] stays
 * quiet here — nothing is owed — but one ahead card is still what keeps the run. Speaks only
 * in the last three hours of the waking window, and not again after any reminder has already
 * opened today.
 */
fun shouldStreakNudge(
    now: Long,
    settings: NudgeSettings,
    streak: StreakState,
    lastNudgeAt: Long?,
    tz: TimeZone = TimeZone.getDefault(),
): Boolean {
    if (!settings.enabled || !settings.streakReminder) return false
    if (streak.current < 1 || streak.studiedToday) return false
    if (!inStreakTail(now, settings, tz)) return false
    return lastNudgeAt == null || localDay(lastNudgeAt, tz) != localDay(now, tz)
}

/** Last [STREAK_TAIL_MIN] minutes of the waking window. A shorter window is all tail.
 * "Last" is measured back from the window's end, so a window that wraps midnight
 * (22:00–01:00) still ends on the far side of midnight, same as [inWindow]. */
private fun inStreakTail(now: Long, settings: NudgeSettings, tz: TimeZone): Boolean {
    if (!inWindow(now, settings, tz)) return false
    val minuteOfDay = minuteOfDay(now, tz)
    val end = settings.windowEndMin
    val remaining = if (minuteOfDay < end) end - minuteOfDay else end + 24 * 60 - minuteOfDay
    return remaining <= STREAK_TAIL_MIN
}

private fun minuteOfDay(now: Long, tz: TimeZone): Int =
    (((now + tz.getOffset(now)) % DAY_MS) / 60_000L).toInt()

/** The card just graded in a notification session, kept so the next render can show what the
 * answer was — a ✗ should still teach you something. */
data class NudgeGraded(val front: String, val answer: String, val knew: Boolean)

/**
 * A notification session: the card on screen, the one just graded, and how many were done.
 * `card == null` means the session is over: nothing is owed any more.
 */
data class NudgeSession(
    val card: WidgetCardInfo?,
    val previous: NudgeGraded? = null,
    val graded: Int = 0,
)

/** Picks the opening card of a session. Reuses the widget's picker so the notification and
 * the widget draw from the same pool by the same rule, minus "ahead" top-ups nobody is owed. */
fun startNudgeSession(
    deck: List<DeckEntry>,
    summarize: (StudyItem) -> WidgetCardInfo?,
    random: Random = Random.Default,
): NudgeSession =
    NudgeSession(pickWidgetCard(deck.filter { it.bucket != DeckBucket.AHEAD }, summarize, random = random))

/** The card that keeps a streak when nothing is owed: the top of the ahead bucket.
 * The deck builder already sorts that bucket by ascending predicted recall, same as practice-ahead. */
fun startStreakNudgeSession(
    deck: List<DeckEntry>,
    summarize: (StudyItem) -> WidgetCardInfo?,
): NudgeSession {
    val top = deck.firstOrNull { it.bucket == DeckBucket.AHEAD } ?: return NudgeSession(null)
    return NudgeSession(summarize(top.item))
}

/**
 * Advances [prev] after the card on screen was graded with [rating]. The graded card is kept
 * off the next draw, and the session ends when the deck has nothing owed left. The caller has already written the FSRS grade and rebuilt [deck] afterwards,
 * so a card that just became due again in ten minutes won't be redealt.
 */
fun nextNudgeSession(
    prev: NudgeSession,
    rating: Rating,
    deck: List<DeckEntry>,
    summarize: (StudyItem) -> WidgetCardInfo?,
    random: Random = Random.Default,
): NudgeSession {
    val done = prev.card ?: return prev
    val graded = prev.graded + 1
    val previous = NudgeGraded(done.front, done.answer, knew = rating != Rating.AGAIN)
    // Only cards that actually need a look: a notification that dealt "ahead" cards would
    // pad the session with reviews nobody was owed.
    val live = deck.filter { it.bucket != DeckBucket.AHEAD }
    val next = pickWidgetCard(live, summarize, avoid = done.item.itemId, random = random)
    return NudgeSession(next, previous, graded)
}

/** How many cards are waiting: the reminder's headline. */
fun nudgeTitle(dueCount: Int): String = if (dueCount <= 1) "1 card" else "$dueCount cards"

/** The evening streak reminder's headline. */
fun streakNudgeTitle(streakDays: Int): String = "$streakDays-day streak, nothing studied today"

/** Closing line once the session's deck is clear. A zero streak is left out, so a first day
 * doesn't claim a run. */
fun nudgeDoneTitle(graded: Int, streakDays: Int): String =
    if (streakDays >= 1) "$graded reviewed, $streakDays-day streak" else "$graded reviewed"

/**
 * "12 of 20 today, 5-day streak" under the headline. Null when there is nothing to report, no
 * live streak and no review today, so an empty day doesn't claim a "0-day streak". The streak
 * half also drops when [streakInTitle], or the reminder would say it twice.
 */
fun nudgeStatusLine(streakDays: Int, reviews: Long, goal: Int, streakInTitle: Boolean): String? {
    if (streakDays <= 0 && reviews <= 0L) return null
    val progress = "$reviews of $goal today"
    return if (streakDays > 0 && !streakInTitle) "$progress, $streakDays-day streak" else progress
}
