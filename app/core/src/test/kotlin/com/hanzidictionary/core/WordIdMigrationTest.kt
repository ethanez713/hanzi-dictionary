package com.hanzidictionary.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.hanzidictionary.core.db.HanziDatabase
import com.hanzidictionary.core.userdb.UserDatabase
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** user.db crossing from positional word ids to stable ones, over a synthetic pack. */
class WordIdMigrationTest {
    private val userDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val packDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private lateinit var study: StudyRepository
    private lateinit var user: UserRepository
    private lateinit var hanzi: HanziRepository

    private val now = 1_700_000_000_000L
    private val studied = StudyItem.word("w000001")
    private val archived = StudyItem.word("w000002")
    private val character = StudyItem.character("U+597D")
    private val studiedStable = "waaaaaaaaaaaa"
    private val archivedStable = "wbbbbbbbbbbbb"

    @BeforeTest
    fun setup() {
        UserDatabase.Schema.create(userDriver)
        HanziDatabase.Schema.create(packDriver)
        packDriver.execute(
            null,
            "INSERT INTO word_id_alias VALUES ('w000001', '$studiedStable'), ('w000002', '$archivedStable')",
            0,
        )
        study = StudyRepository(userDriver, Fsrs(enableFuzz = false))
        user = UserRepository(userDriver)
        hanzi = HanziRepository(packDriver, packDriver)
    }

    @AfterTest
    fun teardown() {
        userDriver.close()
        packDriver.close()
    }

    @Test
    fun everyTableFollowsTheWordToItsStableId() {
        val list = study.createList("Saved", now)
        listOf(studied, archived, character).forEach { study.addToList(list, it, now) }
        study.grade(studied, Rating.GOOD, now = now)
        val card = study.grade(studied, Rating.GOOD, now = now + 3 * DAY_MS)
        study.archive(archived, now)

        assertEquals(2, migrateWordIds(hanzi, study))

        assertEquals(setOf(studiedStable, archivedStable, character.itemId), study.itemsInList(list).map { it.itemId }.toSet())
        assertEquals(card.copy(itemId = studiedStable), study.cardState(studiedStable))
        assertEquals(2, study.reviewHistory(listOf(studiedStable)).getValue(studiedStable).size)
        assertTrue(user.isKnown(archivedStable))
        assertTrue(study.storedWordIds().none { it.length == 7 })
        assertEquals(0, migrateWordIds(hanzi, study), "a second start has nothing left to do")
    }

    /** A widget or reminder tap can still carry an old id drawn before the migration ran. */
    @Test
    fun aStrayGradeUnderAnOldIdDoesNotStopTheNextStart() {
        study.grade(studied, Rating.GOOD, now = now)
        val card = study.grade(studied, Rating.GOOD, now = now + 3 * DAY_MS)
        migrateWordIds(hanzi, study)
        study.grade(studied, Rating.AGAIN, now = now + 4 * DAY_MS)

        migrateWordIds(hanzi, study)

        assertEquals(card.copy(itemId = studiedStable), assertNotNull(study.cardState(studiedStable)))
        assertNull(study.cardState(studied.itemId))
        assertTrue(study.storedWordIds().none { it.length == 7 })
    }

    /** CC-CEDICT corrects a pinyin: the entry's content-hash id changes and the pack maps it. */
    @Test
    fun aStableIdThatALaterPackReplacedFollowsItsWord() {
        val corrected = "wcccccccccccc"
        packDriver.execute(null, "INSERT INTO word_id_alias VALUES ('$studiedStable', '$corrected')", 0)
        val list = study.createList("Saved", now)
        listOf(StudyItem.word(studiedStable), character).forEach { study.addToList(list, it, now) }
        val card = study.grade(StudyItem.word(studiedStable), Rating.GOOD, now = now)

        assertEquals(1, migrateWordIds(hanzi, study))

        assertEquals(setOf(corrected, character.itemId), study.itemsInList(list).map { it.itemId }.toSet())
        assertEquals(card.copy(itemId = corrected), study.cardState(corrected))
    }
}
