package com.hanzidictionary.core

/**
 * The in-session state of a practice run, pulled out of the Compose screen so every
 * transition — reveal, hide, advance, requeue — is a pure function unit tests can drive
 * without a device. The screen holds one of these in a `mutableStateOf` and reassigns it;
 * the FSRS grade / archive writes are side effects the screen does *alongside* [advance].
 *
 * [dealt] counts advances. The card view keys its throw animation on it so a card that
 * re-queues onto itself (a one-card deck, a miss on the last card) still resets to centre
 * instead of being stranded where it was thrown.
 */
data class PracticeState(
    val deck: List<DeckEntry>,
    val index: Int = 0,
    val revealed: Boolean = false,
    val dealt: Int = 0,
) {
    /** The card on screen, or null once the deck is spent. */
    val current: DeckEntry? get() = deck.getOrNull(index)

    /** Every dealt card has been worked through. A recalled card leaves [deck], so a spent deck is empty too. */
    val finished: Boolean get() = current == null && dealt > 0

    /** Flip the current card face-up. A no-op with nothing on screen. */
    fun reveal(): PracticeState = if (current == null) this else copy(revealed = true)

    /** Hide the answer again without moving on — used when the prompt direction toggles. */
    fun collapse(): PracticeState = copy(revealed = false)

    /**
     * Drop the current card and move to the next. [requeue] sends it to the back of the
     * session instead (a miss, or a skip) so it comes round again; a recalled or archived
     * card leaves for good. Either way the next card is **face-down** — [revealed] resets,
     * so an answer never carries over to a different card.
     */
    fun advance(requeue: Boolean): PracticeState {
        val entry = current ?: return copy(revealed = false)
        val rest = deck.filterIndexed { i, _ -> i != index }
        val newDeck = if (requeue) rest + entry else rest
        val newIndex = if (index >= newDeck.size) 0 else index
        return copy(deck = newDeck, index = newIndex, revealed = false, dealt = dealt + 1)
    }

    /** What to hold on to so a rebuilt deck reopens here; null once the deck is spent. */
    val pin: CardPin? get() = current?.let { CardPin(it.item.itemId, revealed) }

    /** An archive undone: [entry] is on screen again, turned the way it was. */
    fun restored(entry: DeckEntry, revealed: Boolean): PracticeState {
        val before = deck.take(index).filterNot { it.item == entry.item }
        val after = deck.drop(index).filterNot { it.item == entry.item }
        return copy(deck = before + entry + after, index = before.size, revealed = revealed, dealt = dealt + 1)
    }

    /**
     * This session carried onto a re-read deck: cards no longer in [fresh] are gone, the rest
     * keep the order the session put them in (a skipped card stays at the back), cards newly
     * owed come up next and practice-ahead top-ups go last. The card on screen stays there.
     *
     * A [pin] on some other card is an arriving errand and none at all is a reset; both open
     * [fresh] from scratch.
     */
    fun refreshed(fresh: List<DeckEntry>, pin: CardPin?): PracticeState {
        val onScreen = current?.item?.itemId
        if (onScreen == null || pin?.itemId != onScreen) return deckOpenedAt(fresh, pin).copy(dealt = dealt + 1)

        val freshById = fresh.associateBy { it.item.itemId }
        fun kept(entries: List<DeckEntry>) = entries.mapNotNull { freshById[it.item.itemId] }
        val inSession = deck.mapTo(HashSet()) { it.item.itemId }
        val (topUps, owed) = fresh.filterNot { it.item.itemId in inSession }.partition { it.bucket == DeckBucket.AHEAD }

        val before = kept(deck.take(index))
        val card = freshById[onScreen]
        val merged = before + listOfNotNull(card) + owed + kept(deck.drop(index + 1)) + topUps
        return if (card != null) {
            copy(deck = merged, index = before.size, revealed = pin.revealed)
        } else {
            copy(deck = merged, index = if (before.size < merged.size) before.size else 0, revealed = false, dealt = dealt + 1)
        }
    }
}

/**
 * The card a surface is showing, and whether it is face-up — enough to put it back on screen
 * after the deck behind it is rebuilt. See [deckOpenedAt].
 */
data class CardPin(val itemId: String, val revealed: Boolean)

/** The widget or the reminder graded [gradedId]. Reopening on that card would deal it again. */
fun pinAfterGradeElsewhere(pin: CardPin?, gradedId: String): CardPin? = pin?.takeUnless { it.itemId == gradedId }

/**
 * A deck opened at [pin]'s card rather than at the top.
 *
 * A deck is rebuilt far more often than a card is finished: the home feed reloads, a list
 * changes, the screen is disposed and recomposed on the way back from a character page.
 * Dealing the top card on every rebuild meant that looking up a card's *own* detail page —
 * the obvious thing to do with a card you don't know — made it disappear, and you came back
 * to a different word. Reopening at the pinned card makes the rebuild invisible: the card on
 * screen then only ever changes when the user grades, skips or archives it.
 *
 * If that card has since left the deck (graded, archived, no longer due) there is nothing to
 * preserve, and the deck opens at the top with [fallbackRevealed].
 */
fun deckOpenedAt(
    deck: List<DeckEntry>,
    pin: CardPin?,
    fallbackRevealed: Boolean = false,
): PracticeState {
    val at = if (pin == null) -1 else deck.indexOfFirst { it.item.itemId == pin.itemId }
    return if (at >= 0) PracticeState(deck, index = at, revealed = pin!!.revealed)
    else PracticeState(deck, revealed = fallbackRevealed)
}
