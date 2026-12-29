package com.hanzidictionary.core

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import com.hanzidictionary.core.db.HanziDatabase

/**
 * Read-only access over a prebuilt pack. The platform supplies a [SqlDriver] pointed at
 * core.db and, optionally, a second [idsDriver] pointed at ids.db (cjkvi-ids
 * decompositions, kept in a separate file so the GPL layer stays separate per spec §15).
 *
 * ids.db is opened as its own driver rather than ATTACHed, deliberately: both Android's
 * SQLiteDatabase and SQLDelight's JDBC driver pool connections, and ATTACH does not
 * reliably propagate across a connection pool — a query can land on a connection that
 * never saw the ATTACH. Two drivers merged in Kotlin sidesteps that entirely, and keeps
 * the two license layers physically separate (they are never combined into one file).
 *
 * FTS5 search and the ids.decomposition lookup go through raw driver queries; everything
 * else uses generated SQLDelight queries.
 */
class HanziRepository(
    private val driver: SqlDriver,
    private val idsDriver: SqlDriver? = null,
) {
    private val db = HanziDatabase(driver)

    fun search(query: String, limit: Int = 50): List<SearchResult> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()

        val ordered = LinkedHashMap<String, SearchResult>()

        // 1. exact character hits rank first (spec §9 "exact char > word > pinyin").
        // A multi-character query (pasted or shared text like 你好吗) lists each
        // distinct character in text order.
        for (ch in extractHanzi(q)) {
            db.hanziQueries.glyphByChar(ch).executeAsList().forEach { g ->
                ordered.putIfAbsent(g.id, g.toSearchResult())
            }
        }

        // 2. FTS, one clause at a time in the spec's order (char, then pinyin, then English),
        // each ranked by frequency over its whole match set.
        // The FTS index is a search enhancement, not load-bearing: if the query engine
        // rejects it (e.g. a SQLite build without the fts5 module, or a malformed match)
        // degrade to the exact matches from step 1 rather than crashing the caller.
        fun addFtsGlyphs(match: String): Boolean = try {
            val ftsGlyphIds = ftsQuery(match, limit * 2)
            val fresh = ftsGlyphIds.filterNot { it in ordered }
            val glyphs = db.hanziQueries.glyphsByIds(fresh).executeAsList().associateBy { it.id }
            val primary = primaryPinyin(glyphs.keys)
            for (id in fresh) glyphs[id]?.let { g -> ordered.putIfAbsent(g.id, g.toSearchResult(primary[id])) }
            ftsGlyphIds.isNotEmpty()
        } catch (e: Exception) {
            // Swallow: no FTS results, exact hits (if any) still returned below.
            false
        }
        for (clause in ftsClauses(q)) addFtsGlyphs(clause)

        // 3. Fuzzy fallback (spec §9 "… > English FTS > fuzzy"): a single pinyin-ish
        // token with zero hits retries typo/fuzzy-pinyin variants, first match wins.
        if (ordered.isEmpty()) {
            singlePinyinToken(q)?.let { token ->
                for (variant in fuzzyPinyinVariants(token)) {
                    if (addFtsGlyphs("pinyin:$variant*")) break
                }
            }
        }

        // Fold traditional forms into their simplified counterpart's row (輕 into 轻):
        // when both scripts match, two rows with identical glosses just pad the list.
        if (ordered.size > 1) {
            val edges = db.hanziQueries.simplificationEdgesAmong(ordered.keys.toList()).executeAsList()
            for (e in edges) {
                val trad = ordered[e.from_glyph] ?: continue
                val simp = ordered[e.to_glyph] ?: continue
                ordered[e.to_glyph] = simp.copy(tradChar = trad.char)
                ordered.remove(e.from_glyph)
            }
        }

        return ordered.values.take(limit).toList()
    }

    /** The query's single latin token when it plausibly IS pinyin, else null. */
    private fun singlePinyinToken(q: String): String? {
        if (q.any { isCjkChar(it) }) return null
        val tokens = q.lowercase().split(" ").map { sanitizeFts(it) }.filter { it.isNotEmpty() }
        return tokens.singleOrNull()?.takeIf { t -> t.all { it in 'a'..'z' } }
    }

    /** The FTS clauses for [q], best kind of match first (spec §9: exact char > pinyin >
     * English). Run separately so a pinyin query is never outranked by a character that
     * merely has the letters in its English gloss ("he" must lead with 和, not "heart"). */
    private fun ftsClauses(q: String): List<String> {
        val hasCjk = q.any { isCjkChar(it) }
        val latinTokens = q.lowercase().split(" ")
            .map { sanitizeFts(it) }
            .filter { t -> t.isNotEmpty() && t.any { it in 'a'..'z' } }

        val clauses = mutableListOf<String>()
        if (hasCjk) clauses += "char:${sanitizeFts(q)}"
        // A character has one pinyin syllable, so the pinyin clause only makes sense
        // for a single token; English glosses are multi-word, so the definition clause
        // ANDs all tokens.
        // 'v' is not valid pinyin — learners type it for ü ("lv" → 律), and the FTS
        // tokenizer (remove_diacritics 2) folds ü, toned or not, to plain u.
        if (latinTokens.size == 1) clauses += "pinyin:${latinTokens[0].replace('v', 'u')}*"
        if (latinTokens.isNotEmpty()) clauses += latinTokens.joinToString(" AND ") { "definition:$it*" }
        return clauses
    }

    private fun ftsQuery(match: String, limit: Int): Collection<String> {
        val ids = LinkedHashSet<String>()
        driver.executeQuery(
            identifier = null,
            // Ranked in SQL over the whole match set: a LIMIT taken first keeps whatever
            // comes first by rowid, which is code-point order, and drops common characters
            // from any big match ("yi", "shi").
            sql = """
                SELECT glyph_fts.glyph_id FROM glyph_fts JOIN glyph ON glyph.id = glyph_fts.glyph_id
                WHERE glyph_fts MATCH ?
                ORDER BY (glyph.freq_rank IS NULL), glyph.freq_rank, glyph.id
                LIMIT ?
            """.trimIndent(),
            mapper = { cursor: SqlCursor ->
                while (cursor.next().value) {
                    cursor.getString(0)?.let { ids.add(it) }
                }
                QueryResult.Value(Unit)
            },
            parameters = 2,
        ) {
            bindString(0, match)
            bindLong(1, limit.toLong())
        }.value
        return ids
    }

    fun characterPage(glyphId: String): CharacterPage? {
        val g = db.hanziQueries.glyphById(glyphId).executeAsOneOrNull() ?: return null

        val readings = db.hanziQueries.readingsForGlyph(glyphId).executeAsList()
            .map { ReadingView(it.system, it.value_, it.freq) }
            .sortedWith(compareBy({ systemOrder(it.system) }, { it.freq?.let { f -> -f } ?: 0L }))

        val breakdown = db.hanziQueries.componentUseForGlyph(glyphId).executeAsList().map { cu ->
            val isPseudo = cu.component_id.startsWith("ids:")
            // The component's own gloss and reading are what it contributes to the
            // character (meaning for a semantic part, sound for a phonetic one) — worth
            // two point lookups for the 2-3 components a breakdown has.
            val compGlyph = if (isPseudo) null else
                db.hanziQueries.glyphByChar(cu.component_id).executeAsList().firstOrNull()
            val compPinyin = compGlyph?.let { g ->
                db.hanziQueries.readingsForGlyph(g.id).executeAsList()
                    .filter { it.system == "pinyin" }
                    .maxByOrNull { it.freq ?: 0L }?.value_
            }
            ComponentBreakdown(
                componentId = cu.component_id,
                displayChar = if (isPseudo) null else cu.component_id,
                position = cu.position.toInt(),
                function = cu.function,
                matchClass = cu.match_class,
                confidence = cu.confidence,
                navigable = !isPseudo,
                glyphId = compGlyph?.id,
                resolution = cu.resolution,
                // CC-CEDICT first: Unihan's gloss for a component is classical, so a sound
                // part like 工 reads better as "work" than "labor, work".
                definition = compGlyph?.let { firstSenses(it.cedict_defs) ?: it.definition },
                roleGloss = if (isMeaningBearing(cu.function))
                    db.hanziQueries.componentGlossFor(cu.component_id).executeAsOneOrNull()
                else null,
                pinyin = compPinyin,
            )
        }

        val claims = db.hanziQueries.claimsForSubject(glyphId).executeAsList()
            .map { ClaimView(it.predicate, it.value_, it.source_id, it.confidence) }

        val variants = buildVariants(glyphId)
        val confusables = buildConfusables(glyphId)

        // Coverage tier (spec §6, shown honestly): T1 characters carry Middle + Old
        // Chinese readings, so their drift analysis spans all strata; T2 is
        // modern-computed only.
        val tier = if (readings.any { it.system == "mc_baxter" } &&
            readings.any { it.system == "oc_zz" || it.system == "oc_bs" }
        ) 1 else 2

        return CharacterPage(
            glyphId = g.id,
            char = g.char,
            scripts = g.scripts,
            tier = tier,
            definition = g.definition,
            modernSenses = parseSenses(g.cedict_defs),
            strokeCount = g.stroke_count,
            freqRank = g.freq_rank,
            hsk = g.hsk,
            readings = readings,
            ids = resolvedIds(glyphId),
            breakdown = breakdown,
            words = wordsForGlyph(glyphId),
            claims = claims,
            variants = variants,
            confusables = confusables,
        )
    }

    /** Words containing the character, learner-relevant first (HSK level, then length).
     * defs is a JSON array of CC-CEDICT senses; the first two make a compact gloss. */
    fun wordsForGlyph(glyphId: String, limit: Long = 6): List<WordView> =
        db.hanziQueries.wordsForGlyph(glyphId, limit).executeAsList().map { w ->
            WordView(w.id, w.simp, w.trad, w.pinyin, firstSenses(w.defs), w.hsk)
        }

    /** Example sentences keyed by simplified form — a word, or a single character standing
     * as its own form. Only quality-passing rows (`shown = 1`) are ever returned. */
    fun sentencesFor(simp: String, limit: Long = Long.MAX_VALUE): List<SentenceExample> =
        db.hanziQueries.sentencesForWord(simp, limit).executeAsList()
            .map { SentenceExample(it.zh, it.en) }

    fun cardSentences(simp: String): List<SentenceExample> = sentencesFor(simp, CARD_SENTENCE_LIMIT)

    private fun firstSenses(defsJson: String?, count: Int = 2): String? =
        parseSenses(defsJson).take(count).joinToString("; ").ifEmpty { null }

    /** All senses out of the stored JSON array-of-strings. Minimal hand parser; kept
     * dependency-free so core stays KMP-portable (no org.json on the JVM test path). */
    private fun parseSenses(defsJson: String?): List<String> {
        if (defsJson == null) return emptyList()
        val senses = mutableListOf<String>()
        var i = defsJson.indexOf('"')
        while (i >= 0) {
            val sb = StringBuilder()
            var j = i + 1
            while (j < defsJson.length && defsJson[j] != '"') {
                if (defsJson[j] == '\\' && j + 1 < defsJson.length) {
                    j++
                    sb.append(
                        when (defsJson[j]) {
                            'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; 'b' -> '\b'; 'f' -> '\u000C'
                            'u' -> {
                                // A truncated escape is kept as text rather than throwing.
                                val code = defsJson.substring(j + 1, minOf(j + 5, defsJson.length)).toIntOrNull(16)
                                if (code != null && j + 4 < defsJson.length) {
                                    j += 4
                                    code.toChar()
                                } else {
                                    'u'
                                }
                            }
                            else -> defsJson[j]
                        },
                    )
                } else {
                    sb.append(defsJson[j])
                }
                j++
            }
            senses.add(sb.toString())
            i = defsJson.indexOf('"', j + 1)
        }
        return senses
    }

    /** Words matching [query] — CJK matches simp/trad by prefix, latin matches pinyin
     * syllables or definition words (all tokens ANDed within a field). Run-together
     * pinyin ("qingchu") is segmented against the pack's own syllable inventory.
     *
     * Field priority: pinyin-field matches rank above defs-field matches — a pinyin
     * query must not surface words only because their English gloss mentions
     * "Qinghai". Within each field the ranking is learner-first IN SQL over the full
     * match set (a LIMIT before ranking buried every common word): HSK level, then
     * proper nouns last (CC-CEDICT capitalizes their pinyin), then word length. */
    fun searchWords(query: String, limit: Int = 20): List<WordHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val hasCjk = q.any { isCjkChar(it) }
        // An apostrophe separates syllables just as a space does: xi'an is xī ān, not xiān.
        val latinTokens = q.lowercase().split(' ', '\'', '’')
            .map { sanitizeFts(it) }
            .filter { t -> t.isNotEmpty() && t.any { it in 'a'..'z' } }

        val ids = LinkedHashSet<String>()
        fun collect(match: String, demoteProperNouns: Boolean = false) {
            if (ids.size >= limit) return
            try {
                ids += rankedWordIds(match, limit.toLong(), demoteProperNouns)
            } catch (e: Exception) {
                // FTS unavailable or malformed match: skip this clause, keep the rest.
            }
        }

        if (hasCjk) {
            val cjk = sanitizeFts(q)
            collect("(simp:$cjk* OR trad:$cjk*)")
            // Greedy fallback for pasted/shared phrases: 你好吗 isn't an entry, but its
            // longest matching prefix 你好 is — shorten until something matches.
            var prefix = q.filter { isCjkChar(it) }
            while (ids.isEmpty() && prefix.length > 1) {
                prefix = prefix.dropLast(1)
                collect("(simp:$prefix* OR trad:$prefix*)")
            }
        }
        if (latinTokens.isNotEmpty()) {
            // 'v' stands in for ü ("lv", "nv") and never appears in real pinyin; fold it first
            // so "lvyou" segments like "luyou".
            val typed = latinTokens.map { it.replace('v', 'u') }
            val syllables =
                if (typed.size == 1) segmentPinyin(typed[0], pinyinSyllables) ?: typed
                else typed
            // The syllables in the order typed come first ("yisheng" is 医生, not 生意 or 应声);
            // the any-order, every-syllable-a-prefix form then fills in behind it.
            if (syllables.size > 1) collect("pinyin:\"" + syllables.joinToString(" ") + "\"*")
            collect("(" + syllables.joinToString(" AND ") { "pinyin:$it*" } + ")")
            // English-gloss matches demote proper nouns: "qing" must not surface
            // Qinghai counties. Sound matches don't — 中国 is capitalized AND common.
            collect("(" + latinTokens.joinToString(" AND ") { "defs:$it*" } + ")", demoteProperNouns = true)
            // Fuzzy fallback, same variant order as character search.
            if (ids.isEmpty()) {
                latinTokens.singleOrNull()?.let { token ->
                    for (variant in fuzzyPinyinVariants(token)) {
                        collect("pinyin:$variant*")
                        if (ids.isNotEmpty()) break
                    }
                }
            }
        }
        if (ids.isEmpty()) return emptyList()

        val rows = db.hanziQueries.wordsByIds(ids.toList()).executeAsList().associateBy { it.id }
        return ids.mapNotNull { rows[it] }
            .take(limit)
            .map { WordHit(it.id, it.simp, it.trad, it.pinyin, firstSenses(it.defs), it.hsk) }
    }

    /** Word ids for one FTS clause, ranked over the FULL match set in SQL:
     * corpus frequency first (OpenSubtitles, the user's "sorted by popularity"),
     * HSK as tiebreak and as fallback for the ~40% of words the corpus never saw. */
    private fun rankedWordIds(match: String, limit: Long, demoteProperNouns: Boolean = false): List<String> {
        val properNounTerm =
            if (demoteProperNouns) "(word.pinyin IS NULL), (word.pinyin GLOB '*[A-Z]*')," else ""
        val out = mutableListOf<String>()
        driver.executeQuery(
            identifier = null,
            sql = """
                SELECT word.id FROM word_fts JOIN word ON word.id = word_fts.word_id
                WHERE word_fts MATCH ?
                ORDER BY $properNounTerm
                         (word.freq_rank IS NULL), word.freq_rank,
                         (word.hsk IS NULL), word.hsk,
                         LENGTH(word.simp), word.pinyin
                LIMIT ?
            """.trimIndent(),
            mapper = { cursor: SqlCursor ->
                while (cursor.next().value) {
                    cursor.getString(0)?.let { out.add(it) }
                }
                QueryResult.Value(Unit)
            },
            parameters = 2,
        ) {
            bindString(0, match)
            bindLong(1, limit)
        }.value
        return out
    }

    /** Bare pinyin syllable inventory derived from the pack's own readings — the
     * segmentation dictionary for run-together pinyin queries. */
    private val pinyinSyllables: Set<String> by lazy {
        val out = mutableSetOf<String>()
        driver.executeQuery(
            identifier = null,
            sql = "SELECT DISTINCT value FROM reading WHERE system = 'pinyin'",
            mapper = { cursor: SqlCursor ->
                while (cursor.next().value) {
                    cursor.getString(0)?.let { out.add(stripTones(it)) }
                }
                QueryResult.Value(Unit)
            },
            parameters = 0,
        ) { }.value
        out.filter { s -> s.isNotEmpty() && s.all { it in 'a'..'z' } }.toSet()
    }

    fun wordPage(wordId: String): WordPage? {
        val w = db.hanziQueries.wordById(wordId).executeAsOneOrNull() ?: return null
        // Constituent characters of both forms, first-seen order, deduped (说话/說話
        // shares 话/話 positions but the strip should show each distinct char once).
        // extractHanzi is code-point-correct for supplementary-plane characters.
        val charViews = extractHanzi(w.simp + w.trad).mapNotNull { ch ->
            db.hanziQueries.glyphByChar(ch).executeAsList().firstOrNull()
                ?.let { WordCharView(it.id, it.char, it.definition) }
        }
        val sentences = sentencesFor(w.simp)
        val lookAlikes = lookAlikesForGlyphs(charViews.map { it.glyphId })
        return WordPage(
            w.id, w.simp, w.trad, w.pinyin, parseSenses(w.defs), w.hsk, w.freq_rank,
            charViews, sentences, lookAlikes,
        )
    }

    /**
     * Characters that genuinely *look* like [glyphId] — the pack's `confusable` table, in the
     * order the drawer shows them.
     *
     * Two kinds of evidence, strongest first (the pipeline's `lookalike.py` explains both):
     *   1. **shape neighbours** — 己/已/巴, 未/木/末: same size, a stroke apart. Nothing to
     *      name as "the shared part", so their [LookAlike.sharedComponent] is null.
     *   2. **shared-component pairs** — 斯/期 (其), 斯/听 (斤), 请/清/晴 (青): several strokes
     *      apart but most of their ink is the same. Grouped by that component, biggest
     *      component first, because the more of the character it accounts for the harder the
     *      pair is to tell apart at a glance.
     *
     * Within each group, common characters lead: those are the ones you'll actually mix up.
     *
     * Still narrower than [lookAlikesForGlyphs], which also serves phonetic-series siblings —
     * a claim about how characters *sound*, which is a different question from this one.
     */
    fun visualLookAlikes(glyphId: String, limit: Int = CHAR_LOOKALIKE_LIMIT): List<LookAlike> {
        // Shared component -> the characters it pairs with; null key = the shape neighbours.
        val byComponent = LinkedHashMap<String?, MutableList<String>>()
        for (row in db.hanziQueries.confusablesFor(glyphId).executeAsList()) {
            val other = if (row.glyph_a == glyphId) row.glyph_b else row.glyph_a
            val component = row.diff.takeIf { row.kind == "component" }
            byComponent.getOrPut(component) { mutableListOf() }.add(other)
        }
        // A component's own stroke count is how much of the character it accounts for; the
        // shape group (null) leads regardless, so it sorts as if it were the whole character.
        val weight = byComponent.keys.associateWith { component ->
            if (component == null) Int.MAX_VALUE
            else db.hanziQueries.glyphByChar(component).executeAsList()
                .firstOrNull()?.stroke_count?.toInt() ?: 0
        }

        val seen = mutableSetOf<String>()
        val out = mutableListOf<LookAlike>()
        for ((component, ids) in byComponent.entries.sortedByDescending { weight[it.key] }) {
            for (id in sortByFrequency(ids.distinct())) {
                if (out.size >= limit) return out
                if (!seen.add(id)) continue
                db.hanziQueries.glyphWithPinyin(id).executeAsOneOrNull()?.let {
                    out.add(LookAlike(it.id, it.char, it.pinyin.ifEmpty { null }, it.definition?.let(::firstSense), component))
                }
            }
        }
        return out
    }

    /**
     * Characters a learner might confuse with a word's [glyphIds]: visually-confusable pairs
     * first — the highest-signal ones — then phonetic-series siblings (share a phonetic
     * component: 请/清/晴/情 all carry 青), common ones first. Deduped by glyph, the word's own
     * characters excluded, each carrying pinyin + a short gloss.
     *
     * The word page keeps both kinds on purpose: with several characters in play, "these are
     * the traps around this word" is the useful question, and a sound-alike is a trap too.
     */
    fun lookAlikesForGlyphs(
        glyphIds: List<String>,
        maxRank: Long = LOOKALIKE_MAX_RANK,
        limit: Int = LOOKALIKE_LIMIT,
    ): List<LookAlike> {
        if (glyphIds.isEmpty()) return emptyList()
        val self = glyphIds.toSet()
        val out = LinkedHashMap<String, LookAlike>()

        fun enrich(glyphId: String): LookAlike? {
            if (glyphId in self || glyphId in out) return null
            val g = db.hanziQueries.glyphWithPinyin(glyphId).executeAsOneOrNull() ?: return null
            return LookAlike(g.id, g.char, g.pinyin.ifEmpty { null }, g.definition?.let(::firstSense))
        }

        // Visual confusables of each character first (rare, so high-signal).
        for (gid in glyphIds) {
            for (row in db.hanziQueries.confusablesFor(gid).executeAsList()) {
                val other = if (row.glyph_a == gid) row.glyph_b else row.glyph_a
                val component = row.diff.takeIf { row.kind == "component" }
                enrich(other)?.let { out[it.glyphId] = it.copy(sharedComponent = component) }
            }
        }
        // Then phonetic-series siblings, common ones first, until we hit the cap. Over-fetch
        // so self-exclusion and dedupe against the confusables above still leave enough to fill.
        val pool = (limit * LOOKALIKE_POOL_FACTOR).toLong()
        for (row in db.hanziQueries.seriesSiblings(glyphIds, maxRank, pool).executeAsList()) {
            if (out.size >= limit) break
            if (row.id in self || row.id in out) continue
            out[row.id] = LookAlike(row.id, row.char, row.pinyin.ifEmpty { null }, row.definition?.let(::firstSense))
        }
        return out.values.take(limit)
    }

    private companion object {
        const val HSK_PAGE = 200

        /** Each word is bound twice, and older Androids stop at 999 values. */
        const val LESSON_QUERY_WORDS = 400
        /** Ceiling for the practice card only: the detail page shows every sentence the pack
         * keeps, so the card must never hold more than the page it hands off to. */
        const val CARD_SENTENCE_LIMIT = 12L

        /** The character page's own drawer, which you opened to compare things, so it can
         * afford more rows than a word page's aside — 请 alone has a dozen 青-sharers. */
        const val CHAR_LOOKALIKE_LIMIT = 20

        /** Word-page look-alikes: how many to show, the frequency ceiling for series
         * siblings (keep them to characters a learner actually meets), and how far to
         * over-fetch the candidate pool before deduping down to the cap. */
        const val LOOKALIKE_LIMIT = 12
        const val LOOKALIKE_MAX_RANK = 4000L
        const val LOOKALIKE_POOL_FACTOR = 4
    }

    private fun buildConfusables(glyphId: String): List<ConfusableView> =
        db.hanziQueries.confusablesFor(glyphId).executeAsList().map { row ->
            val otherId = if (row.glyph_a == glyphId) row.glyph_b else row.glyph_a
            ConfusableView(otherId, charOfGlyphId(otherId), row.kind)
        }

    fun characterPageByChar(char: String): CharacterPage? {
        val g = db.hanziQueries.glyphByChar(char).executeAsList().firstOrNull() ?: return null
        return characterPage(g.id)
    }

    private fun buildVariants(glyphId: String): List<VariantView> {
        val edges = (db.hanziQueries.variantsFrom(glyphId).executeAsList() +
            db.hanziQueries.variantsTo(glyphId).executeAsList()).distinct()
        return edges.map { e ->
            VariantView(
                fromGlyph = e.from_glyph,
                toGlyph = e.to_glyph,
                fromChar = charOfGlyphId(e.from_glyph),
                toChar = charOfGlyphId(e.to_glyph),
                mappingType = e.mapping_type,
            )
        }
    }

    /** Prefer the cjkvi-ids decomposition (ids.db) matching pipeline merge priority;
     * fall back to the makemeahanzi rows carried in core.db. */
    private fun resolvedIds(glyphId: String): String? {
        idsDriver?.let { d ->
            rawSingleString(d, "SELECT ids FROM decomposition WHERE glyph_id = ? LIMIT 1", glyphId)
                ?.let { return it }
        }
        return db.hanziQueries.decompositionsForGlyph(glyphId).executeAsList().firstOrNull()?.ids
    }

    /** [knownIds] reorders each series known-first (spec §1, §9): characters the user
     * already knows float to the front, then by frequency. */
    fun componentPage(componentId: String, knownIds: Set<String> = emptySet()): ComponentPage {
        val members = db.hanziQueries.charactersUsingComponent(componentId).executeAsList()

        // known first (false sorts before true), then known freq rank, nulls last
        val order = compareBy<SeriesMember>(
            { it.glyphId !in knownIds },
            { it.freqRank == null },
            { it.freqRank ?: Long.MAX_VALUE },
        )

        val phonetic = members.filter { it.function == "phonetic" || it.function == "both" }
            .map { SeriesMember(it.glyphId, it.char, it.function, it.matchClass, it.freqRank) }
            .sortedWith(order)
        val semantic = members.filter { it.function == "semantic" || it.function == "both" }
            .map { SeriesMember(it.glyphId, it.char, it.function, it.matchClass, it.freqRank) }
            .sortedWith(order)

        val series = db.hanziQueries.phoneticSeriesFor(componentId).executeAsOneOrNull()

        val isPseudo = componentId.startsWith("ids:")
        // A component that is itself a pack glyph (青, 尾, …) gets a link to its own
        // character page plus its gloss; radicals-only forms (氵) usually aren't glyphs.
        val ownGlyph = if (isPseudo) null else db.hanziQueries.glyphByChar(componentId).executeAsList().firstOrNull()
        val ownReadings = ownGlyph?.let { g ->
            db.hanziQueries.readingsForGlyph(g.id).executeAsList()
                .map { ReadingView(it.system, it.value_, it.freq) }
                .sortedWith(compareBy({ systemOrder(it.system) }, { it.freq?.let { f -> -f } ?: 0L }))
        } ?: emptyList()

        return ComponentPage(
            componentId = componentId,
            char = if (isPseudo) null else componentId,
            glyphId = ownGlyph?.id,
            definition = ownGlyph?.definition,
            ownReadings = ownReadings,
            memberCount = series?.member_count?.toInt() ?: members.size,
            reliability = series?.reliability,
            bestStratum = series?.best_stratum,
            phoneticMembers = phonetic,
            semanticMembers = semantic,
        )
    }

    /** Of [ids], the subset that exist as glyphs in the pack — used to drop dead links
     * (e.g. an OCR'd character outside the T1/T2 coverage) before showing them. */
    /**
     * The family page for [componentId]: the HSK characters built on it, grouped by the
     * sounds it stands for and by the things it means (see ComponentFamily.kt for the rules).
     * [originGlyphId] is the character the reader tapped through from; it is kept in the pool
     * even when it has no HSK level.
     *
     * The sound side reads [componentId] alone — a sound part is one specific character — while
     * the meaning side pools every shape of the radical, so 水 and 氵 are one family.
     */
    fun componentFamily(componentId: String, originGlyphId: String? = null): ComponentFamily {
        val forms = componentForms(componentId)
        val rows = db.hanziQueries.familyMembers(forms, originGlyphId ?: "").executeAsList()

        val words = rows.map { it.anchorWordId }.filter { it.isNotEmpty() }.distinct().chunked(500)
            .flatMap { db.hanziQueries.wordsByIds(it).executeAsList() }
            .associateBy { it.id }
        // A character can carry the same part twice (林 = 木 + 木): one row per character.
        val soundRows = rows.filter { it.componentId == componentId && isSoundBearing(it.function) }
            .distinctBy { it.glyphId }
        val meaningRows = rows.filter { isMeaningBearing(it.function) }.distinctBy { it.glyphId }

        val readings = soundRows.map { it.glyphId }.chunked(500)
            .flatMap { db.hanziQueries.pinyinReadingsFor(it).executeAsList() }
            .sortedWith(compareBy({ it.freq == null }, { -(it.freq ?: 0L) }))
            .groupBy({ it.glyph_id }, { it.value_ })

        fun member(r: com.hanzidictionary.core.db.FamilyMembers, hint: String? = null) = FamilyMember(
            glyphId = r.glyphId,
            char = r.char,
            pinyin = r.pinyin.ifEmpty { null },
            // CC-CEDICT first, as everywhere else: Unihan's gloss is the classical one.
            gloss = firstSenses(r.cedictDefs, 1) ?: r.definition?.let { firstSense(displayGloss(it)) },
            word = words[r.anchorWordId]?.let { w -> FamilyWord(w.id, w.simp, w.pinyin, firstSenses(w.defs, 1)) },
            wordRank = r.wordRank.takeIf { it > 0 },
            hint = hint,
            readings = readings[r.glyphId].orEmpty(),
        )

        val hints = meaningRows.map { it.glyphId }.chunked(500)
            .flatMap { db.hanziQueries.roleHintsFor(it).executeAsList() }
            .mapNotNull { claim ->
                // {"component": …, "hint": …} flattens to [key, value, key, value].
                val fields = parseSenses(claim.value_).chunked(2).filter { it.size == 2 }.associate { it[0] to it[1] }
                val hint = fields["hint"]
                if (hint != null && fields["component"] in forms) claim.subject_id to hint else null
            }.toMap()

        val ownGlyph = if (componentId.startsWith("ids:")) null
        else db.hanziQueries.glyphByChar(componentId).executeAsList().firstOrNull()
        val ownReadings = ownGlyph?.let { g ->
            db.hanziQueries.readingsForGlyph(g.id).executeAsList().filter { it.system == "pinyin" }.map { it.value_ }
        }.orEmpty()

        return ComponentFamily(
            forms = forms,
            roleGloss = forms.firstNotNullOfOrNull { db.hanziQueries.componentGlossFor(it).executeAsOneOrNull() },
            sound = soundSeries(ownReadings, soundRows.map { member(it) }),
            meaning = meaningFamily(meaningRows.map { member(it, hints[it.glyphId]) }),
        )
    }

    /** Successors of the word ids in [oldIds] this pack has replaced; ids still in use are not
     * in the map. Empty for a pack without the table: that pack still uses the positional ids. */
    fun wordIdAliases(oldIds: Collection<String>): Map<String, String> = try {
        oldIds.chunked(500).flatMap { db.hanziQueries.wordIdAliases(it).executeAsList() }
            .associate { it.old_id to it.new_id }
    } catch (e: Exception) {
        emptyMap()  // no word_id_alias table in this pack
    }

    fun existingGlyphIds(ids: Collection<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        return db.hanziQueries.glyphsByIds(ids.toList()).executeAsList().map { it.id }.toSet()
    }

    /** [ids] reordered most-common-first (freq_rank asc, unranked last) — study decks
     * should serve frequent characters before rare ones. Chunked to stay under SQLite's
     * bound-parameter limit (an HSK band can exceed it). */
    fun sortByFrequency(ids: Collection<String>): List<String> {
        if (ids.isEmpty()) return emptyList()
        val rank = mutableMapOf<String, Long>()
        for (chunk in ids.chunked(500)) {
            db.hanziQueries.glyphsByIds(chunk).executeAsList().forEach { g ->
                rank[g.id] = g.freq_rank ?: Long.MAX_VALUE
            }
        }
        return ids.filter { it in rank }.sortedBy { rank[it] }
    }

    /**
     * The next HSK words to offer for new-word triage: [limit] words not in [exclude], easiest
     * HSK level first and most common first within a level. The study state lives in the other
     * database (the two are never ATTACHed), so the caller passes what it has already seen and
     * this filters in Kotlin, paging so a mostly-seen catalogue doesn't load all of it.
     */
    fun hskWordCandidates(exclude: Set<String>, limit: Int): List<StudyItem> {
        val out = mutableListOf<StudyItem>()
        var offset = 0L
        while (out.size < limit) {
            val page = db.hanziQueries.hskWordsPage(HSK_PAGE.toLong(), offset).executeAsList()
            if (page.isEmpty()) break
            for (id in page) {
                if (id !in exclude) out += StudyItem.word(id)
                if (out.size >= limit) break
            }
            offset += page.size
        }
        return out
    }

    /**
     * Characters from [ids] to offer ahead of [hskWordCandidates]. The ones present in the
     * pack and not in [exclude], easiest HSK level first and most common first within a
     * level, then id. A character with no HSK level still qualifies — a photo find is not
     * an HSK catalogue — and sorts last. Study state lives in the other database (the two
     * are never ATTACHed), so the caller passes what it has already seen and this filters
     * in Kotlin. Chunked like [sortByFrequency]: the id list can exceed SQLite's
     * bound-parameter limit, and a glyph that lands in two chunks is still one candidate.
     */
    fun glyphCandidates(ids: List<String>, exclude: Set<String>, limit: Int): List<StudyItem> {
        if (ids.isEmpty() || limit <= 0) return emptyList()
        val rows = buildList {
            for (chunk in ids.distinct().chunked(500)) {
                addAll(db.hanziQueries.glyphsByIds(chunk).executeAsList())
            }
        }
        return rows
            .filter { it.id !in exclude }
            .sortedWith(
                compareBy(
                    { it.hsk == null },
                    { it.hsk },
                    { it.freq_rank == null },
                    { it.freq_rank },
                    { it.id },
                ),
            )
            .take(limit)
            .map { StudyItem.character(it.id) }
    }

    /**
     * Component-compose search (spec §9 / M3.7): characters that contain EVERY one of
     * [parts], most-common first — for when the user can see a character's pieces
     * (氵 + 青 → 清) but can't type the whole thing. Each part also matches through
     * its positional variants (水 finds 氵-characters and vice versa) so the user
     * doesn't need to know which form the index stores.
     */
    fun composeSearch(parts: List<String>, limit: Int = 50): List<SearchResult> {
        if (parts.isEmpty()) return emptyList()
        var ids: Set<String>? = null
        for (part in parts.distinct()) {
            val forms = (listOf(part) + radicalFormsOf(part) + listOfNotNull(radicalParentOf(part))).distinct()
            val members = forms.flatMap { comp ->
                db.hanziQueries.charactersUsingComponent(comp).executeAsList().map { it.glyphId }
            }.toSet()
            ids = ids?.intersect(members) ?: members
            if (ids.isEmpty()) return emptyList()
        }
        return glyphSummaries(sortByFrequency(ids!!).take(limit))
    }

    /** [ids] as search-row summaries (char + pinyin + gloss), preserving input order —
     * for lists like the photo-finds feed that already know their glyph ids. */
    fun glyphSummaries(ids: List<String>): List<SearchResult> {
        if (ids.isEmpty()) return emptyList()
        val byId = ids.chunked(500)
            .flatMap { db.hanziQueries.glyphsByIds(it).executeAsList() }
            .associateBy { it.id }
        val primary = primaryPinyin(byId.keys)
        return ids.mapNotNull { id -> byId[id]?.let { it.toSearchResult(primary[id]) } }
    }

    /** Each glyph's commonest pinyin reading, in one query per 500 ids — not one per glyph,
     * which made a 600-item list 600 queries and search hundreds per keystroke. */
    private fun primaryPinyin(ids: Collection<String>): Map<String, String> =
        ids.chunked(500)
            .flatMap { db.hanziQueries.pinyinReadingsFor(it).executeAsList() }
            .groupBy { it.glyph_id }
            .mapValues { (_, rows) -> rows.maxBy { it.freq ?: 0L }.value_ }

    /**
     * Display text for study items of either kind, in the order given (spec §17). Lists,
     * practice cards and the home-screen widget all render items through this, so a word
     * and a character look like the same species of thing wherever they appear.
     *
     * Items missing from the pack are dropped — a list can outlive a pack update that
     * removed an entry, and a row with no text at all would read as a bug.
     */
    fun itemSummaries(items: List<StudyItem>): List<ItemSummary> {
        if (items.isEmpty()) return emptyList()
        val (words, chars) = items.partition { it.isWord }
        val glyphs = glyphSummaries(chars.map { it.itemId }).associateBy { it.glyphId }
        val wordRows = words.map { it.itemId }.chunked(500)
            .flatMap { db.hanziQueries.wordsByIds(it).executeAsList() }
            .associateBy { it.id }
        return items.mapNotNull { item ->
            if (item.isWord) {
                wordRows[item.itemId]?.let { w ->
                    ItemSummary(
                        item = item,
                        text = w.simp,
                        secondaryText = w.trad.takeIf { it != w.simp },
                        pinyin = w.pinyin,
                        gloss = firstSenses(w.defs),
                    )
                }
            } else {
                glyphs[item.itemId]?.let { g ->
                    ItemSummary(
                        item = item,
                        text = g.char,
                        secondaryText = g.tradChar,
                        pinyin = g.primaryPinyin,
                        gloss = g.definition?.let { displayGloss(it) },
                    )
                }
            }
        }
    }

    /**
     * The entries each lesson word can mean, likeliest first. A lone character is the character
     * itself, as everywhere else in the app. A reading the lesson gives picks the entry; one the
     * pack spells with another tone still beats offering them all.
     */
    fun lessonMatches(words: List<LessonWord>): Map<LessonWord, List<ItemSummary>> {
        val (characters, longer) = words.partition { it.text.codePointCount(0, it.text.length) == 1 }
        val byCharacter = itemSummaries(characters.map { StudyItem.character(glyphIdOfChar(it.text)) })
            .associateBy { it.item.itemId }
        val rows = longer.map { it.text }.distinct().chunked(LESSON_QUERY_WORDS)
            .flatMap { db.hanziQueries.wordsWritten(it).executeAsList() }
            .distinctBy { it.id }
        val entries = (rows.map { it.simp to it } + rows.map { it.trad to it }).distinct().groupBy({ it.first }, { it.second })
        return words.associateWith { word ->
            val character = byCharacter[glyphIdOfChar(word.text)]
            if (character != null) return@associateWith listOf(character)
            val all = entries[word.text].orEmpty().sortedWith(
                compareBy(
                    { it.pinyin?.firstOrNull()?.isUpperCase() == true },
                    { it.freq_rank == null },
                    { it.freq_rank },
                    { -parseSenses(it.defs).size },
                    { it.id },
                ),
            )
            val meant = word.pinyin?.let { written ->
                all.filter { samePinyin(written, it.pinyin.orEmpty()) }
                    .ifEmpty { all.filter { samePinyinIgnoringTones(written, it.pinyin.orEmpty()) } }
            }.orEmpty().ifEmpty { all }
            itemSummaries(meant.map { StudyItem.word(it.id) })
        }
    }

    /** The character's brush strokes, or null when the pack has no outline and the font must do. */
    fun brushStrokes(glyphId: String): List<BrushStroke>? =
        db.hanziQueries.outlineForGlyph(glyphId).executeAsOneOrNull()
            ?.let { decodeStrokes(it.strokes, it.meaning_strokes) }

    fun characterCount(): Long = db.hanziQueries.glyphCount().executeAsOne()

    fun sources(): List<SourceInfo> =
        db.hanziQueries.allSources().executeAsList()
            .map { SourceInfo(it.id, it.name, it.license, it.url, it.version) }

    private fun rawSingleString(target: SqlDriver, sql: String, arg: String): String? {
        var result: String? = null
        target.executeQuery(
            identifier = null,
            sql = sql,
            mapper = { cursor: SqlCursor ->
                if (cursor.next().value) result = cursor.getString(0)
                QueryResult.Value(Unit)
            },
            parameters = 1,
        ) { bindString(0, arg) }.value
        return result
    }

    private fun com.hanzidictionary.core.db.Glyph.toSearchResult(
        py: String? = primaryPinyin(listOf(id))[id],
    ): SearchResult = SearchResult(id, char, py, definition, freq_rank, hsk, scripts = scripts)
}

/** First sense only — drill cards and component hints want "clear, pure", not the
 * full semicolon-chained gloss. */
fun firstSense(definition: String): String = definition.split(";").first().trim()

private val kangxiSuffix = Regex("[;,]?\\s*Kangxi radical \\d+\\s*$", RegexOption.IGNORE_CASE)

/** Display form of a gloss for list rows: drop a trailing "Kangxi radical N" — it's
 * reference metadata that reads as noise next to real meanings ("blue, green; young;
 * Kangxi radical 174"). Glosses that are ONLY the radical note keep it. */
fun displayGloss(definition: String): String =
    definition.replace(kangxiSuffix, "").ifBlank { definition }

fun charOfGlyphId(glyphId: String): String {
    val cp = glyphId.removePrefix("U+").toInt(16)
    return String(Character.toChars(cp))
}

fun glyphIdOfChar(char: String): String {
    val cp = char.codePointAt(0)
    return "U+%04X".format(cp)
}

private fun isCjkChar(c: Char): Boolean {
    val block = Character.UnicodeBlock.of(c)
    return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
        block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
        block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
}

/** FTS5 is fed a bareword; strip anything that could be read as query syntax. */
private fun sanitizeFts(q: String): String = q.filter { it.isLetterOrDigit() || isCjkChar(it) }

private fun systemOrder(system: String): Int = when (system) {
    "pinyin" -> 0
    "jyutping" -> 1
    "mc_baxter" -> 2
    "oc_zz" -> 3
    "oc_bs" -> 4
    else -> 5
}
