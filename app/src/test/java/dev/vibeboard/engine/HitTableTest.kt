// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TestKb
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HitTableTest {
    // three keys in a row, 100 px wide, 100 px high: a at 0..100, b at 100..200, c at 200..300 (c has a gap of 20 px to b)
    private fun rects(offsetB: Int = 0) = listOf(intArrayOf(0, 0, 100, 100), intArrayOf(100 + offsetB, 0, 200 + offsetB, 100), intArrayOf(220, 0, 320, 100))
    private val codes = intArrayOf('a'.code, 'b'.code, 'c'.code)

    @Test fun insideOneRectangleThePointGoesToThatKey() {
        val t = HitTable.of(rects(), codes)
        assertEquals(0, t.detect(10, 50)); assertEquals(1, t.detect(150, 99)); assertEquals(2, t.detect(300, 0))
    }

    @Test fun inSeveralRectanglesTheNearestCentreWins() {
        val t = HitTable.of(rects(offsetB = -30), codes)               // b is now 70..170 and overlaps a at 70..100; centres a 49.5, b 119.5
        assertEquals(0, t.detect(80, 50))                              // 30 px from a's centre, 40 from b's
        assertEquals(1, t.detect(95, 50))                              // 45 from a's, 25 from b's
        assertEquals(1, t.detect(99, 50))
    }

    @Test fun inNoRectangleTheNearestRectangleWins() {
        val t = HitTable.of(rects(), codes)
        assertEquals(1, t.detect(205, 50))                             // 5 px from b, 15 px from c
        assertEquals(2, t.detect(214, 50))                             // 15 px from b, 6 from c
        assertEquals(0, t.detect(50, 300))                             // far below: the nearest is a
    }

    @Test fun equalDistancesGoToTheHigherCodeLikeTheStockDetection() {
        val same = intArrayOf(0, 0, 100, 100)
        assertEquals(1, HitTable.of(listOf(same, same), intArrayOf('a'.code, 'b'.code)).detect(50, 50))
        assertEquals(0, HitTable.of(listOf(same, same), intArrayOf('b'.code, 'a'.code)).detect(50, 50))
    }

    // ---- better than the printed cells: taps drawn around known per-key offsets

    private val letters = "qwertyuiopasdfghjklzxcvbnm"

    /** the learned landing offsets of the user in the issue: dy per row for the left / right thumb, in key widths, and spreads */
    private fun landing(code: Int): Pair<Double, Double> {
        val row = when (code.toChar()) { in "qwertyuiop" -> 0; in "asdfghjkl" -> 1; else -> 2 }
        val left = TestKb.cx(code) < TestKb.WIDTH / 2f
        val dy = if (left) listOf(-0.14, -0.36, -0.41)[row] else listOf(0.17, -0.07, -0.19)[row]
        val dx = if (left) 0.0 else -0.10
        return dx * TestKb.P to dy * TestKb.P
    }

    private fun sigma(code: Int) = (if (TestKb.cx(code) < TestKb.WIDTH / 2f) 0.21 else 0.29) * TestKb.P

    private fun cellTable(offsets: (Int) -> Pair<Float, Float>): HitTable {
        val rs = ArrayList<IntArray>(); val cs = IntArray(letters.length)
        letters.forEachIndexed { i, ch ->
            val (ox, oy) = offsets(ch.code)
            val cx = TestKb.cx(ch.code) + ox; val cy = TestKb.cy(ch.code) + oy
            rs.add(intArrayOf(Math.round(cx - TestKb.P / 2), Math.round(cy - TestKb.ROW_H / 2), Math.round(cx + TestKb.P / 2), Math.round(cy + TestKb.ROW_H / 2)))
            cs[i] = ch.code
        }
        return HitTable.of(rs, cs)
    }

    private class Sample(val code: Int, val x: Int, val y: Int)

    private fun taps(random: Random, perKey: Int): List<Sample> = letters.flatMap { ch ->
        val (ox, oy) = landing(ch.code); val s = sigma(ch.code)
        List(perKey) { Sample(ch.code, Math.round(TestKb.cx(ch.code) + ox + random.nextGaussian() * s).toInt(), Math.round(TestKb.cy(ch.code) + oy + random.nextGaussian() * s).toInt()) }
    }

    private fun wrongPerThousand(table: HitTable, test: List<Sample>): Double =
        1000.0 * test.count { val i = table.detect(it.x, it.y); i < 0 || letters[i].code != it.code } / test.size

    @Test fun learnedOffsetsClassifyHeldOutTapsBetterThanThePrintedCells() {
        val random = Random(11)
        val g = testGeometry()
        // train: 60 taps per key go through the statistics and the builder
        val stats = StatsStore()
        for (s in taps(random, 60)) dev.vibeboard.engine.feed(stats, g, s.code, s.x - g.centreX(s.code), s.y - g.centreY(s.code), 1)
        val learned = OffsetBuilder.build(stats, g)
        val test = taps(random, 100)
        val stock = wrongPerThousand(cellTable { 0f to 0f }, test)
        val engine = wrongPerThousand(cellTable { learned[it]?.let { o -> o.x to o.y } ?: (0f to 0f) }, test)
        val perfect = wrongPerThousand(cellTable { landing(it).let { (x, y) -> x.toFloat() to y.toFloat() } }, test)
        println("HIT stock=$stock engine=$engine true-offsets=$perfect wrong letters per 1000 taps")
        assertTrue(engine < stock * 0.85, "engine $engine vs stock $stock")
        assertTrue(perfect <= engine + 8, "the true offsets are the best case: $perfect vs $engine")
    }

    @Test fun withoutAnySystematicOffsetTheEngineDoesNotMakeThingsWorse() {
        val random = Random(5)
        val g = testGeometry()
        val stats = StatsStore()
        val noise = { code: Int -> TestKb.P * 0.2 }
        fun draw(n: Int) = letters.flatMap { ch -> List(n) { Sample(ch.code, Math.round(TestKb.cx(ch.code) + random.nextGaussian() * noise(ch.code)).toInt(), Math.round(TestKb.cy(ch.code) + random.nextGaussian() * noise(ch.code)).toInt()) } }
        for (s in draw(60)) feed(stats, g, s.code, s.x - g.centreX(s.code), s.y - g.centreY(s.code), 1)
        val learned = OffsetBuilder.build(stats, g)
        val test = draw(100)
        val stock = wrongPerThousand(cellTable { 0f to 0f }, test)
        val engine = wrongPerThousand(cellTable { learned[it]?.let { o -> o.x to o.y } ?: (0f to 0f) }, test)
        println("HIT unbiased taps: stock=$stock engine=$engine")
        assertTrue(engine <= stock + 6, "engine $engine vs stock $stock")
    }
}
