package com.hanzidictionary.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Every practice-session state transition, driven without Compose. */
class PracticeStateTest {

    private fun entry(id: String) = DeckEntry(StudyItem.character(id), null, DeckBucket.NEW)
    private fun ids(state: PracticeState) = state.deck.map { it.item.itemId }

    @Test
    fun revealFlipsTheCurrentCard() {
        assertTrue(PracticeState(listOf(entry("a"))).reveal().revealed)
    }

    @Test
    fun revealDoesNothingOnAnEmptyDeck() {
        assertFalse(PracticeState(emptyList()).reveal().revealed)
    }

    @Test
    fun collapseHidesTheAnswerWithoutMoving() {
        val next = PracticeState(listOf(entry("a"), entry("b")), revealed = true).collapse()
        assertFalse(next.revealed)
        assertEquals("a", next.current?.item?.itemId, "collapse must not advance")
    }

    @Test
    fun advanceWithRequeueSendsTheCardToTheBackFaceDown() {
        val next = PracticeState(listOf(entry("a"), entry("b"), entry("c")), revealed = true)
            .advance(requeue = true)
        assertEquals(listOf("b", "c", "a"), ids(next))
        assertEquals("b", next.current?.item?.itemId)
        assertFalse(next.revealed, "the next card must be face-down")
        assertEquals(1, next.dealt)
    }

    @Test
    fun advanceWithoutRequeueDropsTheCard() {
        val next = PracticeState(listOf(entry("a"), entry("b"), entry("c"))).advance(requeue = false)
        assertEquals(listOf("b", "c"), ids(next))
        assertEquals("b", next.current?.item?.itemId)
    }

    @Test
    fun advancingPastTheLastCardWrapsToTheStart() {
        val next = PracticeState(listOf(entry("a"), entry("b")), index = 1).advance(requeue = false)
        assertEquals(listOf("a"), ids(next))
        assertEquals(0, next.index)
        assertEquals("a", next.current?.item?.itemId)
    }

    @Test
    fun aOneCardDeckRequeuesOntoItselfAndBumpsDealt() {
        val next = PracticeState(listOf(entry("a")), revealed = true).advance(requeue = true)
        assertEquals("a", next.current?.item?.itemId)
        assertFalse(next.revealed)
        assertEquals(1, next.dealt, "dealt must bump so the card animation re-keys onto itself")
    }

    @Test
    fun missingTheLastCardKeepsItOnScreenRequeued() {
        // A miss on the final card: it re-queues to the back, index holds, so it stays up.
        val next = PracticeState(listOf(entry("a"), entry("b")), index = 1).advance(requeue = true)
        assertEquals(listOf("a", "b"), ids(next))
        assertEquals("b", next.current?.item?.itemId)
        assertEquals(1, next.dealt)
    }

    @Test
    fun advancingAnEmptyDeckIsANoOpButStaysCollapsed() {
        val next = PracticeState(emptyList(), revealed = true).advance(requeue = true)
        assertNull(next.current)
        assertFalse(next.revealed)
    }

    @Test
    fun aRebuiltDeckReopensOnThePinnedCard() {
        // The rule that stops a card vanishing when you look its own page up: the deck comes
        // back in a different order (new cards are shuffled per build) but the card you were
        // on is still the card on screen, still face-up if you had turned it over.
        val rebuilt = listOf(entry("c"), entry("a"), entry("b"))
        val state = deckOpenedAt(rebuilt, CardPin("b", revealed = true))
        assertEquals("b", state.current?.item?.itemId)
        assertTrue(state.revealed, "a card that was face-up comes back face-up")
        assertEquals(rebuilt.size, state.deck.size, "pinning reorders nothing")
    }

    @Test
    fun aPinnedCardThatHasLeftTheDeckFallsBackToTheTop() {
        // Graded, archived, or no longer due: there is nothing to preserve, so the deck opens
        // where it normally would — and face-down, whatever the pinned card was showing.
        val state = deckOpenedAt(listOf(entry("a"), entry("b")), CardPin("gone", revealed = true))
        assertEquals("a", state.current?.item?.itemId)
        assertFalse(state.revealed)
    }

    @Test
    fun noPinOpensTheDeckWithTheCallersDefault() {
        // The widget's "open this card already revealed" path, which has no pin on the first
        // build of a session.
        val state = deckOpenedAt(listOf(entry("a")), pin = null, fallbackRevealed = true)
        assertEquals("a", state.current?.item?.itemId)
        assertTrue(state.revealed)
    }

    private fun owed(id: String) = entry(id).copy(bucket = DeckBucket.DUE)
    private fun ahead(id: String) = entry(id).copy(bucket = DeckBucket.AHEAD)

    @Test
    fun aRefreshKeepsTheSessionsOrderAndTheCardOnScreen() {
        // a was skipped to the back; coming back to the app must not deal it first again.
        val session = PracticeState(listOf(entry("a"), entry("b"), entry("c")), revealed = false).advance(requeue = true)
        val next = session.reveal().refreshed(listOf(entry("c"), entry("a"), entry("b")), CardPin("b", revealed = true))
        assertEquals(listOf("b", "c", "a"), ids(next))
        assertEquals("b", next.current?.item?.itemId)
        assertTrue(next.revealed)
        assertEquals(session.dealt, next.dealt, "the same card is not dealt again, so its scroll and note stay")
    }

    @Test
    fun aRefreshPutsNewlyOwedCardsNextAndTopUpsLast() {
        val session = PracticeState(listOf(entry("a"), entry("b")))
        val next = session.refreshed(listOf(ahead("x"), owed("y"), entry("a"), entry("b")), CardPin("a", revealed = false))
        assertEquals(listOf("a", "y", "b", "x"), ids(next))
    }

    @Test
    fun aRefreshTakesTheNewScheduleOfACardItKeeps() {
        val next = PracticeState(listOf(entry("a"))).refreshed(listOf(owed("a")), CardPin("a", revealed = false))
        assertEquals(DeckBucket.DUE, next.current?.bucket)
    }

    @Test
    fun aRefreshThatLostTheCardOnScreenDealsTheNextOneFaceDown() {
        val session = PracticeState(listOf(entry("a"), entry("b"), entry("c")), index = 1, revealed = true)
        val next = session.refreshed(listOf(entry("c"), entry("a")), CardPin("b", revealed = true))
        assertEquals("c", next.current?.item?.itemId)
        assertFalse(next.revealed)
        assertEquals(1, next.dealt)
    }

    @Test
    fun aPinOnAnotherCardOrNoneOpensTheDeckAfresh() {
        val session = PracticeState(listOf(entry("a"), entry("b")), dealt = 4)
        val fresh = listOf(entry("b"), entry("a"), entry("w"))
        val widgetTap = session.refreshed(fresh, CardPin("w", revealed = true))
        assertEquals("w", widgetTap.current?.item?.itemId)
        assertTrue(widgetTap.revealed)
        assertTrue(widgetTap.dealt > session.dealt, "a different card is a new deal")
        assertEquals("b", session.refreshed(fresh, pin = null).current?.item?.itemId)
    }

    @Test
    fun thePinFollowsTheCardAndGoesWithTheLastOne() {
        val last = PracticeState(listOf(entry("a")), revealed = true)
        assertEquals(CardPin("a", revealed = true), last.pin)
        assertNull(last.advance(requeue = false).pin, "a graded last card must not be dealt again face-up")
    }

    @Test
    fun aGradeElsewhereDropsOnlyItsOwnPin() {
        val pin = CardPin("a", revealed = true)
        assertNull(pinAfterGradeElsewhere(pin, "a"))
        assertEquals(pin, pinAfterGradeElsewhere(pin, "b"))
    }

    @Test
    fun undoingAnArchivePutsTheCardBackOnScreenAsItWas() {
        val before = PracticeState(listOf(entry("a"), entry("b"), entry("c")), index = 1, revealed = true)
        val restored = before.advance(requeue = false).restored(entry("b"), revealed = true)
        assertEquals(listOf("a", "b", "c"), ids(restored))
        assertEquals("b", restored.current?.item?.itemId)
        assertTrue(restored.revealed)
        assertEquals(2, restored.dealt)
    }

    @Test
    fun restoringTheOnlyCardOrOneARefreshBroughtBackNeverDuplicatesIt() {
        val only = PracticeState(listOf(entry("a"))).advance(requeue = false).restored(entry("a"), revealed = false)
        assertEquals(listOf("a"), ids(only))
        val again = PracticeState(listOf(entry("b"), entry("a")), index = 1).restored(entry("b"), revealed = false)
        assertEquals("b", again.current?.item?.itemId)
        assertEquals(setOf("a", "b"), ids(again).toSet())
        assertEquals(2, again.deck.size)
    }

    @Test
    fun aSessionIsFinishedOnceItsLastCardLeavesNotWhenTheDeckWasNeverDealt() {
        val last = PracticeState(listOf(entry("a")))
        assertFalse(last.finished)
        assertFalse(last.advance(requeue = true).finished, "a missed card comes round again")
        assertTrue(last.advance(requeue = false).finished)
        assertFalse(PracticeState(emptyList()).finished, "an empty list is not a finished session")
    }

    @Test
    fun undoingTheLastArchiveReopensAFinishedSession() {
        val done = PracticeState(listOf(entry("a"))).advance(requeue = false)
        assertFalse(done.restored(entry("a"), revealed = false).finished)
    }
}
