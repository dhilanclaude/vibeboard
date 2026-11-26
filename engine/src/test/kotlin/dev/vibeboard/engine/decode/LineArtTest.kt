// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LineArtTest {
    @Test fun pointsOnAStraightLineGiveAStraightCurve() {
        val xs = floatArrayOf(0f, 10f, 40f, 100f); val ys = floatArrayOf(0f, 5f, 20f, 50f)
        val c = LineArt.curve(xs, ys, 4)
        assertEquals(2 + 6 * 3, c.size)
        for (k in 0 until c.size / 2) assertTrue(abs(c[2 * k + 1] - c[2 * k] / 2) < 1e-3f, "control point $k off the line")
    }

    @Test fun aCornerStaysACorner() {
        val xs = floatArrayOf(0f, 50f, 50f); val ys = floatArrayOf(0f, 0f, 50f)
        val c = LineArt.curve(xs, ys, 3)
        // the handles next to the corner follow their own segments: the second segment's first handle goes straight down, the first segment's second handle is on y = 0
        assertEquals(0f, c[2 + 3], 1e-4f); assertEquals(50f, c[2 + 6 + 0], 1e-4f)
    }

    @Test fun aGentleBendIsSmooth() {
        val xs = floatArrayOf(0f, 30f, 60f); val ys = floatArrayOf(0f, 3f, 12f)
        val c = LineArt.curve(xs, ys, 3)
        val inX = c[2 + 4] - c[2 + 2]; val inY = c[2 + 5] - c[2 + 3]   // c2 -> p1 of segment 0 (incoming tangent at p1)
        val outX = c[2 + 6 + 0] - c[2 + 4]; val outY = c[2 + 6 + 1] - c[2 + 5]   // p1 -> c1 of segment 1
        assertEquals(0f, inX * outY - inY * outX, 1e-2f)
    }

    @Test fun blendMovesLinesBetweenTheirTwoPositions() {
        fun mk(y: Float) = RegionBorders(100, 100, listOf(RegionBorders.Line(1, 2, floatArrayOf(0f, 100f), floatArrayOf(y, y))), emptyList(), 0, true)
        val a = mk(10f); val b = mk(30f)
        val half = LineArt.blend(a, b, 0.5f)
        assertEquals(1, half.size)
        for (k in half[0].second.indices) assertEquals(20f, half[0].second[k], 1e-3f)
        val end = LineArt.blend(a, b, 1f)
        assertEquals(30f, end[0].second[0], 1e-3f)
        val far = LineArt.blend(a, mk(95f), 0.5f)   // too far to be the same line: drawn as it is
        assertEquals(95f, far[0].second[0], 1e-3f)
        assertTrue(hypot(1.0, 1.0) > 0)
    }
}
