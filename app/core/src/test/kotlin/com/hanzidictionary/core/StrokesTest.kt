package com.hanzidictionary.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class StrokesTest {
    /** outlines.encode_strokes(["M 10 -5 Q 12 0 9 3 L 10 300 Z", "M 1000 -100 C 1 2 3 4 5 6 Z"]) */
    private val encoded = "636163606214e164e1626563bac4c2c2c07c81ff38e359fe338c2c400000"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun readsWhatThePipelineWrites() {
        val strokes = decodeStrokes(encoded, meaningStrokes = 0b10)

        assertEquals(listOf(false, true), strokes.map { it.meaning })
        assertEquals(
            listOf(StrokeSegment.Command.MOVE, StrokeSegment.Command.QUAD, StrokeSegment.Command.LINE),
            strokes[0].segments.map { it.command },
        )
        assertContentEquals(intArrayOf(10, -5, 12, 0, 9, 3, 10, 300), strokes[0].points())
        assertContentEquals(intArrayOf(1000, -100, 1, 2, 3, 4, 5, 6), strokes[1].points())
    }

    private fun BrushStroke.points() = segments.flatMap { it.points.asList() }.toIntArray()
}
