package com.hanzidictionary.app.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.MetricAffectingSpan
import android.util.DisplayMetrics
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.hanzidictionary.app.HanziApp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.ui.CjkTypeface
import com.hanzidictionary.app.ui.GlyphOutline
import com.hanzidictionary.app.ui.drawOn
import com.hanzidictionary.app.ui.isHan
import com.hanzidictionary.app.ui.isSingleHan
import com.hanzidictionary.core.glyphIdOfChar
import kotlin.math.ceil
import kotlin.math.min

/**
 * Draws the widget's and the reminder's text in the app's own faces, and their characters from
 * brush strokes. Both are RemoteViews, whose TextViews only get system fonts.
 *
 * The bitmaps are **alpha masks** (`ALPHA_8`) tinted by their ImageView from the `nudge_*`
 * colours: a quarter of the bytes of colour bitmaps (every bitmap is parcelled through the
 * binder, which caps out around 1 MB) and one bitmap serves either theme. For the same budget
 * they're drawn at no more than [MAX_SCALE]x and tagged with that density, so they still lay out
 * at their dp size on denser screens.
 */
internal class CardArt(private val context: Context) {
    enum class Face { HEADING, SANS, SANS_BOLD }

    private val metrics = context.resources.displayMetrics
    private val scale = min(metrics.density, MAX_SCALE)
    private val fontScale = context.resources.configuration.fontScale

    fun line(text: String, face: Face, sizeSp: Float, maxWidthDp: Float): Bitmap =
        paragraph(text, face, sizeSp, maxWidthDp, maxLines = 1)

    /** [text] whole on one line, drawn down to three fifths of [sizeSp] to fit before any is cut. */
    fun fittedLine(text: String, face: Face, sizeSp: Float, maxWidthDp: Float): Bitmap {
        val paint = TextPaint().apply {
            typeface = typeface(context, face)
            textSize = sizeSp * fontScale * scale
        }
        val fit = (maxWidthDp * scale - 1f) / paint.measureText(text)
        return line(text, face, sizeSp * fit.coerceIn(0.6f, 1f), maxWidthDp)
    }

    /** [text] wrapped to [maxWidthDp] over at most [maxLines] lines, the last one ellipsized. */
    fun paragraph(text: String, face: Face, sizeSp: Float, maxWidthDp: Float, maxLines: Int): Bitmap {
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            typeface = typeface(context, face)
            textSize = sizeSp * fontScale * scale
            if (face == Face.SANS_BOLD) fontVariationSettings = "'wght' 700"
        }
        val limit = ceil(maxWidthDp * scale).toInt().coerceAtLeast(1)
        val spans = SpannableString(text)
        var at = 0
        while (at < text.length) {
            val end = at + Character.charCount(text.codePointAt(at))
            if (isHan(text.substring(at, end))) spans.setSpan(HanSpan(CjkTypeface.get(context)), at, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = end
        }
        val layout = StaticLayout.Builder.obtain(spans, 0, spans.length, paint, limit)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
        val width = (0 until layout.lineCount).maxOf { layout.getLineRight(it) }
        return bitmap(ceil(width), layout.height.toFloat()) { layout.draw(it) }
    }

    /**
     * [text] as large as fits a [boxWidthDp] x [boxHeightDp] box: one character from its brush
     * strokes, anything longer in the Chinese face.
     */
    fun glyph(text: String, boxWidthDp: Float, boxHeightDp: Float): Bitmap {
        val outline = outlineOf(text)
        if (outline != null) {
            val side = min(boxWidthDp, boxHeightDp) * scale
            return bitmap(side, side) { outline.drawOn(it, side, Color.BLACK, Color.BLACK) }
        }
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            typeface = CjkTypeface.get(context)
            textSize = boxHeightDp * scale / EM_BOX
        }
        val width = paint.measureText(text)
        if (width > boxWidthDp * scale) paint.textSize *= boxWidthDp * scale / width
        val size = paint.textSize
        return bitmap(paint.measureText(text), size * EM_BOX) { it.drawText(text, 0f, size * EM_BASELINE, paint) }
    }

    /** The strokes of [text]'s meaning part alone, to lay in red over [glyph] at the same size. */
    fun meaningOver(text: String, boxWidthDp: Float, boxHeightDp: Float): Bitmap? {
        val outline = outlineOf(text)?.takeIf { it.hasMeaning } ?: return null
        val side = min(boxWidthDp, boxHeightDp) * scale
        return bitmap(side, side) { outline.drawOn(it, side, Color.TRANSPARENT, Color.BLACK) }
    }

    private fun outlineOf(text: String): GlyphOutline? = text.takeIf(::isSingleHan)?.let { char ->
        runCatching { (context.applicationContext as HanziApp).repository.brushStrokes(glyphIdOfChar(char)) }.getOrNull()?.let(::GlyphOutline)
    }

    private fun bitmap(width: Float, height: Float, draw: (Canvas) -> Unit): Bitmap {
        val bitmap = Bitmap.createBitmap(ceil(width).toInt().coerceAtLeast(1), ceil(height).toInt().coerceAtLeast(1), Bitmap.Config.ALPHA_8)
        bitmap.density = (DisplayMetrics.DENSITY_DEFAULT * scale).toInt()
        draw(Canvas(bitmap))
        return bitmap
    }

    private class HanSpan(private val face: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(paint: TextPaint) = updateMeasureState(paint)
        override fun updateMeasureState(paint: TextPaint) {
            paint.typeface = face
        }
    }

    companion object {
        /** Ceiling on render density; see the class note on the binder budget. */
        private const val MAX_SCALE = 2f

        /** Bitmap height per em, and where the baseline sits in it: room for an ideograph's
         * full em (≈0.88 above the baseline, ≈0.12 below) plus a little air. */
        private const val EM_BOX = 1.15f
        private const val EM_BASELINE = 0.95f

        // Loaded once per process: the receiver re-posts on every grade.
        private val typefaces = HashMap<Face, Typeface>()

        @Synchronized
        private fun typeface(context: Context, face: Face): Typeface = typefaces.getOrPut(face) {
            when (face) {
                Face.HEADING -> ResourcesCompat.getFont(context, R.font.piazzolla_semibold)
                Face.SANS, Face.SANS_BOLD -> ResourcesCompat.getFont(context, R.font.instrument_sans)
            } ?: Typeface.DEFAULT
        }
    }
}

/** Puts [bitmap] in [viewId] tinted with the [color] token, with [description] for TalkBack. */
internal fun RemoteViews.setArt(
    context: Context,
    viewId: Int,
    bitmap: Bitmap,
    @ColorRes color: Int,
    description: String? = null,
) {
    setImageViewBitmap(viewId, bitmap)
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        // Both modes' colours, chosen by SystemUI at inflation. A single int baked in at post
        // time kept the old mode's ink after a scheduled light/dark switch re-inflated the
        // reminder over the new mode's card colour — dark ink on a dark card, unreadable until
        // the next re-post. The backgrounds already follow the mode (they are resources).
        setColorInt(viewId, "setColorFilter", modeColor(context, color, night = false), modeColor(context, color, night = true))
    } else {
        setInt(viewId, "setColorFilter", ContextCompat.getColor(context, color))
    }
    if (description != null) setContentDescription(viewId, description)
}

/** [color] as it resolves in light or dark mode, whatever mode the device is in now. */
private fun modeColor(context: Context, @ColorRes color: Int, night: Boolean): Int {
    val config = android.content.res.Configuration(context.resources.configuration).apply {
        uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
            (if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO)
    }
    return ContextCompat.getColor(context.createConfigurationContext(config), color)
}
