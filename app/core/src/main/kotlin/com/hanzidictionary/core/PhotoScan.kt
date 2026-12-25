package com.hanzidictionary.core

/**
 * Photo-library scanning workflow (the app's primary photo interaction, replacing live
 * camera OCR). Enumerate the most recent photos, OCR the ones newer than the last scan,
 * pull out Chinese characters, and record them — advancing a watermark so photos taken
 * before the last scan are never re-OCR'd.
 *
 * The two device-bound pieces — enumerating the camera roll and running OCR — are behind
 * [PhotoSource] and [ImageTextRecognizer] interfaces, so this orchestration (dedup,
 * watermark, hanzi extraction) is fully unit-testable with fakes and no device.
 */

data class PhotoRef(val id: String, val timestampMillis: Long)

interface PhotoSource {
    /** Most recent photos first, up to [limit]. */
    fun recentPhotos(limit: Int): List<PhotoRef>
}

interface ImageTextRecognizer {
    /** All text recognized in the photo; "" if it holds none or is unreadable; null when
     * recognition could not run at all right now (the OCR model is still downloading). The
     * difference matters: "" lets the scanner move past the photo for good, null makes it
     * stop there and come back, so a first scan before the model arrives doesn't write off
     * the whole backlog as empty. Must not throw for a merely-unreadable image. */
    fun recognize(photo: PhotoRef): String?
}

data class PhotoFind(val glyphId: String, val char: String, val photoId: String, val timestampMillis: Long)

data class ScanResult(val photosScanned: Int, val finds: List<PhotoFind>)

data class PhotoFindRow(val glyphId: String, val foundAt: Long)

class PhotoScanner(
    private val source: PhotoSource,
    private val recognizer: ImageTextRecognizer,
    private val user: UserRepository,
    private val maxPhotos: Int = 10,
    private val dismissRetentionMillis: Long = DISMISS_RETENTION_MS,
) {
    /**
     * Scan photos newer than the stored watermark (bounded to the most recent [maxPhotos]),
     * oldest-new first, saving the watermark as it goes, so an interrupted scan
     * (a tab switch, a kill, OCR not ready) resumes where it stopped instead of re-reading
     * and re-recording what it already has. Idempotent: with no new photos it does nothing.
     *
     * Also garbage-collects photo-feed dismissals older than the retention window — we only
     * need to remember "recently evicted" words, not forever.
     */
    fun scanNewPhotos(
        now: Long = System.currentTimeMillis(),
        onProgress: (scanned: Int, total: Int) -> Unit = { _, _ -> },
    ): ScanResult {
        user.gcDismissedPhotoFinds(now - dismissRetentionMillis)
        val watermark = user.lastScanTimestamp()
        val toScan = source.recentPhotos(maxPhotos)
            .filter { it.timestampMillis > watermark }
            .sortedBy { it.timestampMillis }

        val finds = mutableListOf<PhotoFind>()
        var scanned = 0
        // Report the batch size up front so a progress bar can go determinate immediately,
        // then tick after each photo's OCR. On a normal open toScan is tiny (or empty).
        onProgress(0, toScan.size)
        // Photo dates are whole seconds, so a burst shares one, and the watermark can only sit
        // before or after all of it: a burst is recorded whole or left for the next scan.
        for ((timestamp, burst) in toScan.groupBy { it.timestampMillis }) {
            val burstFinds = burst.flatMapIndexed { i, photo ->
                val text = recognizer.recognize(photo) ?: return ScanResult(scanned, finds)
                onProgress(scanned + i + 1, toScan.size)
                extractHanzi(text).map { PhotoFind(glyphIdOfChar(it), it, photo.id, timestamp) }
            }
            for (find in burstFinds) user.recordPhotoFind(find.glyphId, find.photoId, timestamp)
            user.setLastScanTimestamp(timestamp)
            finds += burstFinds
            scanned += burst.size
        }
        return ScanResult(photosScanned = scanned, finds = finds)
    }

    companion object {
        /** How long a dismissed photo word is remembered as evicted before we forget it. */
        const val DISMISS_RETENTION_MS = 30L * 24 * 60 * 60 * 1000
    }
}

/** Distinct CJK unified ideographs in [text], in first-seen order. */
fun extractHanzi(text: String): List<String> = hanziRun(text).distinct()

/** Every CJK unified ideograph in [text] in order, repeats kept: 谢谢 is a word, not a 谢.
 * Iterates by code point so supplementary-plane (Extension B+) characters stay whole. */
fun hanziRun(text: String): List<String> {
    val out = mutableListOf<String>()
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        i += Character.charCount(cp)
        if (isCjkIdeograph(cp)) out.add(String(Character.toChars(cp)))
    }
    return out
}

internal fun isCjkIdeograph(cp: Int): Boolean =
    cp in 0x4E00..0x9FFF ||    // CJK Unified Ideographs
        cp in 0x3400..0x4DBF ||   // Extension A
        cp in 0x20000..0x2A6DF || // Extension B
        cp in 0x2A700..0x2EBEF || // Extensions C-F
        cp in 0xF900..0xFAFF      // CJK Compatibility Ideographs

/** Like [extractHanzi] but also keeps standalone radical forms (⺌, ⼝ — the Kangxi
 * and CJK-radicals blocks), which compose-search queries legitimately contain even
 * though they aren't full ideographs. */
fun extractComposeParts(text: String): List<String> {
    val seen = LinkedHashSet<String>()
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        i += Character.charCount(cp)
        if (isCjkIdeograph(cp) || cp in 0x2E80..0x2FDF) seen.add(String(Character.toChars(cp)))
    }
    return seen.toList()
}
