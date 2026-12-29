package com.hanzidictionary.app.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.hanzidictionary.core.BrushStroke
import com.hanzidictionary.core.HanziRepository
import com.hanzidictionary.core.StrokeSegment.Command
import com.hanzidictionary.core.glyphIdOfChar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val BOX = 1024f
private const val TOP = 900f

/** One character's brush strokes as paths in makemeahanzi's 1024 box, y still pointing up. */
class GlyphOutline(strokes: List<BrushStroke>) {
    private class Stroke(val path: Path, val meaning: Boolean)

    private val strokes = strokes.map { Stroke(it.toPath(), it.meaning) }

    val hasMeaning = this.strokes.any { it.meaning }

    fun forEachStroke(draw: (path: Path, meaning: Boolean) -> Unit) = strokes.forEach { draw(it.path, it.meaning) }

    private fun BrushStroke.toPath() = Path().apply {
        for (segment in segments) {
            val p = segment.points
            fun x(i: Int) = p[i * 2].toFloat()
            fun y(i: Int) = p[i * 2 + 1].toFloat()
            when (segment.command) {
                Command.MOVE -> moveTo(x(0), y(0))
                Command.LINE -> lineTo(x(0), y(0))
                Command.QUAD -> quadraticBezierTo(x(0), y(0), x(1), y(1))
                Command.CUBIC -> cubicTo(x(0), y(0), x(1), y(1), x(2), y(2))
            }
        }
        close()
    }
}

/** Outlines read from the pack, kept so a card that flips or scrolls back draws at once. */
class OutlineStore(private val repository: HanziRepository) {
    private class Entry(val outline: GlyphOutline?)

    private val cache = LruCache<String, Entry>(400)

    fun isLoaded(char: String) = cache.get(char) != null

    fun cached(char: String): GlyphOutline? = cache.get(char)?.outline

    fun load(char: String): GlyphOutline? {
        cache.get(char)?.let { return it.outline }
        val outline = runCatching { repository.brushStrokes(glyphIdOfChar(char)) }.getOrNull()?.let(::GlyphOutline)
        cache.put(char, Entry(outline))
        return outline
    }
}

val LocalOutlines = staticCompositionLocalOf<OutlineStore> { error("no outline store") }

/**
 * A single character drawn from its brush strokes, or set in the font when the pack has none.
 * With [parts], the strokes that carry the meaning are red and the rest are [color].
 */
@Composable
fun BrushGlyph(
    char: String,
    size: Dp,
    modifier: Modifier = Modifier,
    parts: Boolean = false,
    color: Color = Ink.colors.ink,
) {
    val store = LocalOutlines.current
    var loaded by remember(store, char) { mutableStateOf(store.isLoaded(char)) }
    LaunchedEffect(store, char) {
        if (!loaded) withContext(Dispatchers.IO) { store.load(char) }
        loaded = true
    }
    val drawn = if (loaded) store.cached(char) else null
    val meaning = Ink.colors.meaning
    Box(modifier.size(size).semantics { contentDescription = char }, contentAlignment = Alignment.Center) {
        when {
            drawn != null -> Canvas(Modifier.size(size)) {
                val unit = this.size.minDimension / BOX
                scale(unit, -unit, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                    translate(top = -TOP) {
                        drawn.forEachStroke { path, isMeaning -> drawPath(path, if (parts && isMeaning) meaning else color) }
                    }
                }
            }
            loaded -> {
                val fontSize = with(LocalDensity.current) { (size * 0.86f).toSp() }
                Text(char, fontFamily = LocalCjk.current, fontSize = fontSize, lineHeight = fontSize, color = color, softWrap = false)
            }
        }
    }
}

/** The same drawing on an Android canvas, for the widget and the reminder. */
fun GlyphOutline.drawOn(canvas: Canvas, size: Float, ink: Int, meaning: Int) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    canvas.save()
    canvas.scale(size / BOX, -size / BOX)
    canvas.translate(0f, -TOP)
    forEachStroke { path, isMeaning ->
        paint.color = if (isMeaning) meaning else ink
        canvas.drawPath(path.asAndroidPath(), paint)
    }
    canvas.restore()
}
