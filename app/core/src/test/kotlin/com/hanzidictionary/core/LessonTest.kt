package com.hanzidictionary.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.hanzidictionary.core.db.HanziDatabase
import java.net.URLEncoder
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LessonTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: HanziRepository

    @BeforeTest
    fun setup() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        HanziDatabase.Schema.create(driver)
        driver.execute(null, "INSERT INTO glyph(id, char, definition, scripts) VALUES ('U+957F', '长', 'long', '')", 0)
        word("w_order", "点菜", "點菜", "diǎn cài", """["to order dishes"]""", 20285)
        word("w_compass", "东西", "東西", "dōng xī", """["east and west"]""", 111)
        word("w_thing", "东西", "東西", "dōng xi", """["thing", "stuff"]""", 111)
        word("w_where", "哪儿", "哪兒", "nǎ r", """["where?"]""", 354)
        word("w_daughter", "女儿", "女兒", "nǚ ér", """["daughter"]""", 448)
        repo = HanziRepository(driver)
    }

    @AfterTest
    fun teardown() = driver.close()

    private fun word(id: String, simp: String, trad: String, pinyin: String, defs: String, freq: Int) {
        driver.execute(null, "INSERT INTO word(id, simp, trad, pinyin, defs, freq_rank) VALUES (?, ?, ?, ?, ?, ?)", 6) {
            bindString(0, id)
            bindString(1, simp)
            bindString(2, trad)
            bindString(3, pinyin)
            bindString(4, defs)
            bindLong(5, freq.toLong())
        }
    }

    private fun idsFor(text: String, pinyin: String? = null) =
        repo.lessonMatches(listOf(LessonWord(text, pinyin))).values.single().map { it.item.itemId }

    private val threeWords = listOf(LessonWord("点菜"), LessonWord("菜单"), LessonWord("东西", "dōngxi"))

    @Test
    fun aLinkReadsTheSameHoweverAChatAppRewroteIt() {
        val payload = "点菜,菜单,东西:dōngxi"
        val encoded = URLEncoder.encode(payload, "UTF-8")
        for (link in listOf(
            LESSON_LINK + payload,
            LESSON_LINK + encoded,
            "https://ethanez713.github.io/hanzi/?hl=en-US#$encoded",
            "https://ethanez713.github.io/hanzi#$payload",
            "hanzi://import/#$encoded",
            "Nice work today! [Add these words](${LESSON_LINK}$payload) 再见",
        )) {
            assertTrue(hasLessonLink(link), link)
            assertEquals(threeWords, parseLesson(link), link)
        }
    }

    @Test
    fun aCutOffLinkKeepsTheWordsBeforeTheCut() {
        assertEquals("点菜", parseLesson("${LESSON_LINK}点菜,%E8%8F").first().text)
    }

    @Test
    fun textWithoutALinkGivesItsWordsButNotItsSentences() {
        assertFalse(hasLessonLink("点菜 diǎn cài"))
        assertEquals(
            listOf("点菜", "菜单"),
            parseLesson("1. 点菜 (diǎn cài)\n2. 菜单, 点菜\n我想要一杯热的咖啡谢谢你").map { it.text },
        )
        assertEquals(emptyList(), parseLesson("no Chinese here, https://example.com/#abc"))
    }

    @Test
    fun aHugeLinkIsCutToOneSitting() {
        val payload = (0 until 2_000).joinToString(",") { "点" + String(Character.toChars(0x4E00 + it)) }
        assertEquals(LESSON_MAX_WORDS, parseLesson(LESSON_LINK + payload).size)
    }

    @Test
    fun pinyinPicksTheReadingInMarksOrNumbers() {
        for (written in listOf("dōngxi", "dōng xi", "dong1xi5", "dong1 xi")) {
            assertEquals(listOf("w_thing"), idsFor("东西", written), written)
        }
        assertEquals(listOf("w_compass"), idsFor("东西", "dong1xi1"))
        assertEquals(listOf("w_where"), idsFor("哪儿", "na3r"))
        assertTrue(samePinyin("nv3er2", "nǚ ér"))
        assertTrue(samePinyin("nu:3 er2", "nǚ ér"))
        assertFalse(samePinyin("nu3er2", "nǚ ér"))
    }

    @Test
    fun anUnhelpfulReadingStillFindsTheWord() {
        assertEquals(listOf("w_order"), idsFor("点菜", "dian cai"))
        assertEquals(listOf("w_order"), idsFor("点菜", "nonsense"))
    }

    @Test
    fun traditionalFormsAndSingleCharactersAreFound() {
        assertEquals(listOf("w_order"), idsFor("點菜"))
        assertEquals(listOf("U+957F"), idsFor("长", "zhǎng"))
    }

    @Test
    fun onlyTheLikeliestNewEntryIsSuggested() {
        val words = listOf("点菜", "东西", "哪儿", "长", "没有的").map { LessonWord(it) }
        val rows = lessonRows(words, repo, saved = setOf("w_order"), archived = setOf("w_where"))
        assertEquals(
            listOf(
                Triple("w_order", LessonStatus.SAVED, false),
                Triple("w_thing", LessonStatus.NEW, true),
                Triple("w_compass", LessonStatus.NEW, false),
                Triple("w_where", LessonStatus.ARCHIVED, false),
                Triple("U+957F", LessonStatus.NEW, true),
                Triple(null, LessonStatus.NOT_FOUND, false),
            ),
            rows.map { Triple(it.summary?.item?.itemId, it.status, it.suggested) },
        )
        assertNull(rows.last().summary)
        assertEquals("没有的", rows.last().text)
    }

    @Test
    fun theSameEntryNamedTwiceIsOneRow() {
        val rows = lessonRows(listOf(LessonWord("点菜"), LessonWord("點菜")), repo, emptySet(), emptySet())
        assertEquals(listOf("w_order"), rows.map { it.summary?.item?.itemId })
    }

    @Test
    fun theLinkInThePromptIsOneTheAppCanRead() {
        val known = repo.itemSummaries(listOf(StudyItem.word("w_order")))
        val prompt = lessonPrompt(known)
        assertTrue(prompt.endsWith("点菜 diǎn cài (to order dishes)"), prompt)
        assertEquals(threeWords, parseLesson(prompt))
    }
}
