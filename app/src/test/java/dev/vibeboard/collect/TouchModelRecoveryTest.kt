// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Types 150k synthetic taps with a known touch model through the whole labelling and statistics path and recovers it from the sums. */
class TouchModelRecoveryTest {
    private val week = 202647
    private val gen = SyntheticTyper(7)
    private val store = StatsStore(java.util.Random(1)).also { s ->
        while (gen.totalTaps < 150_000) gen.typeWord(s, week)
    }

    private fun cellsWhere(f: (CellKey) -> Boolean) = store.cells.filter { f(it.key) }

    @Test fun cellCountsMatchTheIndependentlyComputedContextAndSpeedBins() {
        val got = HashMap<Triple<Int, Int, Int>, Int>()
        for ((k, c) in store.cells) got.merge(Triple(k.target, k.ctx.ordinal, k.speed), (c.n + c.far).toInt(), Int::plus)
        assertEquals(gen.expected, got)
        assertEquals(gen.totalTaps, got.values.sum())
    }

    @Test fun onlyPlainTierAndOneProfile() {
        assertTrue(store.cells.keys.all { it.tier == Tier.PLAIN && it.profile == 0 && it.week == week })
        assertEquals(1, store.profiles.size)
    }

    @Test fun slopeAIsRecoveredFromTheSums() {
        val cells = cellsWhere { it.ctx != Ctx.FIRST }.values.toList()
        val fit = assertNotNull(TouchFit.regression(cells))
        println("RECOVERY A true=${gen.a.toList()} fitted=${fit.a.map { "%.4f".format(it) }} n=${fit.n}")
        for (i in 0..3) assertTrue(abs(fit.a[i] - gen.a[i]) < 0.002, "a[$i] = ${fit.a[i]} vs ${gen.a[i]}")
    }

    @Test fun perKeyOffsetsAreRecovered() {
        val cells = cellsWhere { it.ctx != Ctx.FIRST }
        val keys = cells.keys.toList(); val list = keys.map { cells[it]!! }
        val fit = assertNotNull(TouchFit.regression(list))
        var checked = 0
        for ((i, k) in keys.withIndex()) {
            if (list[i].nm < 300) continue
            checked++
            assertTrue(abs(fit.intercepts[i][0] - gen.bx[k.target]!!) < 0.02, "bx of ${Keys.name(k.target)}")
            assertTrue(abs(fit.intercepts[i][1] - gen.by[k.target]!!) < 0.02, "by of ${Keys.name(k.target)}")
        }
        assertTrue(checked > 50, "only $checked cells checked")
        // the first-tap cells have no m: their mean is the offset
        val first = cellsWhere { it.ctx == Ctx.FIRST }.entries.filter { it.value.n > 200 }
        assertTrue(first.isNotEmpty())
        for ((k, c) in first) {
            val sp = TouchFit.spread(listOf(c))
            assertTrue(abs(sp.means[0][0] - gen.bx[k.target]!!) < 0.02)
        }
    }

    @Test fun spreadGrowsWithSpeedAsGenerated() {
        for (bin in 0..4) {
            val cells = cellsWhere { it.ctx != Ctx.FIRST && it.speed == bin }.values.toList()
            val fit = assertNotNull(TouchFit.regression(cells))
            val sx = sqrt(fit.residualCov[0]); val sy = sqrt(fit.residualCov[1])
            val s = gen.sigmaBySpeed[bin]
            println("RECOVERY sigma bin $bin true=$s fitted x=${"%.4f".format(sx)} y=${"%.4f".format(sy)} cov_xy=${"%.5f".format(fit.residualCov[2])} n=${fit.n}")
            assertTrue(abs(sx - s) / s < 0.05, "bin $bin: sigma x $sx vs $s")
            assertTrue(abs(sy - s) / s < 0.05, "bin $bin: sigma y $sy vs $s")
            assertTrue(abs(fit.residualCov[2]) < 0.1 * s * s, "bin $bin: covariance should vanish")
            // slope is the same in every speed bin
            for (i in 0..3) assertTrue(abs(fit.a[i] - gen.a[i]) < 0.01, "bin $bin a[$i] = ${fit.a[i]}")
        }
    }

    @Test fun withoutMTheModelIsNotMistakenForOffset() {
        // pooled spread of same-side taps is larger than the residual of the regression: m explains something
        val cells = cellsWhere { it.ctx == Ctx.SAME && it.speed == 2 }.values.toList()
        val fit = assertNotNull(TouchFit.regression(cells))
        val sp = TouchFit.spread(cells)
        assertTrue(sp.cov[0] > fit.residualCov[0])
    }

    @Test fun specialKeysAreRecordedAsPlainWithTheirOwnCells() {
        val comma = cellsWhere { it.target == Keys.COMMA }
        val period = cellsWhere { it.target == Keys.PERIOD }
        assertTrue(comma.isNotEmpty() && period.isNotEmpty())
        assertEquals(0, store.confusion.size)
    }

    @Test fun sampleIsAUniformReservoirOfAtMost20000Taps() {
        assertEquals(StatsStore.SAMPLE_CAP, store.sample.size)
        assertTrue(store.sampleSeen > 100_000)
        // order carries no sequence: the fraction of the first half of the sample drawn from the early or late part is not testable,
        // but the profile of dx must match the population mean
        val mean = store.sample.map { it.dx100 }.average() / 100
        val pop = store.cells.values.sumOf { it.v[TouchCell.SDX] } / store.cells.values.sumOf { it.n }
        assertTrue(abs(mean - pop) < 0.01)
        assertTrue(store.sample.all { it.tier == Tier.PLAIN.ordinal && it.pos in 0..2 && it.lenClass in 0..2 })
    }
}
