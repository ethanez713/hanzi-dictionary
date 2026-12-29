package com.hanzidictionary.core

import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** One drawing step of a stroke's outline; [points] holds x, y pairs, the end point last. */
class StrokeSegment(val command: Command, val points: IntArray) {
    enum class Command(val pointCount: Int) { MOVE(1), LINE(1), QUAD(2), CUBIC(3) }
}

/** A closed brush-stroke outline in makemeahanzi's box: 1024 wide, y pointing up from -124 to 900.
 * [meaning] marks a stroke of the part that lends the character its meaning. */
class BrushStroke(val segments: List<StrokeSegment>, val meaning: Boolean)

/** Reads what the pipeline's outlines.encode_strokes wrote. */
fun decodeStrokes(encoded: ByteArray, meaningStrokes: Long): List<BrushStroke> {
    val raw = InflaterInputStream(encoded.inputStream(), Inflater(true)).readBytes()
    var at = 0
    fun number(): Int {
        var value = 0
        var shift = 0
        while (true) {
            val byte = raw[at++].toInt()
            value = value or ((byte and 0x7F) shl shift)
            if (byte and 0x80 == 0) return (value ushr 1) xor -(value and 1)
            shift += 7
        }
    }

    return List(number()) { stroke ->
        val commands = List(number()) { StrokeSegment.Command.entries[raw[at++].toInt()] }
        var x = 0
        var y = 0
        val segments = commands.map { command ->
            val points = IntArray(command.pointCount * 2)
            for (i in points.indices step 2) {
                x += number()
                y += number()
                points[i] = x
                points[i + 1] = y
            }
            StrokeSegment(command, points)
        }
        BrushStroke(segments, meaning = stroke < Long.SIZE_BITS && (meaningStrokes ushr stroke) and 1L == 1L)
    }
}
