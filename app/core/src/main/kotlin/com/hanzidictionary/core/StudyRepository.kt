package com.hanzidictionary.core

import app.cash.sqldelight.db.SqlDriver
import com.hanzidictionary.core.userdb.UserDatabase
import java.util.TimeZone
import kotlin.random.Random

/** A studiable item: a character ("U+597D") or a pack word ("w" + 12 hex digits, a hash of
 * the CC-CEDICT entry; older user.db rows may still hold positional "w000123" ids until
 * [migrateWordIds] rewrites them). */
data class StudyItem(val itemId: String, val kind: String) {
    val isWord: Boolean get() = kind == KIND_WORD

    companion object {
        const val KIND_CHARACTER = "character"
        const val KIND_WORD = "word"

        fun character(glyphId: String) = StudyItem(glyphId, KIND_CHARACTER)
        fun word(wordId: String) = StudyItem(wordId, KIND_WORD)
    }
}

data class StudyList(val id: Long, val name: String, val createdAt: Long)

/** Counts behind each list card: what's waiting, what's in flight, what's finished. */
data class ListStats(
    val total: Int,
    val archived: Int,
    val due: Int,
    val newItems: Int,
) {
    val learning: Int get() = total - archived
}

/** What a new-word triage swipe means (see [StudyRepository.triage]). */
enum class TriageVerdict {
    /** "I know this, don't add it": archived, never filed. */
    KNOW,

    /** "I don't know this, add it": filed as an ordinary new card. */
    DONT_KNOW,

    /** "Not now": not filed, and not offered again for a while. */
    SKIP,
}

/** Why a card made it into the deck — drives the "12 due · 3 ahead" header. */
enum class DeckBucket { DUE, NEW, AHEAD }

data class DeckEntry(val item: StudyItem, val card: CardState?, val bucket: DeckBucket)

/** What [StudyRepository.archive] replaced, for an Undo. [card] is the schedule it discarded
 * (null if there was none); [wasKnown] means the item was already archived, so undo must
 * leave it archived. */
data class ArchiveUndo(val item: StudyItem, val card: CardState?, val wasKnown: Boolean, val knownAddedAt: Long)

/** What a grade replaced; [before] is null for an item that had never been graded. */
data class GradeUndo(val item: StudyItem, val before: CardState?, val after: CardState, val reviewRowId: Long)

/** Where a practice deck's candidates come from. Real lists and the pooled "everything"
 * resolve entirely inside this repository; the HSK/series/encountered sources need the
 * content pack, so the caller resolves those to candidate ids first. */
sealed class DeckSource {
    /** Every item in every list, pooled. */
    data object Everything : DeckSource()
    data class UserList(val listId: Long, val name: String = "") : DeckSource()
    /** Looked up or found in a photo, never filed into a list (the old implicit deck). */
    data object Encountered : DeckSource()
    data class Hsk(val level: Int) : DeckSource()
    /** One side of a component's family, or both when [side] is null. */
    data class Series(val componentId: String, val side: ComponentRole? = null) : DeckSource()
}

/**
 * Study lists and spaced-repetition scheduling (spec §17, milestone M3.56).
 *
 * Two deliberate modelling choices carry the whole feature:
 *  - **Membership is per-list, memory is not.** [CardState] is keyed by item alone, so an
 *    item in three lists has one schedule — you don't re-learn 好 because it appears in a
 *    second list.
 *  - **Archiving is global.** "I know this" writes `known_item` (via [UserRepository]),
 *    which every deck query filters on, so archiving in one list archives everywhere.
 */
class StudyRepository(
    driver: SqlDriver,
    private val fsrs: Fsrs = Fsrs(),
) {
    private val db = UserDatabase(driver)
    private val q = db.userQueries

    fun lists(): List<StudyList> =
        q.allLists().executeAsList().map { StudyList(it.id, it.name, it.created_at) }

    fun createList(name: String, now: Long = System.currentTimeMillis()): Long =
        // One transaction: last_insert_rowid() is per connection, and a widget or reminder
        // grade landing between the insert and the read would hand back its row instead.
        q.transactionWithResult {
            q.insertList(name, now)
            q.lastListId().executeAsOne()
        }

    fun renameList(listId: Long, name: String) = q.renameList(name, listId)

    fun deleteList(listId: Long) {
        q.transaction {
            q.deleteAllItemsInList(listId)
            q.deleteList(listId)
        }
    }

    fun addToList(listId: Long, item: StudyItem, now: Long = System.currentTimeMillis()) =
        q.addListItem(listId, item.itemId, item.kind, now)

    /** [addToList], saying whether it actually added anything. An "Added — Undo" that follows
     * a no-op add would otherwise remove a membership the user already had. */
    fun addToListIfAbsent(listId: Long, item: StudyItem, now: Long = System.currentTimeMillis()): Boolean =
        q.transactionWithResult {
            val absent = listId !in listIdsContaining(item.itemId)
            if (absent) q.addListItem(listId, item.itemId, item.kind, now)
            absent
        }

    /**
     * Archives [item] and returns what that replaced. Archiving discards the FSRS schedule
     * by design, but an Undo offered seconds later has to put the schedule back: without
     * this a mis-tapped Archive (or a bulk one) returned every card as never-studied.
     */
    fun archive(item: StudyItem, now: Long = System.currentTimeMillis()): ArchiveUndo =
        q.transactionWithResult {
            val addedAt = q.knownAddedAt(item.itemId).executeAsOneOrNull()
            val undo = ArchiveUndo(item, cardState(item.itemId), wasKnown = addedAt != null, knownAddedAt = addedAt ?: 0L)
            if (addedAt == null) q.upsertKnown(item.itemId, item.kind, "known", now)
            q.deleteCardState(item.itemId)
            undo
        }

    /** Every word id user.db holds, in any table. */
    fun storedWordIds(): Set<String> = q.storedWordIds().executeAsList().toSet()

    /**
     * Rewrites stored word ids old → new everywhere user.db keeps one: archive, lists,
     * schedules, review history, lookups and triage skips. One transaction, so a kill halfway
     * leaves the old ids intact to be migrated next time rather than half the tables moved.
     */
    fun renameItemIds(renames: Map<String, String>) {
        if (renames.isEmpty()) return
        q.transaction {
            for ((old, new) in renames) {
                q.renameKnownItem(new, old)
                q.deleteKnown(old)
                q.renameListItem(new, old)
                q.deleteItemFromLists(old)
                q.renameCardState(new, old)
                q.deleteCardState(old)
                q.renameReviewLog(new, old)
                q.renameLookupEvent(new, old)
                q.renamePref("$PREF_TRIAGE_SKIP$new", "$PREF_TRIAGE_SKIP$old")
            }
        }
    }

    /** Puts back exactly what [archive] replaced: the archive row as it was, and the schedule. */
    fun undoArchive(undo: ArchiveUndo) = undoArchives(listOf(undo))

    /** [archive] for many items in one transaction (a bulk edit, an HSK-level import). Only
     * items not already archived come back, so an Undo touches exactly what the tap changed. */
    fun archiveAll(items: Collection<StudyItem>, now: Long = System.currentTimeMillis()): List<ArchiveUndo> =
        q.transactionWithResult { items.map { archive(it, now) }.filterNot { it.wasKnown } }

    fun undoArchives(undos: Collection<ArchiveUndo>) {
        q.transaction {
            for (undo in undos) {
                if (!undo.wasKnown) q.deleteKnown(undo.item.itemId)
                undo.card?.let { persistCard(it) }
            }
        }
    }

    fun removeFromList(listId: Long, itemId: String) = q.removeListItem(listId, itemId)

    fun listIdsContaining(itemId: String): Set<Long> =
        q.listIdsContaining(itemId).executeAsList().toSet()

    fun itemsInList(listId: Long): List<StudyItem> =
        q.itemsInList(listId).executeAsList().map { StudyItem(it.item_id, it.kind) }

    /** When each item was filed into the list, for the "date added" sort. */
    fun addedAtInList(listId: Long): Map<String, Long> =
        q.itemsInList(listId).executeAsList().associate { it.item_id to it.added_at }

    fun allListItems(): List<StudyItem> =
        q.itemsInAllLists().executeAsList().map { StudyItem(it.item_id, it.kind) }

    /** Per-list counts for every list in one pass (the lists screen renders them all). */
    fun statsByList(now: Long = System.currentTimeMillis()): Map<Long, ListStats> {
        val count = listCounter(now)
        return q.allListItems().executeAsList().groupBy({ it.list_id }, { it.item_id }).mapValues { (_, ids) -> count(ids) }
    }

    /** The same counts over all lists together, an item in several of them counted once. */
    fun statsOfEverything(now: Long = System.currentTimeMillis()): ListStats =
        listCounter(now)(allListItems().map { it.itemId })

    private fun listCounter(now: Long): (Collection<String>) -> ListStats {
        val known = q.allKnownIds().executeAsList().toSet()
        val cards = q.allCardStates().executeAsList().associateBy { it.item_id }
        return { ids ->
            val live = ids.filter { it !in known }
            ListStats(
                total = ids.size,
                archived = ids.size - live.size,
                due = live.count { id -> cards[id]?.let { it.due <= now } ?: false },
                newItems = live.count { it !in cards },
            )
        }
    }

    // ---- the active list (swipe target, and what the home-screen widget follows) ----

    /** null means "everything pooled". */
    fun activeListId(): Long? =
        q.getPref(PREF_ACTIVE_LIST).executeAsOneOrNull()
            ?.takeIf { it != ACTIVE_EVERYTHING }
            ?.toLongOrNull()
            // A list deleted elsewhere must not leave the app pointing at a ghost.
            ?.takeIf { id -> q.listById(id).executeAsOneOrNull() != null }

    fun setActiveListId(listId: Long?) =
        q.setPref(PREF_ACTIVE_LIST, listId?.toString() ?: ACTIVE_EVERYTHING)

    /** The list a swipe-right should file into, creating the default one on first use so
     * the gesture always has somewhere to go. */
    fun ensureActiveList(now: Long = System.currentTimeMillis()): StudyList {
        activeListId()?.let { id ->
            q.listById(id).executeAsOneOrNull()?.let { return StudyList(it.id, it.name, it.created_at) }
        }
        val existing = lists().firstOrNull()
        if (existing != null) {
            setActiveListId(existing.id)
            return existing
        }
        val id = createList(DEFAULT_LIST_NAME, now)
        setActiveListId(id)
        return StudyList(id, DEFAULT_LIST_NAME, now)
    }

    fun cardState(itemId: String): CardState? =
        q.cardState(itemId).executeAsOneOrNull()?.toCardState()

    fun cardStates(itemIds: Collection<String>): Map<String, CardState> {
        if (itemIds.isEmpty()) return emptyMap()
        // Chunked: user.db runs on the framework SQLite, which caps bound variables at 999
        // before Android 12, and an HSK deck is bigger than that.
        return itemIds.chunked(500)
            .flatMap { q.cardStatesFor(it).executeAsList() }
            .associate { it.item_id to it.toCardState() }
    }

    fun retrievability(card: CardState, now: Long = System.currentTimeMillis()): Double =
        fsrs.retrievability(card, now)

    /**
     * Records a grading and reschedules the item. [origin] distinguishes app reviews from
     * widget taps in `review_log`, which is the raw material for optimising the FSRS
     * parameters against this user's own history later. [revealMs] is how long the card sat
     * face-down before the reveal, passed only by the practice screen — a widget or
     * notification card may have sat unseen for hours, so those leave it null.
     */
    fun grade(
        item: StudyItem,
        rating: Rating,
        origin: String = ORIGIN_APP,
        now: Long = System.currentTimeMillis(),
        revealMs: Long? = null,
    ): CardState = gradeUndoably(item, rating, origin, now, revealMs).after

    fun gradeUndoably(
        item: StudyItem,
        rating: Rating,
        origin: String = ORIGIN_APP,
        now: Long = System.currentTimeMillis(),
        revealMs: Long? = null,
    ): GradeUndo {
        // Read inside the transaction: two grades of one card racing (a double tap on a
        // widget gutter) must each build on the other, not both on the same "before".
        return q.transactionWithResult {
            val stored = cardState(item.itemId)
            val before = stored ?: CardState(item.itemId, item.kind, due = now)
            val after = fsrs.review(before, rating, now)
            persistCard(after)
            val rowId = persistReview(item.itemId, rating, before, after, origin, now, revealMs)
            GradeUndo(item, before = stored, after = after, reviewRowId = rowId)
        }
    }

    /** False when the item has been graded or archived since, so there is nothing safe to put back. */
    fun undoGrade(undo: GradeUndo): Boolean = q.transactionWithResult {
        if (cardState(undo.item.itemId) != undo.after) return@transactionWithResult false
        q.deleteReviewRow(undo.reviewRowId)
        if (undo.before != null) persistCard(undo.before) else q.deleteCardState(undo.item.itemId)
        true
    }

    /** Past gradings of [itemIds], oldest first, for [masteryOf]. */
    fun reviewHistory(itemIds: Collection<String>): Map<String, List<ReviewEntry>> {
        if (itemIds.isEmpty()) return emptyMap()
        val out = HashMap<String, MutableList<ReviewEntry>>()
        // Chunked: SQLite caps bound variables, and a big list holds hundreds of items.
        for (chunk in itemIds.distinct().chunked(HISTORY_CHUNK)) {
            for (row in q.reviewHistory(chunk).executeAsList()) {
                out.getOrPut(row.item_id) { mutableListOf() } +=
                    ReviewEntry(row.ts, row.rating.toInt(), row.elapsed_days, row.origin)
            }
        }
        return out
    }

    /** [Mastery] for each item that has a schedule; items without one are simply absent. */
    fun masteryFor(itemIds: Collection<String>): Map<String, Mastery> {
        val cards = cardStates(itemIds)
        if (cards.isEmpty()) return emptyMap()
        val history = reviewHistory(cards.keys)
        return cards.mapValues { (id, card) -> masteryOf(card, history[id].orEmpty()) }
    }

    /**
     * Orders candidates into a practice deck. The policy, in priority order:
     *
     *  1. **New** — never graded, shown FIRST and given a reserved place in the deck. A
     *     first exposure is the only way to gain *any* signal on a word (there's no memory
     *     state, so nothing to schedule), so a brand-new card is never crowded out by a
     *     pile of due reviews. Capped per day ([NEW_PER_DAY]) so importing a 600-character
     *     list can't bury you — and that cap is exactly what keeps leading with new cards
     *     from turning into review debt.
     *  2. **Due** — scheduled for now or earlier, *least likely to be recalled first*.
     *  3. **Ahead** — nothing left that's due, so top up with whatever you're closest to
     *     forgetting. This is what keeps the deck (and the widget) from ever being empty.
     *     A final-check candidate is never a top-up: an early look would restart the gap
     *     its check is waiting on, so its next look is the check or its own due date.
     *
     * The moment a new card is graded even once it has a memory state (stability +
     * difficulty) and rejoins the retrievability-sorted Due/Ahead order — "most unknown
     * until it has signal, scheduled by recall after". Steps 2–3 are the principled version
     * of "show unknown cards more often": rather than a fixed 3:1 ratio, cards surface in
     * ascending order of predicted recall, which also means a session you don't finish
     * still covered the most at-risk reviews. Among new cards there's no recall signal to
     * sort by, so *which* enter today is the caller's priority (frequency, list order) and
     * their sequence is [shuffled] so the deck doesn't drill the same order every session.
     */
    fun buildDeck(
        candidates: List<StudyItem>,
        limit: Int = 60,
        now: Long = System.currentTimeMillis(),
    ): List<DeckEntry> {
        if (candidates.isEmpty()) return emptyList()
        val known = q.allKnownIds().executeAsList().toSet()
        val live = candidates.filter { it.itemId !in known }
        if (live.isEmpty()) return emptyList()
        val cards = cardStates(live.map { it.itemId })

        val due = mutableListOf<DeckEntry>()
        val fresh = mutableListOf<DeckEntry>()
        val ahead = mutableListOf<DeckEntry>()
        for (item in live) {
            val card = cards[item.itemId]
            when {
                card == null -> fresh += DeckEntry(item, null, DeckBucket.NEW)
                card.due <= now -> due += DeckEntry(item, card, DeckBucket.DUE)
                else -> ahead += DeckEntry(item, card, DeckBucket.AHEAD)
            }
        }
        val byRecall = compareBy<DeckEntry> { fsrs.retrievability(it.card!!, now) }
            .thenBy { it.card!!.due }
        // A card still on its (re)learning steps leads the due bucket. Retrievability counts
        // whole days, so anything graded today reads 1.0 and would sort after every overdue
        // review — a card missed ten minutes ago came back last, or not at all on the
        // widget's 12-card deck, and its ten-minute step meant nothing.
        due.sortWith(compareBy<DeckEntry> { it.card!!.phase == CardPhase.REVIEW }.then(byRecall))
        ahead.sortWith(byRecall)

        val newCards = fresh.take(newAllowance(now)).shuffled()
        val room = limit - newCards.size - due.size
        val topUp = if (room > 0) withoutFinalCheckCandidates(ahead).take(room) else emptyList()
        return (newCards + due).take(limit) + topUp
    }

    private fun withoutFinalCheckCandidates(ahead: List<DeckEntry>): List<DeckEntry> {
        val stable = ahead.filter { (it.card?.stability ?: 0.0) >= RETIRE_MIN_STABILITY_DAYS }
        if (stable.isEmpty()) return ahead
        val history = reviewHistory(stable.map { it.item.itemId })
        val candidates = stable
            .filter { isFinalCheckCandidate(masteryOf(it.card, history[it.item.itemId].orEmpty())) }
            .mapTo(HashSet()) { it.item.itemId }
        return ahead.filterNot { it.item.itemId in candidates }
    }

    fun deckFor(source: DeckSource, limit: Int = 60, now: Long = System.currentTimeMillis()): List<DeckEntry> =
        when (source) {
            is DeckSource.Everything -> buildDeck(allListItems(), limit, now)
            is DeckSource.UserList -> buildDeck(itemsInList(source.listId), limit, now)
            // Pack-backed sources are resolved by the caller, which owns the pack.
            else -> emptyList()
        }

    /** Cards left in today's new-item budget. */
    fun newAllowance(now: Long = System.currentTimeMillis()): Int {
        val introduced = q.newIntroducedSince(startOfLocalDay(now)).executeAsOne()
        return (NEW_PER_DAY - introduced).coerceAtLeast(0L).toInt()
    }

    fun reviewsToday(now: Long = System.currentTimeMillis()): Long =
        q.reviewCountSince(startOfLocalDay(now)).executeAsOne()

    /**
     * Review rows since local midnight, triage excluded. The daily goal counts
     * gradings; a triage "know" is a claim, so it stays out. [reviewsToday] still
     * counts every row — the Library total includes those claims. Row count, not
     * distinct items: grading the same card twice is two reviews.
     */
    fun goalReviewsToday(now: Long = System.currentTimeMillis()): Long =
        q.reviewItemsSince(startOfLocalDay(now)).executeAsList().size.toLong()

    /** Distinct items reviewed on each local day from [days] midnights ago through [now]. */
    fun activity(
        now: Long = System.currentTimeMillis(),
        days: Int,
        tz: TimeZone = TimeZone.getDefault(),
    ): Map<Long, Int> {
        // 24h steps back from local midnight, not civil midnights: the same clock as
        // the new-card budget, so a review is "today" in both places.
        val since = startOfLocalDay(now, tz) - days * DAY_MS
        val rows = q.reviewItemsSince(since).executeAsList().map { ActivityRow(it.ts, it.item_id) }
        return dailyActivity(rows, tz)
    }

    /** The streak as of [now]. A year-plus of history holds both the current run and
     * the longest one, without reading every review ever logged. */
    fun streakState(
        now: Long = System.currentTimeMillis(),
        tz: TimeZone = TimeZone.getDefault(),
    ): StreakState {
        val s = streak(activity(now, STREAK_LOOKBACK_DAYS, tz).keys, localDay(now, tz))
        // The lookback only sees 400 days, so a best run older than that used to be forgotten
        // and "longest" shrank. Keep the best ever seen.
        val best = q.getPref(PREF_LONGEST_STREAK).executeAsOneOrNull()?.toIntOrNull() ?: 0
        if (s.longest > best) q.setPref(PREF_LONGEST_STREAK, s.longest.toString())
        return s.copy(longest = maxOf(best, s.longest))
    }

    /** When the newest grading happened, whatever surface it came from; null if never. */
    fun lastReviewAt(): Long? = q.lastReviewTs().executeAsOne().MAX

    // ---- new-word triage ----

    /**
     * What the deck looks like to the thin-deck rule ([newWordGap]): upcoming work in the next
     * [DECK_LOOKAHEAD_DAYS] days (due, or never seen — an unseen card is a sitting's worth of
     * work too), the overdue backlog, and how well the last few real reviews went.
     */
    fun deckLoad(now: Long = System.currentTimeMillis()): DeckLoad {
        val known = q.allKnownIds().executeAsList().toSet()
        val itemIds = allListItems().map { it.itemId }.filter { it !in known }.toSet()
        val cards = cardStates(itemIds)
        val horizon = now + DECK_LOOKAHEAD_DAYS * DAY_MS
        var upcoming = 0
        var backlog = 0
        for (id in itemIds) {
            val card = cards[id]
            if (card == null) {
                upcoming++
                continue
            }
            if (card.due <= horizon) upcoming++
            if (card.due <= now) backlog++
        }
        val ratings = q.recentRatings(RECENT_SUCCESS_WINDOW.toLong()).executeAsList().map { it.toInt() }
        return DeckLoad(upcoming, backlog, recentSuccessRate(ratings))
    }

    /** How many new words the thin-deck prompt offers; 0 unless the deck is thin.
     * A manual add does not consult this. */
    fun newWordsWanted(now: Long = System.currentTimeMillis()): Int = newWordGap(deckLoad(now))

    /** Everything the user has already placed somewhere — in a list, archived, or scheduled —
     * and so should never be offered as "new". */
    fun everSeenIds(): Set<String> =
        allListItems().mapTo(HashSet()) { it.itemId } +
            q.allKnownIds().executeAsList() +
            q.allCardItemIds().executeAsList()

    /** Words swiped past recently ("not now"); they drop out of the offer for
     * [TRIAGE_SKIP_TTL_DAYS] so one skipped word can't block every later session. */
    fun recentlySkippedIds(now: Long = System.currentTimeMillis()): Set<String> {
        val cutoff = now - TRIAGE_SKIP_TTL_DAYS * DAY_MS
        return q.triageSkips().executeAsList()
            .filter { (it.value_.toLongOrNull() ?: 0L) >= cutoff }
            .mapTo(HashSet()) { it.key.removePrefix(PREF_TRIAGE_SKIP) }
    }

    /** Notes already played. The id is the part after `milestone:` (`streak:30`). */
    fun shownMilestones(): Set<String> =
        q.milestonePrefs().executeAsList()
            .mapTo(HashSet()) { it.key.removePrefix(PREF_MILESTONE) }

    /** Record [ids] so [shownMilestones] hides them. Includes a note's [Milestone.alsoShown]. */
    fun markMilestonesShown(ids: Set<String>) {
        if (ids.isEmpty()) return
        q.transaction {
            for (id in ids) q.setPref("$PREF_MILESTONE$id", "1")
        }
    }

    /**
     * Applies a swipe on a suggested new word. Nothing here decides whether the user *really*
     * knows it — they say so and the app takes their word:
     *
     *  - [TriageVerdict.KNOW] archives the word without filing it. The claim is tested later
     *    rather than now: an archived item with no grading is spot-checked at
     *    [AUDIT_NO_HISTORY_RETRIEVABILITY], since self-rated knowledge runs high.
     *  - [TriageVerdict.DONT_KNOW] files it as an ordinary never-seen card.
     *  - [TriageVerdict.SKIP] files nothing and hides it for a while.
     *
     * Older histories hold [ORIGIN_TRIAGE] grades from when "know" filed the word with an Easy
     * rating; mastery, streaks and the goal count still exclude them.
     */
    fun triage(
        item: StudyItem,
        verdict: TriageVerdict,
        now: Long = System.currentTimeMillis(),
    ) {
        when (verdict) {
            TriageVerdict.SKIP -> q.setPref("$PREF_TRIAGE_SKIP${item.itemId}", now.toString())
            TriageVerdict.DONT_KNOW -> addToList(ensureActiveList(now).id, item, now)
            TriageVerdict.KNOW -> q.transaction {
                q.upsertKnown(item.itemId, item.kind, "known", now)
                q.deleteCardState(item.itemId)
            }
        }
    }

    // ---- final check ----

    /**
     * How the archive row should read, and whether the study strip should offer a sitting.
     * Waiting candidates are not eligible yet; [FinalCheckStatus.daysToFirstUnlock] is the
     * soonest of them. The archive sample counts only items left untested for
     * [AUDIT_MIN_GAP_DAYS] (or never tested).
     */
    fun finalCheckStatus(
        now: Long = System.currentTimeMillis(),
        tz: TimeZone = TimeZone.getDefault(),
    ): FinalCheckStatus {
        val (gated, audit) = loadFinalCheck(now, tz)
        val days = gated
            .filter { !it.gate.eligible }
            .mapNotNull { it.gate.unlockAt }
            .minOrNull()
            ?.let { daysUntilUnlock(it, now).takeIf { d -> d > 0 } }
        return FinalCheckStatus(
            eligible = gated.count { it.gate.eligible },
            daysToFirstUnlock = days,
            auditable = audit.size,
        )
    }

    /**
     * Up to [FINAL_CHECK_LIMIT] eligible candidates, least likely to be recalled first,
     * then up to [AUDIT_SAMPLE_LIMIT] archived items weighted toward the ones memory
     * says are closest to gone. [random] draws the sample, so a test can replay it.
     */
    fun finalCheckSession(
        now: Long = System.currentTimeMillis(),
        tz: TimeZone = TimeZone.getDefault(),
        random: Random = Random.Default,
    ): List<FinalCheckCard> {
        val (gated, audit) = loadFinalCheck(now, tz)
        val eligible = gated.filter { it.gate.eligible }.map {
            FinalCheckCard(FinalCheckKind.CANDIDATE, it.item, it.mastery, it.retrievability)
        }
        val auditable = audit.map {
            FinalCheckCard(FinalCheckKind.AUDIT, it.item, Mastery.NONE, it.retrievability)
        }
        val built = buildFinalCheckSession(eligible, auditable, random)
        val sampled = built.filter { it.kind == FinalCheckKind.AUDIT }
        if (sampled.isEmpty()) return built
        val history = reviewHistory(sampled.map { it.item.itemId })
        val prospectById = audit.associateBy { it.item.itemId }
        return built.map { card ->
            if (card.kind != FinalCheckKind.AUDIT) card
            else card.copy(
                mastery = auditMastery(
                    card.item,
                    prospectById.getValue(card.item.itemId),
                    history[card.item.itemId].orEmpty(),
                    tz,
                ),
            )
        }
    }

    /**
     * Applies one swipe.
     *
     * A candidate pass grades Good and then archives. Archiving deletes card_state —
     * that stays the archive's rule — so the grade has to land in review_log first,
     * where its post-review stability is the only memory a later spot-check can rebuild.
     * A candidate miss grades Again and stays in study. Skip writes nothing.
     *
     * An archive pass logs Good against the rebuilt memory and does not resurrect
     * card_state. An archive miss un-archives, restores that memory as a review-phase
     * card, grades Again, and files the item into the active list if it is in none —
     * otherwise it would be a schedule no deck deals. [UserRepository.setKnown] can't
     * do this: un-archiving through it deletes the schedule being restored.
     *
     * Returns the undo for an archive or a return-to-study, and null otherwise.
     */
    fun answerFinalCheck(
        item: StudyItem,
        kind: FinalCheckKind,
        swipe: FinalCheckSwipe,
        now: Long = System.currentTimeMillis(),
    ): FinalCheckUndo? {
        if (swipe == FinalCheckSwipe.SKIP) return null
        return when (kind) {
            FinalCheckKind.CANDIDATE -> answerCandidate(item, swipe, now)
            FinalCheckKind.AUDIT -> answerAudit(item, swipe, now)
        }
    }

    fun undoFinalCheck(undo: FinalCheckUndo) {
        q.transaction {
            q.deleteReviewRow(undo.reviewRowId)
            if (undo.card != null) persistCard(undo.card) else q.deleteCardState(undo.item.itemId)
            if (undo.wasKnown) {
                q.upsertKnown(undo.item.itemId, undo.item.kind, "known", undo.knownAddedAt)
            } else {
                q.deleteKnown(undo.item.itemId)
            }
            undo.addedToListId?.let { q.removeListItem(it, undo.item.itemId) }
        }
    }

    private fun answerCandidate(item: StudyItem, swipe: FinalCheckSwipe, now: Long): FinalCheckUndo? {
        val before = cardState(item.itemId) ?: CardState(item.itemId, item.kind, due = now)
        val rating = if (swipe == FinalCheckSwipe.PASS) Rating.GOOD else Rating.AGAIN
        val after = fsrs.review(before, rating, now)
        if (swipe == FinalCheckSwipe.MISS) {
            q.transaction {
                persistCard(after)
                persistReview(item.itemId, rating, before, after, ORIGIN_FINAL, now, null)
            }
            return null
        }
        var rowId = 0L
        q.transaction {
            persistCard(after)
            // Read the rowid before the archive insert, or undo would delete that row
            // instead of this grade.
            rowId = persistReview(item.itemId, rating, before, after, ORIGIN_FINAL, now, null)
            q.upsertKnown(item.itemId, item.kind, "known", now)
            q.deleteCardState(item.itemId)
        }
        return FinalCheckUndo(
            item = item,
            reviewRowId = rowId,
            card = before,
            wasKnown = false,
            knownAddedAt = 0L,
            addedToListId = null,
        )
    }

    private fun answerAudit(item: StudyItem, swipe: FinalCheckSwipe, now: Long): FinalCheckUndo? {
        val base = auditBaseCard(item, now)
        val rating = if (swipe == FinalCheckSwipe.PASS) Rating.GOOD else Rating.AGAIN
        val after = fsrs.review(base, rating, now)
        if (swipe == FinalCheckSwipe.PASS) {
            // review_log only. Resurrecting card_state would put an archived item back
            // into every deck that filters on it.
            q.transaction {
                persistReview(item.itemId, rating, base, after, ORIGIN_AUDIT, now, null)
            }
            return null
        }
        val knownAddedAt = q.knownAddedAt(item.itemId).executeAsOneOrNull()
        var rowId = 0L
        var addedToList: Long? = null
        q.transaction {
            q.deleteKnown(item.itemId)
            persistCard(after)
            rowId = persistReview(item.itemId, rating, base, after, ORIGIN_AUDIT, now, null)
            if (q.listIdsContaining(item.itemId).executeAsList().isEmpty()) {
                val list = ensureActiveList(now)
                q.addListItem(list.id, item.itemId, item.kind, now)
                addedToList = list.id
            }
        }
        return FinalCheckUndo(
            item = item,
            reviewRowId = rowId,
            card = null,
            wasKnown = knownAddedAt != null,
            knownAddedAt = knownAddedAt ?: 0L,
            addedToListId = addedToList,
        )
    }

    /** No review to rebuild from means there is no review-phase memory to restore, so a
     * miss starts the item as a new card. [AUDIT_NO_HISTORY_RETRIEVABILITY] is only a sampling weight. */
    private fun auditBaseCard(item: StudyItem, now: Long): CardState {
        val newest = q.newestReviewFor(item.itemId).executeAsOneOrNull()
        val rows = reviewHistory(listOf(item.itemId))[item.itemId].orEmpty()
        val memory = rebuiltMemory(
            newest?.stability,
            newest?.difficulty,
            newest?.ts,
            reviews = rows.size,
            lapses = rows.count { it.rating == Rating.AGAIN.value },
        )
        return memory?.let { rebuiltCard(item, it) } ?: CardState(item.itemId, item.kind, due = now)
    }

    private fun auditMastery(
        item: StudyItem,
        prospect: AuditProspect,
        rows: List<ReviewEntry>,
        tz: TimeZone,
    ): Mastery {
        val memory = rebuiltMemory(
            prospect.stability,
            prospect.difficulty,
            prospect.reviewedAt,
            reviews = rows.size,
            lapses = rows.count { it.rating == Rating.AGAIN.value },
        )
        return masteryOf(memory?.let { rebuiltCard(item, it) }, rows, tz)
    }

    private fun loadFinalCheck(now: Long, tz: TimeZone): Pair<List<GatedCandidate>, List<AuditProspect>> {
        val knownRows = q.allKnown().executeAsList()
        val knownIds = knownRows.mapTo(HashSet()) { it.item_id }
        val active = allListItems().filter { it.itemId !in knownIds }
        val cards = cardStates(active.map { it.itemId })
        val promising = active.mapNotNull { item ->
            val card = cards[item.itemId] ?: return@mapNotNull null
            val stability = card.stability ?: return@mapNotNull null
            if (stability < RETIRE_MIN_STABILITY_DAYS || card.lastReview == null) return@mapNotNull null
            item to card
        }
        val history = reviewHistory(promising.map { it.first.itemId })
        val gated = promising.mapNotNull { (item, card) ->
            val mastery = masteryOf(card, history[item.itemId].orEmpty(), tz)
            if (!isFinalCheckCandidate(mastery)) return@mapNotNull null
            val last = card.lastReview ?: return@mapNotNull null
            GatedCandidate(
                item = item,
                card = card,
                mastery = mastery,
                retrievability = fsrs.retrievability(card, now),
                gate = candidateGate(mastery.longestGapDays, last, now, tz),
            )
        }

        val newest = newestByItem()
        val audit = knownRows.mapNotNull { row ->
            val item = StudyItem(row.item_id, row.kind)
            val latest = newest[row.item_id]
            if (!auditEligible(latest?.ts, now)) return@mapNotNull null
            val memory = rebuiltMemory(latest?.stability, latest?.difficulty, latest?.ts, 0, 0)
            val recall = if (memory == null) {
                AUDIT_NO_HISTORY_RETRIEVABILITY
            } else {
                fsrs.retrievability(rebuiltCard(item, memory), now)
            }
            AuditProspect(item, recall, latest?.stability, latest?.difficulty, latest?.ts)
        }
        return gated to audit
    }

    private fun newestByItem(): Map<String, NewestReview> {
        val best = HashMap<String, NewestReview>()
        for (row in q.newestReviews().executeAsList()) {
            val current = NewestReview(row.ts, row.stability, row.difficulty, row.review_rowid)
            val prev = best[row.item_id]
            if (prev == null || current.ts > prev.ts || (current.ts == prev.ts && current.rowId > prev.rowId)) {
                best[row.item_id] = current
            }
        }
        return best
    }

    private fun persistCard(card: CardState) {
        q.upsertCardState(
            card.itemId,
            card.kind,
            card.phase.name.lowercase(),
            card.step?.toLong(),
            card.stability,
            card.difficulty,
            card.due,
            card.lastReview,
            card.reviews.toLong(),
            card.lapses.toLong(),
        )
    }

    /** Returns the review_log rowid. The caller has to read it before the next insert. */
    private fun persistReview(
        itemId: String,
        rating: Rating,
        before: CardState,
        after: CardState,
        origin: String,
        now: Long,
        revealMs: Long?,
    ): Long {
        val elapsedDays = before.lastReview?.let { ((now - it) / DAY_MS).toDouble() }
        q.logReview(
            itemId,
            rating.value.toLong(),
            now,
            elapsedDays,
            after.stability,
            after.difficulty,
            origin,
            revealMs,
        )
        return q.lastInsertedRowId().executeAsOne()
    }

    private fun com.hanzidictionary.core.userdb.Card_state.toCardState() = CardState(
        itemId = item_id,
        kind = kind,
        phase = CardPhase.valueOf(state.uppercase()),
        step = step?.toInt(),
        stability = stability,
        difficulty = difficulty,
        due = due,
        lastReview = last_review,
        reviews = reviews.toInt(),
        lapses = lapses.toInt(),
    )

    companion object {
        /** Anki's default is 20/day; 15 suits a dictionary that is not primarily a
         * flashcard app, where new items arrive from lookups all day anyway. */
        const val NEW_PER_DAY = 15L

        /** History read for [streakState]. Long enough for the current run and the longest. */
        private const val STREAK_LOOKBACK_DAYS = 400

        const val DEFAULT_LIST_NAME = "Saved"
        const val ORIGIN_APP = "app"
        const val ORIGIN_WIDGET = "widget"
        const val ORIGIN_NOTIFICATION = "notification"

        /** A self-reported "I already know this" when meeting a suggested new word. It seeds
         * the schedule but is a claim, not a retrieval, so mastery and the recent-accuracy
         * gate both ignore it. */
        const val ORIGIN_TRIAGE = "triage"

        /** A final-check retrieval of a card under consideration for the archive. */
        const val ORIGIN_FINAL = "final"

        /** An archive spot-check. A retrieval, unlike [ORIGIN_TRIAGE]: mastery and the
         * recent-accuracy gate both count it. */
        const val ORIGIN_AUDIT = "audit"
        private const val HISTORY_CHUNK = 500
        private const val PREF_TRIAGE_SKIP = "triage_skip:"
        private const val PREF_MILESTONE = "milestone:"
        private const val PREF_LONGEST_STREAK = "longest_streak"

        /** How long a skipped suggestion stays out of the offer. */
        const val TRIAGE_SKIP_TTL_DAYS = 14L
        private const val PREF_ACTIVE_LIST = "active_list"
        private const val ACTIVE_EVERYTHING = "everything"
    }
}

private data class GatedCandidate(
    val item: StudyItem,
    val card: CardState,
    val mastery: Mastery,
    val retrievability: Double,
    val gate: CandidateGate,
)

private data class AuditProspect(
    val item: StudyItem,
    val retrievability: Double,
    val stability: Double?,
    val difficulty: Double?,
    val reviewedAt: Long?,
)

private data class NewestReview(
    val ts: Long,
    val stability: Double?,
    val difficulty: Double?,
    val rowId: Long,
)

/**
 * Moves user.db onto the installed pack's word ids: every stored id the pack lists as replaced
 * (a positional id, or a word CC-CEDICT has since corrected) is rewritten to its successor.
 * Run once the pack is installed and before anything reads list items. Costs a few small
 * queries when there is nothing to do. Returns how many ids it rewrote.
 */
fun migrateWordIds(hanzi: HanziRepository, study: StudyRepository): Int {
    val renames = hanzi.wordIdAliases(study.storedWordIds())
    study.renameItemIds(renames)
    return renames.size
}
