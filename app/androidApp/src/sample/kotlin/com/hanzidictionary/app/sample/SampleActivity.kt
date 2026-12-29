package com.hanzidictionary.app.sample

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import com.hanzidictionary.app.MainActivity
import com.hanzidictionary.app.R
import com.hanzidictionary.app.nudge.NudgeNotifier
import com.hanzidictionary.app.nudge.NudgeScheduler
import com.hanzidictionary.app.nudge.NudgeStore
import com.hanzidictionary.app.nudge.nudgeDeck
import com.hanzidictionary.app.widget.PracticeWidgetProvider
import com.hanzidictionary.app.widget.PracticeWidgetUpdater
import com.hanzidictionary.app.widget.cardInfo
import com.hanzidictionary.core.DeckBucket
import com.hanzidictionary.core.LessonWord
import com.hanzidictionary.core.NudgeGraded
import com.hanzidictionary.core.NudgeSession
import com.hanzidictionary.core.Rating
import com.hanzidictionary.core.StudyItem
import com.hanzidictionary.core.WidgetState
import com.hanzidictionary.core.glyphIdOfChar
import com.hanzidictionary.core.widgetView
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Puts the sample build in a chosen state, by adb:
 *
 *     am start -n com.hanzidictionary.app.sample/com.hanzidictionary.app.sample.SampleActivity --es seed full
 *
 * `seed`: full | empty | done (nothing due) | thin (few new words).
 * `remind`: card | streak | done. `signs`: true puts invented photos in front of the scanner.
 * `widgets`: true lays the home-screen widget out at several sizes, under its picker preview.
 */
class SampleActivity : Activity() {
    private val app get() = application as SampleApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val seed = intent.getStringExtra("seed")
        val remind = intent.getStringExtra("remind")
        val signs = intent.getBooleanExtra("signs", false)
        if (intent.getBooleanExtra("widgets", false)) return showWidgets()
        thread {
            seed?.let { clear(); seed(it) }
            if (signs) app.signsTakenAt = System.currentTimeMillis()
            if (remind != null) remind(remind) else startActivity(Intent(this, MainActivity::class.java))
            PracticeWidgetUpdater.refresh(this)
            finish()
        }
    }

    private fun showWidgets() {
        val density = resources.displayMetrics.density
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.GRAY)
            setPadding(0, (40 * density).toInt(), 0, 0)
        }
        setContentView(page)
        fun place(view: View, width: Int, height: Int) = page.addView(
            view,
            LinearLayout.LayoutParams((width * density).toInt(), (height * density).toInt()).apply { bottomMargin = (4 * density).toInt() },
        )
        place(layoutInflater.inflate(R.layout.widget_preview, page, false), 250, 80)
        thread {
            val cards = listOf("请", "号码", "红绿灯").mapNotNull { text -> itemFor(text)?.let { cardInfo(app, it) } }
            runOnUiThread {
                for ((width, state) in listOf(250 to WidgetState(null)) +
                    cards.flatMap { listOf(250 to WidgetState(it), 250 to WidgetState(it, revealed = true)) } +
                    listOf(180 to WidgetState(cards[1], revealed = true), 380 to WidgetState(cards[2], revealed = true))
                ) {
                    place(PracticeWidgetProvider.drawn(this, width, 80, widgetView(state), state).apply(this, page), width, 80)
                }
            }
        }
    }

    private fun clear() {
        app.studyRepository.lists()
        openOrCreateDatabase("user.db", MODE_PRIVATE, null).use { db ->
            for (table in listOf("known_item", "study_list", "list_item", "card_state", "review_log", "app_pref", "lookup_event", "confusion_event", "scan_state", "photo_find")) {
                db.delete(table, null, null)
            }
        }
        app.signsTakenAt = 0L
        app.practiceCardPin = null
        app.studyHistory.clear()
        app.userRepository.setLastScanTimestamp(System.currentTimeMillis())
    }

    private fun seed(kind: String) {
        if (kind == "empty") return
        val now = System.currentTimeMillis()
        val study = app.studyRepository
        val random = Random(7)
        val levels = app.hskLevels
        app.userRepository.importKnown(levels.getValue(1).take(214) + levels.getValue(2).take(96) + levels.getValue(3).take(20))

        val lists = LISTS.mapIndexed { i, (name, text) ->
            study.createList(name, now - (150 - i) * DAY) to text.split(" ").mapNotNull(::itemFor)
        }
        study.setActiveListId(lists.first().first)
        lists.forEachIndexed { i, (list, items) ->
            items.forEachIndexed { n, item ->
                val fresh = kind == "full" && n % 6 == 5
                val added = now - (if (fresh) 1L else 118L - (n * 7 + i * 3) % 70) * DAY
                study.addToList(list, item, added)
                if (!fresh) review(item, added, now, hard = n % 7 == 3, random, untilNow = kind != "full")
            }
        }
        if (kind != "thin") return seedDictionary(now)
        study.lists().drop(1).forEach { study.deleteList(it.id) }
    }

    /** Grades [item] on each day it falls due, as a learner who mostly remembers would. */
    private fun review(item: StudyItem, from: Long, now: Long, hard: Boolean, random: Random, untilNow: Boolean) {
        var at = from + random.nextLong(8 * HOUR)
        val end = if (untilNow) now - 60_000 else now - 2 * HOUR
        while (at < end) {
            val rating = if (random.nextFloat() < if (hard) 0.45f else 0.09f) Rating.AGAIN else Rating.GOOD
            val card = app.studyRepository.grade(item, rating, now = at)
            at = maxOf(card.due, at + 10 * 60_000) + random.nextLong(20 * HOUR)
        }
        if (untilNow) repeat(2) { app.studyRepository.grade(item, Rating.GOOD, now = end + it * 1000L) }
    }

    private fun seedDictionary(now: Long) {
        PHOTO_CHARS.forEachIndexed { i, char -> app.userRepository.recordPhotoFind(glyphIdOfChar(char.toString()), "sample-photo-${i / 4}", now - i * HOUR) }
        "请晴情银饮说".forEach { app.userRepository.logLookup(glyphIdOfChar(it.toString())) }
    }

    private fun itemFor(text: String): StudyItem? {
        if (text.length == 1) return StudyItem.character(glyphIdOfChar(text))
        val word = LessonWord(text, null)
        return app.repository.lessonMatches(listOf(word))[word]?.firstOrNull()?.item
    }

    private fun remind(kind: String) {
        val store = NudgeStore(app)
        val deck = nudgeDeck(app)
        val now = System.currentTimeMillis()
        when (kind) {
            "streak" -> {
                store.openReminder(now, holdsStreak = true)
                NudgeScheduler.postFresh(app, deck, 0, streakDays = 12)
            }
            "done" -> {
                NudgeScheduler.postFresh(app, deck.take(1), 1)
                val session = checkNotNull(store.loadSession())
                val last = checkNotNull(session.card)
                NudgeNotifier.post(app, store.title, NudgeSession(null, NudgeGraded(last.front, last.answer, knew = true), 9), streakInTitle = false)
            }
            else -> {
                store.openReminder(now)
                NudgeScheduler.postFresh(app, deck, deck.count { it.bucket != DeckBucket.AHEAD })
            }
        }
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR

        val LISTS = listOf(
            "Saved" to "请 情 晴 银行 邮局 取款 换 排队 号码 窗口 护照 地铁 站 票 出口 方向 附近 远 走路 迷路 地图 红绿灯 睡 想 朋友 准备 办法 影响 经验 环境",
            "At the restaurant" to "菜单 服务员 辣 酸 汤 饺子 筷子 买单 味道 点菜 牛肉 米饭 茶 杯 盘 饮料",
            "Radicals with water" to "河 海 湖 洗 酒 泪 汗 池 温 清 深 浅",
        )
        const val PHOTO_CHARS = "鲜炒烧鸭糖醋蒸鱼锅贴營業時間禁烟推拉售票处换乘"
    }
}
