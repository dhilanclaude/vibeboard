// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The statistics store is bounded (docs/engine-decoder.md, "Bounds of the statistics file"): every member has a cap or is folded. This simulates years of use and many hours of typing in
 * one week and asserts the size of the stored document stays under its cap; the totals that the learners and the analyses read are the same before and after the fold.
 */
class StatsBoundsTest {
    private fun nextWeek(w: Int) = if (w % 100 >= 52) (w / 100 + 1) * 100 + 1 else w + 1
    private fun addEvent(tuning: TuningLog, i: Int) {
        val id = tuning.begin(0, 3 + i % 6, List(10) { TuningCandidate(100 + it + i % 13, 1, it, 5, 1, false, if (it == 0) Float.NEGATIVE_INFINITY else -1.5f - (i % 17) * 0.25f, null, if (it == 1) 3 else null) })
        tuning.finish(id, TuningOutcome(i % 10, 0, false, stageMs = listOf("suggest" to 1.5f + (i % 5))))
    }
    private fun newData() = CollectData(StatsStore(java.util.Random(1)), TimingLog { 20779L }, TuningLog { 20779L })
    private fun cellN(s: StatsStore) = s.cells.values.sumOf { it.v[TouchCell.N] }
    private fun weeksOf(s: StatsStore) = (s.cells.keys.map { it.week } + s.confusion.keys.map { it.week } + s.race.keys.map { it.week } + s.edge.keys.map { it.week }).toSet()

    /** the cap of the stored document (gzip): 20,000 + 4,000 sampled taps, 5,000 word events and 2,000 timing events (about 2 MB when full) plus 27 weeks of touch sums and counters */
    private val DOC_CAP = 6_000_000

    @Test fun yearsOfUseStayUnderTheCapAndTheWeeksFold() {
        val d = newData(); val gen = SyntheticTyper(3)
        var week = 202601; var ev = 0
        val sizes = LinkedHashMap<Int, Int>()
        for (i in 1..156) {                                           // three years, one simulated week at a time
            repeat(300) { gen.typeWord(d.stats, week) }
            repeat(300) { addEvent(d.tuning, ev++) }
            repeat(100) { d.timing.record("suggest", 1.2f + it % 7 * 0.1f, 3) }
            for (n in 0 until 1000) d.stats.count(week, "c.$n")
            if (i % 10 == 0) for (n in 0 until 22) d.stats.count(week, "cpu.m.${100 + i}.t4.w1.n$n")   // a new build: its own counters
            if (i in setOf(13, 26, 52, 104, 156)) sizes[i] = CollectCodec.toGzip(d).size
            week = nextWeek(week)
        }
        println("BOUNDS gzip document after N weeks: $sizes; weeks with touch rows: ${weeksOf(d.stats).size}")
        assertTrue(weeksOf(d.stats).size <= StatsStore.COUNTER_WEEKS + 2, "weeks kept one by one: ${weeksOf(d.stats).size}")
        assertTrue(d.stats.counterCopy().keys.map { it.week }.toSet().size <= StatsStore.COUNTER_WEEKS + 2)
        assertTrue(sizes.values.all { it < DOC_CAP }, "under the cap of $DOC_CAP: $sizes")
        assertTrue(sizes[156]!! < sizes[52]!! * 12 / 10, "after the first year it does not grow: $sizes")
    }

    @Test fun manyHoursOfTypingInOneWeekFillTheCapsAndStop() {
        val d = newData(); val gen = SyntheticTyper(4)
        val week = 202650; var ev = 0
        val sizes = LinkedHashMap<Int, Int>()
        for (words in 1..60_000) {                                    // about 33 hours of typing at 30 words a minute
            gen.typeWord(d.stats, week)
            addEvent(d.tuning, ev++)
            if (words % 5 == 0) d.timing.record("suggest", 1.5f, 3)
            if (words in setOf(2_000, 6_000, 12_000, 30_000, 60_000)) sizes[words] = CollectCodec.toGzip(d).size
        }
        println("BOUNDS gzip document after N words in one week: $sizes; sample rows ${d.stats.sample.size}, space rows ${d.stats.sampleSpace.size}, events ${d.tuning.ring.size()}, timing ${d.timing.ring.size()}")
        assertTrue(d.stats.sample.size <= StatsStore.SAMPLE_CAP && d.stats.sampleSpace.size <= StatsStore.SPACE_SAMPLE_CAP)
        assertTrue(d.tuning.ring.size() <= TuningLog.RING_CAPACITY && d.timing.ring.size() <= TimingLog.RING_CAPACITY)
        assertTrue(sizes.values.all { it < DOC_CAP }, "under the cap of $DOC_CAP: $sizes")
        assertTrue(sizes[60_000]!! < sizes[30_000]!! * 11 / 10, "once the reservoir and the rings are full it stops: $sizes")
    }

    @Test fun foldingKeepsEveryTotal() {
        val d = newData(); val gen = SyntheticTyper(5)
        var week = 202601
        val st = d.stats
        repeat(60) { repeat(50) { gen.typeWord(st, week) }; st.count(week, "x"); week = nextWeek(week) }
        val nBefore = cellN(st); val confBefore = st.confusion.values.sum(); val raceBefore = st.race.values.sum()
        val xBefore = st.counterTotal("x")
        assertTrue(weeksOf(st).size > 30)
        st.foldCounters()
        assertEquals(nBefore, cellN(st), "touch cell taps"); assertEquals(confBefore, st.confusion.values.sum()); assertEquals(raceBefore, st.race.values.sum())
        assertEquals(xBefore, st.counterTotal("x"))
        assertTrue(weeksOf(st).size <= StatsStore.COUNTER_WEEKS + 2, "${weeksOf(st).size}")
        assertTrue(StatsStore.OLDER_WEEK in weeksOf(st))
        val rows = st.cells.size
        st.foldCounters(); assertEquals(rows, st.cells.size, "idempotent")
    }
}
