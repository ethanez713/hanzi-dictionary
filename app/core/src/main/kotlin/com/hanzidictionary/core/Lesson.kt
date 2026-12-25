package com.hanzidictionary.core

import java.net.URLDecoder
import java.text.Normalizer

/** Where a lesson link points. The page there is only what someone without the app sees. */
const val LESSON_LINK = "https://ethanez713.github.io/hanzi/#"

/** Words past this are dropped: a lesson is a sitting, and anyone can write a link. */
const val LESSON_MAX_WORDS = 300
const val LESSON_EXPORT_WORDS = 100

private const val MAX_LESSON_TEXT = 20_000
private const val LONGEST_WORD = 8

// Gemini adds a query (?hl=en-US) to links it opens. A link in Markdown ends at its bracket.
private val LESSON_LINKS = Regex(
    """(?:https://ethanez713\.github\.io/hanzi/?|hanzi://import/?)(?:\?[^#\s]*)?(?:#([^\s)\]>"'`]*))?""",
)

/** A word someone's lesson named. [pinyin] is there when the text says which reading is meant. */
data class LessonWord(val text: String, val pinyin: String? = null)

enum class LessonStatus { NEW, SAVED, ARCHIVED, NOT_FOUND }

/** One line of the review. [summary] is null exactly when the pack has no such word. */
data class LessonRow(
    val text: String,
    val summary: ItemSummary?,
    val status: LessonStatus,
    /** False for the rarer readings of a word whose reading the lesson left open. */
    val suggested: Boolean,
)

fun hasLessonLink(text: String): Boolean = LESSON_LINKS.containsMatchIn(text)

/** The words in a lesson link, or, in text without one, every run of characters in it. */
fun parseLesson(text: String): List<LessonWord> {
    val kept = text.take(MAX_LESSON_TEXT)
    val linked = LESSON_LINKS.findAll(kept).flatMap { wordsInLink(it.groupValues[1]) }.toList()
    val words = linked.ifEmpty { hanziWords(kept) }
    return words.distinct().take(LESSON_MAX_WORDS)
}

private fun wordsInLink(payload: String): List<LessonWord> =
    percentDecoded(payload).split(',', '，', '、').mapNotNull { entry ->
        val word = hanziWords(entry.substringBefore(':').substringBefore('：')).singleOrNull()
        val pinyin = entry.replace('：', ':').substringAfter(':', "").trim()
        word?.copy(pinyin = pinyin.ifEmpty { null })
    }

private fun percentDecoded(payload: String): String = try {
    URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8")
} catch (_: IllegalArgumentException) {
    payload
}

private fun hanziWords(text: String): List<LessonWord> {
    val words = mutableListOf<LessonWord>()
    val run = StringBuilder()
    fun endRun() {
        if (run.isNotEmpty() && run.codePointCount(0, run.length) <= LONGEST_WORD) words += LessonWord(run.toString())
        run.clear()
    }
    var i = 0
    while (i < text.length) {
        val codePoint = text.codePointAt(i)
        i += Character.charCount(codePoint)
        if (isCjkIdeograph(codePoint)) run.appendCodePoint(codePoint) else endRun()
    }
    endRun()
    return words
}

/** Whether [written], in tone marks or tone numbers, spells the pack's [reading] ("diǎn cài"). */
internal fun samePinyin(written: String, reading: String): Boolean {
    val plain = foldPinyin(written)
    val marked = foldPinyin(reading)
    return if (plain.any { it.isDigit() }) {
        plain.filterNot { it == '5' || it == '0' } == reading.trim().split(' ').joinToString("") { numberedTone(foldPinyin(it)) }
    } else {
        plain == marked
    }
}

internal fun samePinyinIgnoringTones(written: String, reading: String): Boolean =
    stripTones(foldPinyin(written)).filterNot { it.isDigit() } == stripTones(foldPinyin(reading))

private fun foldPinyin(pinyin: String): String =
    Normalizer.normalize(pinyin.lowercase().replace("u:", "ü").replace('v', 'ü'), Normalizer.Form.NFC)
        .filter { it.isLetterOrDigit() }

private const val TONE_MARKS = "\u0304\u0301\u030C\u0300"

private fun numberedTone(syllable: String): String {
    val parts = Normalizer.normalize(syllable, Normalizer.Form.NFD)
    val tone = parts.firstNotNullOfOrNull { c -> TONE_MARKS.indexOf(c).takeIf { it >= 0 } }
    val letters = Normalizer.normalize(parts.filterNot { it in TONE_MARKS }, Normalizer.Form.NFC)
    return if (tone == null) letters else letters + (tone + 1)
}

/** Lays the lesson's words against what the user already has; only a NEW row can be added. */
fun lessonRows(
    words: List<LessonWord>,
    repository: HanziRepository,
    saved: Set<String>,
    archived: Set<String>,
): List<LessonRow> {
    val found = repository.lessonMatches(words)
    return words.flatMap { word ->
        val matches = found[word].orEmpty()
        if (matches.isEmpty()) {
            listOf(LessonRow(word.text, summary = null, LessonStatus.NOT_FOUND, suggested = false))
        } else {
            matches.mapIndexed { i, summary ->
                val status = when (summary.item.itemId) {
                    in archived -> LessonStatus.ARCHIVED
                    in saved -> LessonStatus.SAVED
                    else -> LessonStatus.NEW
                }
                LessonRow(summary.text, summary, status, suggested = i == 0 && status == LessonStatus.NEW)
            }
        }
    }.distinctBy { it.summary?.item?.itemId ?: it.text }
}

/** What to paste into any AI chat: the words, and how to send new ones back as a link. */
fun lessonPrompt(words: List<ItemSummary>): String = buildString {
    appendLine("Give me a short Chinese lesson built around the words I'm studying, listed below. Go one step at a time and wait for my answers.")
    appendLine()
    appendLine("When I say I'm done, finish with one link that sends the new words you taught me to my dictionary app. Write it as a Markdown link in exactly this form:")
    appendLine("[Add these words](${LESSON_LINK}点菜,菜单,东西:dōngxi)")
    appendLine("- Simplified characters, separated by commas, with no spaces.")
    appendLine("- Dictionary words only, no phrases or sentences, and none from my list.")
    appendLine("- Add a colon and the pinyin only when a word has more than one reading.")
    appendLine()
    appendLine("My words:")
    for (word in words.take(LESSON_EXPORT_WORDS)) {
        appendLine(listOfNotNull(word.text, word.pinyin, word.gloss?.let { "($it)" }).joinToString(" "))
    }
}.trimEnd()
