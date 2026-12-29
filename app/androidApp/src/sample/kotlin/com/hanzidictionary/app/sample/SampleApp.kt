package com.hanzidictionary.app.sample

import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.core.ImageTextRecognizer
import com.hanzidictionary.core.PhotoRef
import com.hanzidictionary.core.PhotoScanner
import com.hanzidictionary.core.PhotoSource

/** The app with invented photos in place of the phone's own. */
class SampleApp : HanziApp() {
    override fun createPhotoScanner(): PhotoScanner = PhotoScanner(
        source = object : PhotoSource {
            override fun recentPhotos(limit: Int) =
                if (signsTakenAt == 0L) emptyList() else SIGNS.indices.reversed().map { PhotoRef("sample-$it", signsTakenAt + it) }
        },
        recognizer = object : ImageTextRecognizer {
            override fun recognize(photo: PhotoRef): String {
                Thread.sleep(1_500)
                return SIGNS[photo.id.removePrefix("sample-").toInt()]
            }
        },
        user = userRepository,
    )

    /** When the invented photos were taken, or 0 while there are none. */
    var signsTakenAt: Long
        get() = getSharedPreferences("sample", MODE_PRIVATE).getLong("signs", 0L)
        set(value) = getSharedPreferences("sample", MODE_PRIVATE).edit().putLong("signs", value).apply()

    private companion object {
        val SIGNS = listOf("禁止吸烟", "积水潭站出口", "葱爆羊肉", "酸辣土豆丝", "請勿觸摸", "消防通道")
    }
}
