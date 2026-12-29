package com.hanzidictionary.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WordPageTest {
    private fun page(simp: String, trad: String, pinyin: String?) =
        WordPage("w1", simp, trad, pinyin, emptyList(), null, null, emptyList(), emptyList(), emptyList())

    @Test
    fun eachCharacterGetsItsOwnSyllableInEitherScript() {
        val word = page("环境", "環境", "huán jìng")
        assertEquals("huán", word.syllableOf("环"))
        assertEquals("huán", word.syllableOf("環"))
        assertEquals("jìng", word.syllableOf("境"))
    }

    @Test
    fun aWordWhosePinyinDoesNotLineUpGivesNoSyllable() {
        assertNull(page("花儿", "花兒", "huār").syllableOf("花"))
        assertNull(page("环境", "環境", null).syllableOf("环"))
        assertNull(page("环境", "環境", "huán jìng").syllableOf("水"))
    }
}
