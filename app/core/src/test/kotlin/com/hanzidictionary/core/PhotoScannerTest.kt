package com.hanzidictionary.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PhotoScannerTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var user: UserRepository

    @BeforeTest
    fun setup() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        UserRepository.Schema.create(driver)
        user = UserRepository(driver)
    }

    @AfterTest
    fun teardown() = driver.close()

    private class FakePhotoSource(private val photos: List<PhotoRef>) : PhotoSource {
        override fun recentPhotos(limit: Int): List<PhotoRef> =
            photos.sortedByDescending { it.timestampMillis }.take(limit)
    }

    private class FakeRecognizer(private val texts: Map<String, String>) : ImageTextRecognizer {
        override fun recognize(photo: PhotoRef): String = texts[photo.id] ?: ""
    }

    @Test
    fun firstScanRecordsFindsAndAdvancesWatermark() {
        val source = FakePhotoSource(listOf(PhotoRef("p1", 1000), PhotoRef("p2", 2000)))
        val rec = FakeRecognizer(mapOf("p1" to "请坐", "p2" to "谢谢"))
        val result = PhotoScanner(source, rec, user).scanNewPhotos()

        assertEquals(2, result.photosScanned)
        assertTrue(result.finds.any { it.char == "请" })
        assertTrue(result.finds.any { it.char == "谢" })
        assertEquals(2000, user.lastScanTimestamp(), "watermark should advance to newest photo")
        assertTrue(user.recentPhotoFinds().any { it.glyphId == glyphIdOfChar("请") })
    }

    @Test
    fun noNewPhotosMeansNoRescan() {
        val source = FakePhotoSource(listOf(PhotoRef("p1", 1000)))
        val rec = FakeRecognizer(mapOf("p1" to "好"))
        val scanner = PhotoScanner(source, rec, user)

        scanner.scanNewPhotos()
        val second = scanner.scanNewPhotos()

        assertEquals(0, second.photosScanned, "already-scanned photos must not be re-scanned")
        assertTrue(second.finds.isEmpty())
    }

    @Test
    fun onlyPhotosNewerThanWatermarkAreScanned() {
        val rec = FakeRecognizer(mapOf("p1" to "一", "p2" to "二", "p3" to "三"))
        // first scan sees p1, p2
        PhotoScanner(FakePhotoSource(listOf(PhotoRef("p1", 1000), PhotoRef("p2", 2000))), rec, user)
            .scanNewPhotos()
        // a new photo p3 arrives later; p1/p2 are still in the roll but already scanned
        val second = PhotoScanner(
            FakePhotoSource(listOf(PhotoRef("p1", 1000), PhotoRef("p2", 2000), PhotoRef("p3", 3000))),
            rec, user,
        ).scanNewPhotos()

        assertEquals(1, second.photosScanned)
        assertEquals(listOf("三"), second.finds.map { it.char })
        assertEquals(3000, user.lastScanTimestamp())
    }

    @Test
    fun scanIsBoundedToMaxPhotos() {
        val photos = (1..20).map { PhotoRef("p$it", it * 1000L) }
        val texts = (1..20).associate { "p$it" to "字" }
        val result = PhotoScanner(FakePhotoSource(photos), FakeRecognizer(texts), user, maxPhotos = 5)
            .scanNewPhotos()
        assertEquals(5, result.photosScanned, "should only look at the most recent maxPhotos")
        assertEquals(20000, user.lastScanTimestamp(), "watermark = newest of the scanned window")
    }

    @Test
    fun extractHanziKeepsOnlyDistinctCjkInOrder() {
        assertEquals(listOf("你", "好"), extractHanzi("你好, hello! 你"))
        assertEquals(emptyList(), extractHanzi("hello 123 !?"))
        // supplementary-plane (Extension B) chars survive intact, Hangul is excluded
        assertEquals(listOf("𠀀", "好"), extractHanzi("𠀀한好"))
    }

    @Test
    fun hanziRunKeepsRepeats() {
        assertEquals(listOf("天", "天", "向", "上"), hanziRun("天天向上!"))
        assertEquals(listOf("𠀀", "𠀀"), hanziRun("𠀀, 𠀀"))
    }

    private val qing get() = glyphIdOfChar("请")
    private fun scan(photos: List<PhotoRef>, texts: Map<String, String>, now: Long = System.currentTimeMillis()) =
        PhotoScanner(FakePhotoSource(photos), FakeRecognizer(texts), user).scanNewPhotos(now)

    @Test
    fun dismissingHidesAWordFromTheFeed() {
        scan(listOf(PhotoRef("p1", 1000)), mapOf("p1" to "请"))
        assertTrue(user.recentPhotoFinds().any { it.glyphId == qing })
        user.dismissPhotoWord(qing, ts = 5000)
        assertTrue(user.recentPhotoFinds().none { it.glyphId == qing }, "dismissed word still in feed")
    }

    @Test
    fun rePhotographingBringsADismissedWordBack() {
        scan(listOf(PhotoRef("p1", 1000)), mapOf("p1" to "请"))
        user.dismissPhotoWord(qing, ts = 5000)
        assertTrue(user.recentPhotoFinds().none { it.glyphId == qing })
        // A new photo of the same character is a fresh, live find (now stays within retention
        // so the old dismissal is NOT GC'd — the return is due to the new find, not cleanup).
        scan(listOf(PhotoRef("p1", 1000), PhotoRef("p2", 9000)), mapOf("p2" to "请"), now = 6000)
        assertTrue(user.recentPhotoFinds().any { it.glyphId == qing }, "re-photographed word did not return")
    }

    @Test
    fun undoRestoresADismissedWord() {
        scan(listOf(PhotoRef("p1", 1000)), mapOf("p1" to "请"))
        val ts = user.dismissPhotoWord(qing, ts = 5000)
        user.undismissPhotoWord(qing, ts)
        assertTrue(user.recentPhotoFinds().any { it.glyphId == qing }, "undo did not restore the word")
    }

    @Test
    fun savingAWordToAListTakesItOutOfTheFeed() {
        // The feed is a triage queue: filing a character is dealing with it, whichever screen
        // the filing happened on, so it leaves the feed without needing its own dismissal.
        val study = StudyRepository(driver, Fsrs(enableFuzz = false))
        scan(listOf(PhotoRef("p1", 1000)), mapOf("p1" to "请"))
        val listId = study.createList("Signs I saw", 1000)
        study.addToList(listId, StudyItem.character(qing), 1000)
        assertTrue(user.recentPhotoFinds().none { it.glyphId == qing }, "saved word still in the feed")

        // Un-saving puts it back in the queue — it's untriaged again, and no dismissal was
        // ever recorded to keep it hidden.
        study.removeFromList(listId, qing)
        assertTrue(user.recentPhotoFinds().any { it.glyphId == qing }, "un-saved word did not return")
    }

    @Test
    fun archivingAWordAsKnownTakesItOutOfTheFeed() {
        scan(listOf(PhotoRef("p1", 1000)), mapOf("p1" to "请"))
        user.setKnown(qing, true, StudyItem.KIND_CHARACTER)
        assertTrue(user.recentPhotoFinds().none { it.glyphId == qing }, "archived word still in the feed")
    }

    @Test
    fun oldDismissalsAreGarbageCollectedSoUndoCanNoLongerRestore() {
        scan(listOf(PhotoRef("p1", 1000)), mapOf("p1" to "请"))
        val ts = user.dismissPhotoWord(qing, ts = 5000)
        // A later scan past the retention window drops the dismissed find entirely...
        scan(listOf(PhotoRef("p1", 1000)), emptyMap(), now = ts + PhotoScanner.DISMISS_RETENTION_MS + 1)
        // ...so even an Undo can't bring it back — the row is gone.
        user.undismissPhotoWord(qing, ts)
        assertTrue(user.recentPhotoFinds().none { it.glyphId == qing }, "GC did not drop the aged dismissal")
    }

    private class FlakyRecognizer(private val texts: Map<String, String?>) : ImageTextRecognizer {
        val asked = mutableListOf<String>()
        override fun recognize(photo: PhotoRef): String? { asked += photo.id; return texts[photo.id] }
    }

    @Test
    fun ocrThatCannotRunStopsTheScanWithoutWritingThePhotoOff() {
        val source = FakePhotoSource(listOf(PhotoRef("p1", 1000), PhotoRef("p2", 2000), PhotoRef("p3", 3000)))
        // p2: the model isn't there yet. That is not the same as "no text in this photo".
        val result = PhotoScanner(source, FlakyRecognizer(mapOf("p1" to "请", "p2" to null, "p3" to "谢")), user).scanNewPhotos()
        assertEquals(1, result.photosScanned)
        assertEquals(1000, user.lastScanTimestamp(), "p2 and p3 are still to do")

        val retry = FlakyRecognizer(mapOf("p1" to "请", "p2" to "好", "p3" to "谢"))
        PhotoScanner(source, retry, user).scanNewPhotos()
        assertEquals(listOf("p2", "p3"), retry.asked, "p1 is not read again")
        assertEquals(3000, user.lastScanTimestamp())
    }

    /** MediaStore dates photos to the second, so a burst shares one timestamp. */
    @Test
    fun aScanThatStopsInsideABurstComesBackForAllOfIt() {
        val source = FakePhotoSource(listOf(PhotoRef("p1", 1000), PhotoRef("p2", 1000), PhotoRef("p3", 2000)))
        val stopped = PhotoScanner(source, FlakyRecognizer(mapOf("p1" to "请", "p2" to null)), user).scanNewPhotos()
        assertEquals(0, stopped.photosScanned)
        assertEquals(emptyList(), user.recentPhotoFinds(), "a half-read burst is recorded once, when it is finished")

        val retry = PhotoScanner(source, FakeRecognizer(mapOf("p1" to "请", "p2" to "好", "p3" to "谢")), user).scanNewPhotos()
        assertEquals(listOf("请", "好", "谢"), retry.finds.map { it.char })
        assertEquals(2000, user.lastScanTimestamp())
    }
}
