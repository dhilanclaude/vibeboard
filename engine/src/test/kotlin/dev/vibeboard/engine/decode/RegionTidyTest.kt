// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [RegionTidy] on synthetic lines: an end in mid-air is joined to the line it belongs to or its stub is dropped; an end at the edge or the margin, a closed loop and a needle folded on itself stay. */
class RegionTidyTest {
    private fun line(a: Int, b: Int, vararg p: Float): RegionBorders.Line {
        val n = p.size / 2
        return RegionBorders.Line(a, b, FloatArray(n) { p[2 * it] }, FloatArray(n) { p[2 * it + 1] })
    }
    private fun borders(l: List<RegionBorders.Line>) = RegionBorders(400, 300, l, emptyList(), 0, true)
    private val noMargin = { _: Double, _: Double -> false }

    @Test fun anEndAFewPxShortOfAnotherLineIsJoinedToIt() {
        // a vertical border from edge to edge, one leaving it to the left edge, and one coming from the right edge that stops 5 px short of it
        val b = borders(listOf(line(1, 2, 100f, 3f, 100f, 297f), line(1, 3, 100f, 150f, 2f, 150f), line(2, 3, 398f, 150f, 105f, 150f)))
        val r = RegionTidy.tidy(b, 8.0, 40.0, noMargin)
        assertEquals(1, r.snapped); assertEquals(0, r.dropped); assertEquals(0, r.keptLong); assertEquals(3, r.borders.lines.size)
        val end = r.borders.lines[2]
        assertTrue(Math.abs(end.xs[end.size - 1] - 100f) < 0.01f && Math.abs(end.ys[end.size - 1] - 150f) < 0.01f, "the end now lies on the other line")
        val again = RegionTidy.tidy(r.borders, 8.0, 40.0, noMargin)
        assertEquals(0, again.snapped + again.dropped, "nothing more to do the second time")
    }

    @Test fun aShortStubFarFromEverythingIsDroppedAndALongOneKept() {
        val ring = listOf(line(1, 2, 50f, 50f, 350f, 50f), line(1, 2, 350f, 50f, 350f, 250f), line(1, 2, 350f, 250f, 50f, 250f), line(1, 2, 50f, 250f, 50f, 50f))
        val stub = line(3, 4, 200f, 100f, 200f, 120f)                         // 20 px long, 50 px from the nearest line
        val longer = line(5, 6, 120f, 100f, 120f, 190f)                        // 90 px, its ends 70 px from the nearest line
        val r = RegionTidy.tidy(borders(ring + stub + longer), 8.0, 40.0, noMargin)
        assertEquals(1, r.dropped); assertEquals(5, r.borders.lines.size); assertEquals(2, r.keptLong, "both ends of the long one stay in mid-air, counted")
    }

    @Test fun endsAtTheEdgeOfTheViewAndAtTheMarginStay() {
        val top = line(1, 2, 200f, 3f, 200f, 100f)             // starts 3 px from the top edge, its other end is in mid-air, 97 px long
        val low = line(1, 3, 100f, 200f, 100f, 260f)           // 60 px; its lower end is beside the "margin" (y > 255), its upper end is in mid-air
        val r = RegionTidy.tidy(borders(listOf(top, low)), 8.0, 80.0) { _, y -> y > 255.0 }
        assertEquals(0, r.snapped); assertEquals(1, r.dropped, "the short one is a stub, the long one is kept"); assertEquals(1, r.borders.lines.size); assertEquals(1, r.keptLong)
        val kept = RegionTidy.tidy(borders(listOf(low)), 8.0, 80.0) { _, _ -> true }
        assertEquals(0, kept.dropped + kept.snapped + kept.keptLong, "every end beside the margin: nothing to close")
    }

    @Test fun aClosedOutlineAndANeedleFoldedOnItselfAreLeftAlone() {
        val square = listOf(line(1, 2, 50f, 50f, 150f, 50f), line(1, 3, 150f, 50f, 150f, 150f), line(2, 3, 150f, 150f, 50f, 150f), line(1, 2, 50f, 150f, 50f, 50f))
        val needle = line(4, 5, 250f, 100f, 250f, 160f, 252f, 160f, 252f, 100f)    // out and back 2 px apart: its ends touch the far part of itself
        val all = square + needle
        val r = RegionTidy.tidy(borders(all), 8.0, 80.0, noMargin)
        assertEquals(0, r.snapped); assertEquals(0, r.dropped); assertEquals(0, r.keptLong)
        assertEquals(5, r.borders.lines.size)
        for ((i, l) in r.borders.lines.withIndex()) assertEquals(all[i].size, l.size, "line $i unchanged")
    }

    @Test fun endsThatMissEachOtherByAPxOrTwoMeetInAPoint() {
        // three borders of one junction whose ends the trace found 1 to 3 px apart, and a loop whose ends are 2 px apart
        val b = borders(listOf(line(1, 2, 100f, 150f, 2f, 150f), line(1, 3, 101.5f, 148f, 200f, 3f), line(2, 3, 101f, 152f, 200f, 297f),
            line(4, 5, 300f, 100f, 350f, 100f, 350f, 150f, 300f, 150f, 300f, 102f)))
        val r = RegionTidy.tidy(b, 8.0, 40.0, noMargin)
        assertEquals(0, r.snapped + r.dropped + r.keptLong)
        for (l in r.borders.lines.take(3)) {
            val left = l.a == 1 && l.b == 2
            val x = l.xs[0].toDouble(); val y = l.ys[0].toDouble()
            assertTrue(r.borders.lines.take(3).any { it !== l && it.dist2(x, y) < 0.26 }, "the end of ${l.a}|${l.b} lies on another line ($left)")
        }
        val loop = r.borders.lines[3]
        assertEquals(0.0, loop.dist2(300.0, 101.0), 1e-6, "the loop is closed")
    }
}
