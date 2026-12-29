package com.hanzidictionary.app.nudge

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.MainActivity
import com.hanzidictionary.app.R
import com.hanzidictionary.app.widget.CardArt
import com.hanzidictionary.app.widget.CardArt.Face
import com.hanzidictionary.app.widget.PracticeWidgetProvider
import com.hanzidictionary.app.widget.setArt
import com.hanzidictionary.core.NudgeGraded
import com.hanzidictionary.core.NudgeSession
import com.hanzidictionary.core.Rating
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.nudgeDoneTitle
import com.hanzidictionary.core.nudgeStatusLine
import kotlin.math.min

/**
 * Builds and posts the study-reminder notification — the practice screen in miniature, in its
 * own palette and type (see [CardArt] for why the text is drawn rather than set).
 *
 * Same verbs as the widget and the practice swipes, for the same reason: a notification (like
 * a widget) gets taps and no gestures, so Again and Knew are buttons, and tapping the card or
 * Reveal opens it in the app. The two grades are written in place via
 * [NudgeReceiver]; there is no Hard/Easy here, as everywhere else in the app.
 *
 * A custom RemoteViews body does the drawing, but it sits inside a
 * `DecoratedCustomViewStyle` so the system still supplies the small icon, app name and
 * timestamp — and gives the user the usual long-press → mute controls.
 */
internal object NudgeNotifier {
    // Channel importance/vibration are frozen once a channel exists, so silencing the reminder
    // needed a new id; the old one (IMPORTANCE_DEFAULT, buzzed on every hourly post) is deleted.
    const val CHANNEL_ID = "study_reminders_silent"
    private const val LEGACY_CHANNEL_ID = "study_reminders"
    const val ACTION_GRADE = "com.hanzidictionary.app.nudge.GRADE"
    const val ACTION_DISMISS = "com.hanzidictionary.app.nudge.DISMISS"
    const val EXTRA_RATING = "rating"

    /** The card the gutter tap was drawn for. A tap on a stale notification (a second tap
     * landing before the re-post) carries the old id and is dropped rather than graded onto
     * the wrong card. */
    const val EXTRA_ITEM = "item"

    private const val NOTIFICATION_ID = 1001

    /** How long the closing "N reviewed" card lingers before clearing itself. */
    private const val DONE_TIMEOUT_MS = 8_000L

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
        // LOW = shown in the shade with no sound, vibration or heads-up popup; the explicit
        // flags keep it silent even if a device's defaults for a new channel differ.
        val channel = NotificationChannel(CHANNEL_ID, "Study reminders", NotificationManager.IMPORTANCE_LOW).apply {
            description = "A flashcard you can grade straight from the notification."
            enableVibration(false)
            setSound(null, null)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun canPost(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun cancel(context: Context) = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)

    fun isShowing(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == NOTIFICATION_ID }

    /**
     * Posts (or replaces) the reminder for [session]. The channel is silent, so a re-post never
     * alerts. [streakInTitle] is true when [title] is the evening streak reminder, so the
     * status line under it doesn't repeat the run the headline already named.
     */
    @SuppressLint("MissingPermission") // guarded by canPost(); the permission itself is requested from Settings
    fun post(context: Context, title: String, session: NudgeSession, streakInTitle: Boolean) {
        if (!canPost(context)) return
        // A live card never goes up over the open app. The checks upstream run before the
        // slow first render (the font load), and a grade's re-post can land just after the app
        // hid the reminder, so check again at the last moment. The reminder stays open in its
        // store; leaving the app puts it back (reshowOnLeave).
        if (session.card != null && (context.applicationContext as? HanziApp)?.inForeground == true) return
        ensureChannel(context)
        val card = session.card
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_study)
            // The app's accent on the shade header (icon and app name), as on its own chrome.
            .setColor(ContextCompat.getColor(context, R.color.nudge_accent))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(false)

        if (card == null) {
            // Session over: say how it went, keep the last answer, then get out of the way.
            // The line is a bitmap, same as the live card: a system-font title would be the
            // only text in the shade not drawn in the app's faces.
            val last = session.previous
            val streakDays = (context.applicationContext as? HanziApp)?.studyRepository?.streakState()?.current ?: 0
            val headline = nudgeDoneTitle(session.graded, streakDays)
            val art = CardArt(context)
            val done = RemoteViews(context.packageName, R.layout.notification_done)
            val width = contentWidthDp(context) - 20f
            done.setArt(context, R.id.nudge_done_title, art.line(headline, Face.HEADING, 17f, width), R.color.nudge_ink, headline)
            val detail = last?.let { "${it.front}  ${it.answer}" }
            if (detail != null) {
                done.setViewVisibility(R.id.nudge_done_detail, View.VISIBLE)
                done.setArt(context, R.id.nudge_done_detail, art.line(detail, Face.SANS, 13f, width), R.color.nudge_text_muted, detail)
            }
            builder
                .setContentTitle(headline)
                .setContentText(detail)
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(done)
                .setContentIntent(openIntent(context, null))
                .setAutoCancel(true)
                .setTimeoutAfter(DONE_TIMEOUT_MS)
        } else {
            val art = CardArt(context)
            val status = readNudgeStatus(context, streakInTitle)
            builder
                .setContentTitle(title)
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(collapsed(context, art, card.item, card.front))
                .setCustomBigContentView(expanded(context, art, card.item, card.front, title, session.previous, status))
                .setContentIntent(openIntent(context, card.item))
                .setDeleteIntent(dismissIntent(context))
        }
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build())
    }

    /** The one-row strip: the character between its two grades. */
    private fun collapsed(context: Context, art: CardArt, item: StudyItem, front: String): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.notification_card_small)
        views.setArt(context, R.id.nudge_glyph, art.glyph(front, contentWidthDp(context) / 3f - 12f, 40f), R.color.nudge_ink, front)
        bindGrades(context, views, art, contentWidthDp(context) / 3f)
        bindTaps(context, views, item)
        return views
    }

    private fun expanded(
        context: Context,
        art: CardArt,
        item: StudyItem,
        front: String,
        title: String,
        previous: NudgeGraded?,
        status: String?,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.notification_card)
        val width = contentWidthDp(context) - 20f
        // The card stays face-down, as the study card's front does: Reveal opens it in the app
        // with the answer showing. Only the card just graded is shown answered.
        val glyphWidth = if (front.length == 1) 56f else min(front.length * 40f, width * 0.45f)
        val beside = width - glyphWidth - 14f
        views.setArt(context, R.id.nudge_glyph, art.glyph(front, glyphWidth, 56f), R.color.nudge_ink, front)
        views.setArt(context, R.id.nudge_title, art.line(title, Face.HEADING, 17f, beside), R.color.nudge_ink, title)
        if (status != null) {
            views.setViewVisibility(R.id.nudge_status, View.VISIBLE)
            views.setArt(context, R.id.nudge_status, art.line(status, Face.SANS, 12f, beside), R.color.nudge_text_muted, status)
        }
        if (previous != null) {
            val said = "${if (previous.knew) "Knew" else "Again"}: ${previous.front}  ${previous.answer}"
            views.setViewVisibility(R.id.nudge_previous, View.VISIBLE)
            views.setArt(
                context, R.id.nudge_previous, art.line(said, Face.SANS, 13f, width),
                if (previous.knew) R.color.nudge_ok else R.color.nudge_meaning, said,
            )
        }
        bindGrades(context, views, art, width / 3f)
        views.setArt(context, R.id.zone_reveal_label, art.line("Reveal", Face.SANS_BOLD, 14f, width / 3f), R.color.nudge_ink)
        views.setOnClickPendingIntent(R.id.zone_reveal, openIntent(context, item))
        bindTaps(context, views, item)
        return views
    }

    private fun bindGrades(context: Context, views: RemoteViews, art: CardArt, maxWidthDp: Float) {
        views.setArt(context, R.id.zone_miss_label, art.line("Again", Face.SANS_BOLD, 14f, maxWidthDp), R.color.nudge_meaning)
        views.setArt(context, R.id.zone_knew_label, art.line("Knew", Face.SANS_BOLD, 14f, maxWidthDp), R.color.nudge_ok)
    }

    /**
     * Streak and today's goal under the headline. Null hides the line: nothing to say,
     * or the read itself failed — an empty or unopened db must not take the post down.
     * The count is goalReviewsToday: a triage "know" is a claim, not a review.
     */
    private fun readNudgeStatus(context: Context, streakInTitle: Boolean): String? = runCatching {
        val app = context.applicationContext as HanziApp
        val now = System.currentTimeMillis()
        nudgeStatusLine(
            streakDays = app.studyRepository.streakState(now).current,
            reviews = app.studyRepository.goalReviewsToday(now),
            goal = app.settings.dailyGoal,
            streakInTitle = streakInTitle,
        )
    }.getOrNull()

    /** Usable body width of a notification, in dp: screen minus the shade's side margins and the
     * decorated style's own padding. An estimate, and the ImageViews scale down to fit. */
    private fun contentWidthDp(context: Context): Float =
        (context.resources.configuration.screenWidthDp - 64).coerceIn(200, 420).toFloat()

    private fun bindTaps(context: Context, views: RemoteViews, item: StudyItem) {
        views.setOnClickPendingIntent(R.id.zone_miss, gradeIntent(context, Rating.AGAIN, item))
        views.setOnClickPendingIntent(R.id.zone_knew, gradeIntent(context, Rating.GOOD, item))
        views.setOnClickPendingIntent(R.id.zone_card, openIntent(context, item))
    }

    /** Fired when the user swipes the reminder away, so [NudgeReceiver] can time its return.
     * Deliberately absent from the closing card, whose own timeout would otherwise count. */
    private fun dismissIntent(context: Context): PendingIntent {
        val intent = Intent(context, NudgeReceiver::class.java).apply {
            action = ACTION_DISMISS
            data = Uri.parse("hanzi://nudge/dismiss")
        }
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun gradeIntent(context: Context, rating: Rating, item: StudyItem): PendingIntent {
        val intent = Intent(context, NudgeReceiver::class.java).apply {
            action = ACTION_GRADE
            putExtra(EXTRA_RATING, rating.name)
            putExtra(EXTRA_ITEM, item.itemId)
            // Extras don't distinguish PendingIntents; the data URI does — one per verb *and
            // card*. With one URI per verb, FLAG_UPDATE_CURRENT rewrote the shared intent's item
            // to the next card before SystemUI redrew, and a quick second tap passed the check.
            data = Uri.parse("hanzi://nudge/grade/${rating.name}/${Uri.encode(item.itemId)}")
        }
        return PendingIntent.getBroadcast(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Opens the app on [item] through the widget's own hand-off — same extras, same
     * `MainActivity` path — so the card is pinned and shown revealed; `EXTRA_PRACTICE_SHEET =
     * false` keeps the lookup sheet from opening over it. A direct activity PendingIntent, never
     * a trampoline: Android 12+ blocks starting an activity from a notification-tap receiver or
     * service.
     */
    private fun openIntent(context: Context, item: StudyItem?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (item != null) {
                putExtra(PracticeWidgetProvider.EXTRA_PRACTICE_ITEM, item.itemId)
                putExtra(PracticeWidgetProvider.EXTRA_PRACTICE_KIND, item.kind)
                // The card's brief answer is what a reminder tap is for, not the full page.
                putExtra(PracticeWidgetProvider.EXTRA_PRACTICE_SHEET, false)
            }
            data = Uri.parse("hanzi://nudge/open/${item?.itemId.orEmpty()}")
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
