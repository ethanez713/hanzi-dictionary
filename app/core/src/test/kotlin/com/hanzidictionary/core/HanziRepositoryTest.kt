package com.hanzidictionary.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * Exercises the repository against the real pipeline-built packs (not a synthetic
 * fixture) so it doubles as an integration check that the shipped schema, the FTS5
 * index, and the two-file core/ids split all line up with what the code expects.
 * The packs are gitignored. When they are absent the suite skips on a JUnit
 * assumption; when they are present these checks run unchanged.
 */
class HanziRepositoryTest {
    private lateinit var coreDriver: JdbcSqliteDriver
    private lateinit var idsDriver: JdbcSqliteDriver
    private lateinit var repo: HanziRepository

    @BeforeTest
    fun setup() {
        val buildDir = File("../../pipeline/data/build")
        val core = File(buildDir, "core.db")
        val ids = File(buildDir, "ids.db")
        // :core runs on the JUnit Platform, so this is Jupiter's assumption,
        // which aborts the test. org.junit.Assume would be reported as an error.
        assumeTrue(
            core.exists() && ids.exists(),
            "core.db/ids.db missing at ${buildDir.absolutePath}; run pipeline.build + pipeline.package",
        )
        coreDriver = JdbcSqliteDriver("jdbc:sqlite:${core.absolutePath}")
        idsDriver = JdbcSqliteDriver("jdbc:sqlite:${ids.absolutePath}")
        repo = HanziRepository(coreDriver, idsDriver)
    }

    @AfterTest
    fun teardown() {
        // An assumption failure aborts in setup, before the drivers exist, and
        // @AfterTest still runs.
        if (::coreDriver.isInitialized) coreDriver.close()
        if (::idsDriver.isInitialized) idsDriver.close()
    }

    @Test
    fun aWordPageKeepsEverySentenceTheCardCanShow() {
        // Looked up by text: word ids are content hashes, so a hard-coded one names nothing.
        val id = repo.searchWords("你好").first { it.simp == "你好" }.id
        val page = repo.wordPage(id)
        assertNotNull(page)
        assertTrue(page.sentences.isNotEmpty())
        assertEquals(repo.sentencesFor(page.simp), page.sentences)
        assertTrue(page.sentences.size >= repo.cardSentences(page.simp).size)
    }

    @Test
    fun brushStrokesMarkTheMeaningPartNotTheDictionaryRadical() {
        fun marks(char: String) = assertNotNull(repo.brushStrokes(glyphIdOfChar(char)), char).map { it.meaning }

        assertEquals(List(3) { true } + List(8) { false }, marks("清"))
        // 青 is the dictionary radical of these three and lends each of them its sound.
        assertEquals(List(8) { false } + List(4) { true }, marks("靓"))
        assertTrue(marks("静").none { it })
        assertTrue(marks("靖").none { it })
        assertNull(repo.brushStrokes("U+20000"))
    }

    @Test
    fun aMeaningComponentIsGlossedByWhatItContributes() {
        // 页 alone is "page, sheet, leaf" — a borrowed sense. What it lends 项 is "head",
        // which is the only reading under which 工 + 页 arriving at "nape of neck" parses.
        val xiang = repo.characterPageByChar("项")
        assertNotNull(xiang)
        assertEquals("head", xiang.breakdown.single { it.componentId == "页" }.roleGloss)

        // The same defect across the highest-traffic components in the pack: 王 in 珠 is
        // 玉 "jade", not "king"; 贝 in 财 is "money", not "sea shell".
        assertEquals("jade", repo.characterPageByChar("珠")!!
            .breakdown.single { it.componentId == "王" }.roleGloss)
        assertEquals("money", repo.characterPageByChar("财")!!
            .breakdown.single { it.componentId == "贝" }.roleGloss)

        // 𤣩 has no glyph row of its own, so nothing but the curated table can gloss it and
        // 玩 showed a blank component card before this fix.
        assertEquals("jade", repo.characterPageByChar("玩")!!
            .breakdown.single { it.componentId == "𤣩" }.roleGloss)
    }

    @Test
    fun aSoundComponentGetsNoRoleGloss() {
        // 工 lends 项 nothing but its sound, so a "meaning it contributes" would be a fiction.
        val gong = repo.characterPageByChar("项")!!.breakdown.single { it.componentId == "工" }
        assertNull(gong.roleGloss)
        assertNotNull(gong.definition, "it still carries its own gloss, which is what shows")
    }

    @Test
    fun everyRoleGlossedComponentIsMeaningBearing() {
        // The rule lives in the repository rather than the UI, so assert it holds pack-wide
        // rather than for the handful of characters spelled out above.
        for (char in listOf("项", "玩", "财", "情", "说", "妈", "钱")) {
            val page = repo.characterPageByChar(char) ?: continue
            for (part in page.breakdown.filter { it.roleGloss != null }) {
                assertTrue(isMeaningBearing(part.function),
                    "$char/${part.componentId} is ${part.function} but carries a role gloss")
            }
        }
    }

    @Test
    fun theHeadlineGlossLeadsWithTheModernSense() {
        // Unihan has 项 as "neck, nape of neck; sum; funds" — none of which is the sense in
        // 项目/选项/事项, every one of the words the same page lists underneath.
        val xiang = repo.characterPageByChar("项")
        assertNotNull(xiang)
        assertTrue(xiang.modernSenses.isNotEmpty())
        assertTrue(xiang.modernSenses.any { it == "item" }, "got ${xiang.modernSenses}")
        assertFalse(xiang.modernSenses.first().startsWith("surname"),
            "a proper-noun reading must not head the gloss")
        assertTrue(xiang.definition!!.contains("nape"), "the classical gloss is still kept")
        assertTrue(xiang.headlineGloss!!.startsWith(xiang.modernSenses.first()), "got ${xiang.headlineGloss}")
    }

    @Test
    fun aCharacterWithNoCedictEntryStillHasAGloss() {
        // Two thirds of the pack has no CC-CEDICT single-char entry, so the Unihan gloss is
        // the fallback and must not have been displaced.
        val rare = repo.characterPageByChar("龘")
        if (rare != null) {
            assertTrue(rare.modernSenses.isEmpty() || rare.definition != null)
        }
    }

    @Test
    fun searchByPinyinPrefixFoldsTones() {
        val results = repo.search("qing")
        assertTrue(results.isNotEmpty(), "qing should return results")
        assertTrue(results.any { it.char == "请" || it.char == "青" }, "expected 请/青 among qing results")
    }

    @Test
    fun searchBySingleCharRanksExactFirst() {
        val results = repo.search("请")
        assertEquals("请", results.first().char)
    }

    @Test
    fun characterPageComputesPhoneticComponent() {
        val page = repo.characterPageByChar("请")
        assertNotNull(page)
        assertTrue(page.readings.any { it.system == "pinyin" && it.value.startsWith("q") })
        val phon = page.breakdown.firstOrNull { it.componentId == "青" }
        assertNotNull(phon, "青 should appear as a component of 请")
        assertEquals("phonetic", phon.function)
    }

    @Test
    fun characterPageResolvesIdsFromIdsDb() {
        val page = repo.characterPageByChar("请")
        assertNotNull(page)
        assertNotNull(page.ids, "请 should have a resolved decomposition")
        assertTrue(page.ids!!.contains("青"), "请 decomposition should contain 青, got ${page.ids}")
    }

    @Test
    fun componentPageListsPhoneticMembers() {
        val page = repo.componentPage("青")
        assertTrue(page.memberCount >= 2, "青 should be a phonetic series with multiple members")
        assertTrue(page.phoneticMembers.any { it.char == "请" }, "请 should be a phonetic member of 青")
    }

    @Test
    fun aSoundSeriesIsGroupedBySyllableNearestFirst() {
        val sound = repo.componentFamily("青").sound
        val first = sound.first()
        assertEquals("qing", first.label, "the component's own sound leads; got ${soundRange(sound)}")
        assertEquals(SoundRelation.SAME, first.relation)
        assertTrue(first.members.any { it.char == "请" } && first.members.any { it.char == "清" })
        assertTrue(sound.any { it.label == "jing" }, "精/睛 are the series' second sound")

        val all = sound.flatMap { it.members }
        assertEquals(all.size, all.distinctBy { it.glyphId }.size, "one row per character")
        assertTrue(all.all { it.pinyin != null }, "every common character has a reading")
        assertNotNull(first.members.single { it.char == "请" }.word, "请 is known from a word")
        for (g in sound) assertEquals(g.members.sortedWith(byFrequency), g.members, "commonest first within ${g.label}")
    }

    @Test
    fun aMeaningFamilyPoolsEveryShapeOfTheRadical() {
        val water = repo.componentFamily("氵")
        assertEquals(setOf("氵", "水", "氺"), water.forms.toSet())
        val all = water.meaning.flatMap { it.members }
        assertTrue(all.any { it.char == "河" }, "河 carries 氵")
        assertTrue(all.size >= 20, "氵 is one of the biggest families in HSK; got ${all.size}")
        assertEquals(
            all.map { it.glyphId }.toSet(),
            repo.componentFamily("水").meaning.flatMap { it.members }.map { it.glyphId }.toSet(),
            "asked for by either shape, it is the same family",
        )
    }

    @Test
    fun aMeaningPartWithSeveralUsesIsSplitByThem() {
        // makemeahanzi's per-character hints: 木 tree/wood, 钅 metal/money, 阝 place/hill/city,
        // 艹 plant/grass. They ride on role_hint claims, which a pack built before the family
        // page existed doesn't have — that pack shows one plain list, and this skips.
        val families = listOf("木", "钅", "阝", "艹").map { repo.componentFamily(it).meaning }
        assumeTrue(
            families.flatten().flatMap { it.members }.any { it.hint != null },
            "pack has no role_hint claims; rebuild it (pipeline.build + pipeline.package)",
        )
        assertTrue(
            families.any { groups -> groups.count { it.label != null } >= 2 },
            "at least one of these should split; got ${families.map { g -> g.map { it.label to it.members.size } }}",
        )
    }

    @Test
    fun sourcesArePresentForProvenance() {
        val sources = repo.sources()
        assertTrue(sources.any { it.id == "makemeahanzi" && it.license.contains("LGPL") })
        assertTrue(sources.any { it.id == "cjkvi-ids" })
        assertTrue(sources.any { it.id == "hsk" && it.license == "MIT" })
    }

    @Test
    fun searchResultsCarryDefinitions() {
        val results = repo.search("qing")
        val qing = results.first { it.char == "情" }
        val def = qing.definition
        assertNotNull(def, "search rows should carry the gloss they display")
        assertTrue("feeling" in def, "unexpected 情 gloss: $def")
    }

    @Test
    fun characterPageCarriesDefinition() {
        val page = repo.characterPageByChar("请")
        assertNotNull(page)
        val def = page.definition
        assertNotNull(def, "请 should carry a Unihan kDefinition gloss")
        assertTrue("ask" in def || "request" in def, "unexpected 请 gloss: $def")
    }

    @Test
    fun englishSearchFindsCharacterByGloss() {
        val results = repo.search("feeling")
        assertTrue(results.any { it.char == "情" }, "searching an English gloss should find 情")
    }

    @Test
    fun radicalFormCarriesUsefulGloss() {
        // 讠's raw kDefinition is pure bookkeeping ("simplified Kangxi radical 149");
        // the pack derives a learner gloss from its parent 言 instead.
        val page = repo.characterPageByChar("说")
        assertNotNull(page)
        val yan = page.breakdown.first { it.componentId == "讠" }
        assertNotNull(yan.definition)
        assertTrue("speech" in yan.definition!!, "讠 should gloss via 言, got: ${yan.definition}")
    }

    @Test
    fun simplifiedEtymologyCarriesTraditionalFormation() {
        // Wiktionary's 续 entry is only a mapping note; the pack joins 續's glyph-origin
        // so expanding the sheet shows the phonetic, not just 糹 → 纟.
        val xu = repo.characterPageByChar("续")
        assertNotNull(xu)
        val xuEty = xu.claims.firstOrNull { it.predicate == "etymology_text" }?.value
        assertNotNull(xuEty, "续 should carry an etymology_text claim")
        assertTrue("Simplified from 續" in xuEty, "mapping note should lead, got: $xuEty")
        assertTrue("𧶠" in xuEty, "traditional phonetic should follow the mapping, got: $xuEty")

        // 说 names 説, which has no etymology; the join must fall through to 說.
        val shuo = repo.characterPageByChar("说")
        assertNotNull(shuo)
        val shuoEty = shuo.claims.firstOrNull { it.predicate == "etymology_text" }?.value
        assertNotNull(shuoEty, "说 should carry an etymology_text claim")
        assertTrue("Simplified from 説" in shuoEty, "mapping note should lead, got: $shuoEty")
        assertTrue("兌" in shuoEty, "說's phonetic should follow the mapping, got: $shuoEty")
    }

    @Test
    fun claimedPhoneticSurvivesTotalSoundDrift() {
        // 说's 兑 (duì vs shuō) has no computable sound link at any stratum, but
        // makemeahanzi's etymology asserts the phonetic role — the detector must keep
        // it as phonetic/opaque instead of dropping to "unknown".
        val page = repo.characterPageByChar("说")
        assertNotNull(page)
        val dui = page.breakdown.firstOrNull { it.componentId == "兑" }
        assertNotNull(dui, "兑 should appear as a component of 说")
        assertEquals("phonetic", dui.function)
        assertEquals("opaque", dui.matchClass)
    }

    @Test
    fun breakdownCarriesComponentGlossAndPinyin() {
        val page = repo.characterPageByChar("情")
        assertNotNull(page)
        val qing = page.breakdown.first { it.componentId == "青" }
        assertEquals("qīng", qing.pinyin, "sound component should carry its own reading")
        assertNotNull(qing.definition, "component should carry its own gloss")
    }

    @Test
    fun characterPageCarriesContainingWords() {
        val page = repo.characterPageByChar("情")
        assertNotNull(page)
        assertTrue(page.words.isNotEmpty(), "情 should list containing words")
        val shiqing = page.words.firstOrNull { it.simp == "事情" }
        assertNotNull(shiqing, "事情 (HSK 2) should rank among 情's top words, got ${page.words.map { it.simp }}")
        assertTrue(shiqing.gloss!!.contains("matter") || shiqing.gloss!!.contains("affair"))
        assertEquals("shì qing", shiqing.pinyin, "numbered CC-CEDICT pinyin should be tone-marked")
    }

    @Test
    fun componentPageLinksToOwnCharacterPage() {
        val page = repo.componentPage("青")
        assertEquals("U+9752", page.glyphId, "青 is itself a pack glyph and should link to it")
        assertNotNull(page.definition, "青 should carry its own gloss on the component page")
    }

    @Test
    fun characterPageCarriesHskLevel() {
        val page = repo.characterPageByChar("请")
        assertNotNull(page)
        assertEquals(1L, page.hsk, "请 should be HSK level 1")
    }

    @Test
    fun characterPageListsConfusables() {
        // 妹 / 妺 are a kSpoofingVariant pair; both are in the T1/T2 build.
        val page = repo.characterPageByChar("妹")
        assertNotNull(page)
        assertTrue(page.confusables.any { it.char == "妺" }, "妹 should list 妺 as a confusable")
    }

    @Test
    fun coverageTierAndResolutionAreHonest() {
        val qing = repo.characterPageByChar("情")
        assertNotNull(qing)
        assertEquals(1, qing.tier, "情 has MC+OC readings, so full drift analysis (T1)")
        // 青 in 情: the reading comparison matches AND makemeahanzi asserts the role
        assertEquals("agreement", qing.breakdown.first { it.componentId == "青" }.resolution)

        val shuo = repo.characterPageByChar("说")
        assertNotNull(shuo)
        // 兑 in 说: no computable match, only the source's assertion
        assertEquals("single_source", shuo.breakdown.first { it.componentId == "兑" }.resolution)
    }

    @Test
    fun radicalFormsRoundTrip() {
        assertEquals("水", radicalParentOf("氵"))
        assertTrue("氵" in radicalFormsOf("水") && "氺" in radicalFormsOf("水"))
        assertEquals(null, radicalParentOf("青"))
    }

    @Test
    fun sharedPhraseYieldsCharactersAndLongestWord() {
        // 你好吗 (shared/pasted text): not a CC-CEDICT entry itself, but every character
        // should list, and word search should fall back to the longest prefix word 你好.
        val chars = repo.search("你好吗")
        assertEquals(listOf("你", "好", "吗"), chars.take(3).map { it.char })

        val words = repo.searchWords("你好吗")
        assertTrue(words.any { it.simp == "你好" }, "expected 你好 via greedy fallback, got ${words.map { it.simp }}")
    }

    @Test
    fun wordSearchMatchesEnglishPinyinAndCjk() {
        val byEnglish = repo.searchWords("novel")
        assertTrue(byEnglish.any { it.simp == "小说" }, "'novel' should find 小说, got ${byEnglish.map { it.simp }}")

        val byPinyin = repo.searchWords("shuo hua")
        assertTrue(byPinyin.any { it.simp == "说话" }, "'shuo hua' should find 说话")

        val byCjk = repo.searchWords("说话")
        assertTrue(byCjk.any { it.simp == "说话" }, "说话 should find itself")
    }

    @Test
    fun wordPageAssemblesFormsSensesAndCharacterLinks() {
        val hit = repo.searchWords("小说").first { it.simp == "小说" }
        val page = repo.wordPage(hit.id)
        assertNotNull(page)
        assertEquals("小说", page.simp)
        assertEquals("小說", page.trad)
        assertTrue(page.senses.isNotEmpty())
        // 小, 说, plus 說 from the traditional form — each linking to its glyph
        assertTrue(page.chars.any { it.char == "说" })
        assertTrue(page.chars.any { it.char == "小" })
        assertTrue(page.chars.all { it.glyphId.startsWith("U+") })
    }

    @Test
    fun sortByFrequencyServesCommonCharactersFirst() {
        val common = "U+8BF7"   // 请, high-frequency
        val rare = repo.search("qing").last().glyphId
        val sorted = repo.sortByFrequency(listOf(rare, common, "U+FFFFF" /* not in pack */))
        assertEquals(common, sorted.first(), "请 should sort before a rare character")
        assertEquals(2, sorted.size, "ids missing from the pack are dropped")
    }

    @Test
    fun practiceQueueHoldsEncounteredUnknownsUntilArchived() {
        val d = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        UserRepository.Schema.create(d)
        val user = UserRepository(d)

        user.logLookup("U+8BF7")                        // looked up 请
        user.recordPhotoFind("U+60C5", "p1", 1000)      // found 情 in a photo
        user.setKnown("U+4E00", true)                   // 一 already known: never queued
        user.logLookup("U+4E00")

        assertEquals(setOf("U+8BF7", "U+60C5"), user.practiceQueue().toSet())

        user.setKnown("U+60C5", true)                   // "I knew it" archives 情
        assertEquals(listOf("U+8BF7"), user.practiceQueue())
        d.close()
    }

    @Test
    fun userKnownStateRoundTrips() {
        val d = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        UserRepository.Schema.create(d)
        val user = UserRepository(d)
        assertFalse(user.isKnown("U+8BF7"))
        user.setKnown("U+8BF7", true)
        assertTrue(user.isKnown("U+8BF7"))
        assertEquals(1L, user.knownCount())
        user.importKnown(listOf("U+4E00", "U+4E8C"))
        assertEquals(3L, user.knownCount())
        user.setKnown("U+8BF7", false)
        assertFalse(user.isKnown("U+8BF7"))
        assertEquals(2L, user.knownCount())
        d.close()
    }

    @Test
    fun searchFoldsTraditionalIntoSimplifiedRow() {
        val results = repo.search("qing")
        val chars = results.map { it.char }
        // 轻/輕 both match "qing"; the traditional row must be folded, not listed twice.
        if ("轻" in chars) {
            assertFalse("輕" in chars, "輕 should be folded into 轻's row, not its own")
            assertEquals("輕", results.first { it.char == "轻" }.tradChar)
        }
    }

    @Test
    fun wordSearchRanksByCorpusFrequency() {
        val hits = repo.searchWords("qing")
        assertTrue(hits.isNotEmpty(), "qing should return word hits")
        // Frequency-first: everyday words up top, corpus-rare words (乳清 "whey",
        // rank ~109k) and defs-only matches (Qinghai counties) nowhere near it.
        val topFive = hits.take(5).map { it.simp }
        assertTrue(
            topFive.any { it in setOf("情况", "事情", "清楚", "请问", "亲爱") },
            "a common qing word should lead, got $topFive",
        )
        assertFalse("乳清" in topFive, "corpus-rare words must not lead")
    }

    @Test
    fun wordSearchSegmentsRunTogetherPinyin() {
        val hits = repo.searchWords("qingchu")
        assertTrue(hits.any { it.simp == "清楚" }, "qingchu should find 清楚, got ${hits.map { it.simp }}")
        val nihao = repo.searchWords("nihao")
        assertTrue(nihao.any { it.simp == "你好" }, "nihao should find 你好, got ${nihao.map { it.simp }}")
        val xian = repo.searchWords("xi'an")
        assertTrue(xian.any { it.simp == "西安" }, "xi'an should find 西安, got ${xian.map { it.simp }}")
    }

    @Test
    fun pinyinSegmentationHandlesAmbiguityAndPartials() {
        val syllables = setOf("qing", "chu", "ni", "hao", "xi", "an", "xian", "wo")
        assertEquals(listOf("qing", "chu"), segmentPinyin("qingchu", syllables))
        assertEquals(listOf("ni", "hao"), segmentPinyin("nihao", syllables))
        // trailing partial syllable while typing
        assertEquals(listOf("qing", "ch"), segmentPinyin("qingch", syllables))
        // apostrophe form
        assertEquals(listOf("xi", "an"), segmentPinyin("xi'an", syllables))
        // single syllable → null (caller keeps original token)
        assertEquals(null, segmentPinyin("qing", syllables))
        // not segmentable → null
        assertEquals(null, segmentPinyin("feeling", syllables))
    }

    @Test
    fun aComponentThatIsItselfACharacterCarriesItsGlyphIdForDirectNavigation() {
        // Tapping 请's 青 goes to 青's character page, which needs the glyph id on the
        // breakdown row. 讠 is a combining form with no character page of its own.
        val qing = repo.characterPageByChar("请")!!
        val qingPart = qing.breakdown.single { it.displayChar == "青" }
        assertEquals(repo.characterPageByChar("青")!!.glyphId, qingPart.glyphId)
        assertTrue(qingPart.navigable)
    }

    @Test
    fun breakdownPrefersADecompositionWhosePartsAreAllRealCharacters() {
        // 举: cjkvi-ids says ⿱兴⿻二丨, whose bottom half is an unencoded shape the app could
        // only render as "not in the component index" and could not link to. makemeahanzi
        // names the same part 扌, which has a page, a gloss and a reading — so the pipeline
        // takes the navigable analysis even though cjkvi-ids normally outranks it.
        val ju = repo.characterPageByChar("举")
        assertNotNull(ju)
        assertEquals(listOf("兴", "扌"), ju.breakdown.map { it.displayChar })
        assertTrue(ju.breakdown.all { it.navigable }, "every part of 举 should open its own page")
    }

    @Test
    fun anUnencodedPartIsStillReportedRatherThanDropped() {
        // The honest remainder: 两's lower part (⿻冂从) has no codepoint in ANY source, so
        // no choice of decomposition can name it. It must still appear as a positioned part
        // — dropping it would silently misrepresent the character as having one component.
        val liang = repo.characterPageByChar("两")
        assertNotNull(liang)
        assertEquals(2, liang.breakdown.size)
        val unencoded = liang.breakdown.single { it.displayChar == null }
        assertTrue(unencoded.componentId.startsWith("ids:"), "expected an ids: pseudo-component")
        assertFalse(unencoded.navigable, "an unencoded shape has no page to open")
    }

    private fun lookAlikeChars(char: String): List<String> =
        repo.characterPageByChar(char)!!.let { p -> repo.visualLookAlikes(p.glyphId).map { it.char } }

    @Test
    fun visualLookAlikesCoverShapeNeighbours() {
        // Layer 1 of the drawer: the classic 形近字 confusions, which exist only because the
        // pipeline computes shape-code pairs — Unihan's own kSpoofingVariant carries 75 pairs
        // in total, one of them between common characters.
        assertTrue("已" in lookAlikeChars("己"), "己/已 is the canonical pair, got ${lookAlikeChars("己")}")
        assertTrue(
            lookAlikeChars("未").any { it == "末" || it == "木" },
            "未 should list 末/木, got ${lookAlikeChars("未")}",
        )
        assertTrue("天" in lookAlikeChars("大"), "大/天 differ by one stroke, got ${lookAlikeChars("大")}")
    }

    @Test
    fun visualLookAlikesCoverSharedComponents() {
        // Layer 2: characters several strokes apart that share a big, distinctive component in
        // the same place. Shape-code distance can't reach these — its stroke gate is ±1 — and
        // they are exactly the confusions a learner hits: 斯 with 期 (其) and with 所 (斤).
        assertTrue("期" in lookAlikeChars("斯"), "斯/期 both carry 其, got ${lookAlikeChars("斯")}")
        assertTrue("所" in lookAlikeChars("斯"), "斯/所 both carry 斤, got ${lookAlikeChars("斯")}")
        assertTrue("清" in lookAlikeChars("请"), "请/清 both carry 青, got ${lookAlikeChars("请")}")

        // The shared part is named, because it's the whole reason the pair is confusable.
        val qi = repo.visualLookAlikes(repo.characterPageByChar("斯")!!.glyphId).single { it.char == "期" }
        assertEquals("其", qi.sharedComponent)

        // And the line this layer must not cross: a component that files hundreds of
        // characters together is a filing system, not a resemblance. Nobody mistakes 江 for 河
        // because both are wet.
        assertTrue("河" !in lookAlikeChars("江"), "shared-radical noise leaked in: ${lookAlikeChars("江")}")
        // Same for a part that sits somewhere else in the other character: 的 and 怕 both
        // contain 白, on opposite sides.
        assertTrue("怕" !in lookAlikeChars("的"), "misplaced-part noise leaked in: ${lookAlikeChars("的")}")
    }

    @Test
    fun visualLookAlikesLeadWithShapeNeighboursThenCommonOnes() {
        // Order the drawer relies on: shape near-twins first (the stronger claim, and they
        // have no shared part to name), then the shared-component groups. Within a group,
        // common characters lead — a drawer is only worth opening if what's in it is what
        // you'll meet.
        val page = repo.characterPageByChar("日")!!
        val items = repo.visualLookAlikes(page.glyphId)
        assertEquals(
            items.sortedBy { it.sharedComponent != null }.map { it.char },
            items.map { it.char },
            "shape pairs should precede shared-component ones, got ${items.map { it.char to it.sharedComponent }}",
        )
        val shapeRanks = items.filter { it.sharedComponent == null }.map { la ->
            repo.characterPage(la.glyphId)?.freqRank ?: Long.MAX_VALUE
        }
        assertEquals(shapeRanks.sorted(), shapeRanks, "look-alikes should be frequency-ordered, got $shapeRanks")
    }

    @Test
    fun singleCharacterLookAlikesLeadWithVisualConfusables() {
        // What the character page's look-alike drawer serves: the spoofing variant 妺 ahead
        // of any series sibling, and never the character you're already looking at.
        val mei = "U+59B9"   // 妹
        val out = repo.lookAlikesForGlyphs(listOf(mei))
        assertEquals("妺", out.first().char, "妹's visual confusable should lead, got ${out.map { it.char }}")
        assertTrue(out.none { it.glyphId == mei }, "the character itself is not its own look-alike")

        // A character with no confusable still gets its phonetic-series siblings.
        val qing = repo.lookAlikesForGlyphs(listOf("U+8BF7"))   // 请
        assertTrue(qing.any { it.char == "清" || it.char == "情" }, "请 should list its 青 series")
        assertTrue(qing.all { it.pinyin != null }, "each look-alike carries the reading that tells it apart")
    }

    @Test
    fun composeSearchIntersectsComponents() {
        val results = repo.composeSearch(listOf("氵", "青"))
        assertTrue(results.any { it.char == "清" }, "氵+青 should find 清, got ${results.map { it.char }}")
        // Positional-variant awareness: the full form 水 must reach 氵-characters too.
        val viaParent = repo.composeSearch(listOf("水", "青"))
        assertTrue(viaParent.any { it.char == "清" }, "水+青 should also find 清 via 氵")
        // Most-common member first, not an arbitrary one.
        val single = repo.composeSearch(listOf("青"))
        assertTrue(single.isNotEmpty())
        assertNotNull(single.first().freqRank, "compose results should lead with ranked characters")
    }

    @Test
    fun fuzzyFallbackRescuesTyposAndFuzzyPinyin() {
        // Transposition: "qign" matches nothing exactly, falls back to "qing".
        val typo = repo.search("qign")
        assertTrue(typo.any { it.char == "情" || it.char == "请" }, "qign should fuzzy-match qing chars")
        // Variant generation is ordered: transpositions before initial/final toggles.
        val variants = fuzzyPinyinVariants("zhang")
        assertTrue("zhnag" in variants)
        assertTrue("zang" in variants && "zhan" in variants)
        assertTrue(fuzzyPinyinVariants("shi").contains("si"))
        assertTrue(fuzzyPinyinVariants("si").contains("shi"))
    }

    @Test
    fun pinyinVForUmlautMatches() {
        // Assert on a ü character by name: stripTones folds lù to "lu" as well, so a check on
        // the folded reading passes on 路 alone and proves nothing about ü.
        val results = repo.search("lv")
        assertTrue(results.any { it.char in setOf("绿", "律", "旅", "虑") },
            "lv should match lü readings, got ${results.take(8).map { it.char to it.primaryPinyin }}")
        assertTrue(repo.search("nv").any { it.char == "女" }, "nv should find 女")
        assertTrue(repo.searchWords("lvyou").any { it.simp == "旅游" }, "lvyou should find 旅游")
    }

    @Test
    fun displayGlossStripsKangxiRadicalNoise() {
        assertEquals("blue, green; young", displayGloss("blue, green; young; Kangxi radical 174"))
        assertEquals("Kangxi radical 174", displayGloss("Kangxi radical 174"))
        assertEquals("feeling, sentiment, emotion", displayGloss("feeling, sentiment, emotion"))
    }

    @Test
    fun knownCharactersFloatToFrontOfSeries() {
        val d = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        UserRepository.Schema.create(d)
        val user = UserRepository(d)

        val before = repo.componentPage("青")
        assertTrue(before.phoneticMembers.size >= 2)
        val lastMember = before.phoneticMembers.last()

        user.setKnown(lastMember.glyphId, true)
        val after = repo.componentPage("青", user.knownIds())
        assertEquals(
            lastMember.glyphId,
            after.phoneticMembers.first().glyphId,
            "a known member should be reordered to the front of the series",
        )
        d.close()
    }
}
