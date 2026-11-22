// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Space sample: space-bar taps in a reservoir of their own, exported as sample_space. */
class SpaceSampleTest {
    private val week = 202647

    private fun spaceTap(i: Int, dxP: Float = 0f, dyP: Float = 0f, pressed: Int = Keys.SPACE): Tap =
        TestKb.tap(Keys.SPACE, 1000L + i * 500L, dxP, dyP, pressed)

    @Test fun registeredSpaceTapsGoToTheSpaceSampleWithOffsetsFromTheBarCentre() {
        val s = StatsStore(Random(1))
        s.addSpecialTap(spaceTap(0, 1.5f, -0.4f), week, true)
        assertEquals(0, s.sample.size); assertEquals(1, s.sampleSpace.size); assertEquals(1L, s.sampleSpaceSeen)
        val r = s.sampleSpace.single()
        assertEquals(Keys.SPACE, r.target); assertEquals(Keys.SPACE, r.pressed); assertEquals(Tier.PLAIN.ordinal, r.tier)
        assertEquals(150, r.dx100); assertEquals(-40, r.dy100)
        // a tap 2.4 P from the centre is in the sample, one beyond 2.5 P is not (as for the cells)
        s.addSpecialTap(spaceTap(1, 2.4f, 0f), week, true); s.addSpecialTap(spaceTap(2, 2.6f, 0f), week, true)
        assertEquals(2, s.sampleSpace.size)
        assertEquals(240, s.sampleSpace.maxOf { it.dx100 })
        // no sample when the setting is off, and the other special keys never go in
        s.addSpecialTap(spaceTap(3), week, false); s.addSpecialTap(TestKb.tap(Keys.COMMA, 9000), week, true)
        assertEquals(2, s.sampleSpace.size); assertEquals(0, s.sample.size)
    }

    @Test fun missedSpaceLabelsGoToTheSpaceSampleAndTheLettersToTheMainOne() {
        val s = StatsStore(Random(1))
        val taps = "hellobworld".mapIndexed { i, c -> TestKb.tap(c.code, 1000L + i * 200L) }
        s.addWord(Labeller.typed(taps, "hello world", true), week, true)
        assertEquals(10, s.sample.size); assertEquals(1, s.sampleSpace.size)
        val r = s.sampleSpace.single()
        assertEquals(Keys.SPACE, r.target); assertEquals('b'.code, r.pressed); assertEquals(Tier.AUTO.ordinal, r.tier)
        // the b key is one row above the bar and 1 P right of the bar's centre... of b's own x: b is at 6 P, the bar's centre at 5 P
        assertEquals(100, r.dx100); assertEquals(Math.round(-100.0 * TestKb.ROW_H / TestKb.P).toInt(), r.dy100)
    }

    @Test fun theReservoirKeepsAtMost4000RowsAndCountsWhatItSaw() {
        val s = StatsStore(Random(3))
        for (i in 0 until 10_000) s.addSpecialTap(spaceTap(i, (i % 200 - 100) / 50f), week, true)
        assertEquals(StatsStore.SPACE_SAMPLE_CAP, s.sampleSpace.size); assertEquals(10_000L, s.sampleSpaceSeen)
        assertEquals(0, s.sample.size); assertEquals(0L, s.sampleSeen)
        // uniform: the kept rows come from the whole run, not from its start or its end (dx cycles with i, so look at the variety)
        assertTrue(s.sampleSpace.map { it.dx100 }.toSet().size > 150)
    }

    @Test fun theSpaceSampleRoundTripsThroughTheExportAndIsItsOwnList() {
        val s = StatsStore(Random(4))
        for (i in 0 until 50) s.addSpecialTap(spaceTap(i, i / 30f, -0.3f), week, true)
        s.addWord(Labeller.typed("hellobworld".mapIndexed { i, c -> TestKb.tap(c.code, 1000L + i * 200L) }, "hello world", true), week, true)
        val d = CollectData(s, TimingLog { 20779L }, TuningLog { 20779L })
        val text = CollectCodec.toText(d)
        assertTrue(text.contains("\"sample_space\":{\"seen\":51,"))
        val back = CollectCodec.fromText(text, { 20779L })
        assertEquals(text, CollectCodec.toText(back))
        assertEquals(51L, back.stats.sampleSpaceSeen); assertEquals(51, back.stats.sampleSpace.size)
        assertEquals(s.sampleSpace, back.stats.sampleSpace); assertEquals(s.sample, back.stats.sample)
        // the key table of the export names the keys of the rows (space is 32)
        assertTrue(text.contains("\"32\":\"space\""))
        // a document without the list (an older export) loads with an empty one
        val old = text.replace(Regex(",\"sample_space\":\\{[^}]*\\}\\}?"), "")
        assertFalse(old.contains("sample_space"))
    }

    @Test fun mergeKeepsTheSpaceSampleAtTheCapWeightedBySeenTaps() {
        val big = StatsStore(Random(1)); val small = StatsStore(Random(2))
        for (i in 0 until 9_000) big.addSpecialTap(spaceTap(i), week, true)
        for (i in 0 until 3_000) small.addSpecialTap(spaceTap(i, 1f), week, true)
        big.merge(small)
        assertEquals(StatsStore.SPACE_SAMPLE_CAP, big.sampleSpace.size); assertEquals(12_000L, big.sampleSpaceSeen)
        // about a quarter of the rows are from the small side
        val fromSmall = big.sampleSpace.count { it.dx100 == 100 }
        assertTrue(fromSmall in 800..1200, "from the small side: $fromSmall")
        val snap = big.snapshot()
        assertEquals(big.sampleSpace, snap.sampleSpace); assertEquals(12_000L, snap.sampleSpaceSeen)
        big.clear(); assertTrue(big.sampleSpace.isEmpty() && big.sampleSpaceSeen == 0L && big.isEmpty())
    }

    @Test fun aSpaceTheEdgeGainedIsOnlyARowOfTheSpaceSample() {
        val r = Rig()
        val t = TestKb.tap(Keys.SPACE, 1000, 0f, -0.7f); t.engineGained = true
        r.c.onTap(t)
        assertEquals(0, r.store.cells.size)
        assertEquals(1, r.store.sampleSpace.size); assertEquals(-70, r.store.sampleSpace.single().dy100)
        // an ordinary Space tap is both a cell and a row; with the tap sample switched off it is only a cell
        r.c.eventDone(); r.tapKey(Keys.SPACE)
        assertEquals(1, r.store.cells.size); assertEquals(2, r.store.sampleSpace.size)
        r.config.tapSample = false; r.tapKey(Keys.SPACE)
        assertEquals(2, r.store.sampleSpace.size)
    }
}
