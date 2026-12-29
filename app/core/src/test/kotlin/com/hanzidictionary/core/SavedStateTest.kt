package com.hanzidictionary.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a rotation keeps: the lookup trail and the chosen deck, as plain strings. */
class SavedStateTest {
    @Test
    fun aTrailComesBackWithItsRolesAndLabels() {
        val trail = listOf(
            LookupEntry(glyphId = "U+8BF7", displayText = "请"),
            LookupEntry(componentId = "青", role = ComponentRole.SOUND, fromGlyphId = "U+8BF7"),
            LookupEntry(wordId = "wabc123def456", displayText = "请坐"),
        )
        assertEquals(trail, decodeTrail(encodeTrail(trail)))
        assertEquals(emptyList(), decodeTrail(encodeTrail(emptyList())))
    }

    @Test
    fun aTrailSavedByAnotherVersionIsDroppedNotCrashedOn() {
        assertEquals(emptyList(), decodeTrail(listOf("U+8BF7", null)))
        assertEquals(emptyList(), decodeTrail(listOf(null, null, null, "x", null, null)), "an entry must name something")
    }

    @Test
    fun everyDeckSourceComesBack() {
        val sources = listOf(
            DeckSource.Everything,
            DeckSource.Encountered,
            DeckSource.UserList(7, "Signs: at 7:30"),
            DeckSource.UserList(8),
            DeckSource.Hsk(3),
            DeckSource.Series("青"),
            DeckSource.Series("ids:⿱龶月", ComponentRole.SOUND),
        )
        for (source in sources) assertEquals(source, decodeDeckSource(source.encoded()))
    }

    @Test
    fun anUnreadableDeckSourceIsNull() {
        for (bad in listOf("", "list", "list:x:name", "hsk:", "gone:1")) assertNull(decodeDeckSource(bad), bad)
    }
}
