// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyOffset
import dev.vibeboard.engine.OffsetTable
import dev.vibeboard.engine.decode.PostureLearned
import java.util.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Posture (docs/engine-decoder.md, "Posture"): what is stored, the Keep gate, the export, the erase, and the switch off. Synthetic taps only. */
class PostureStoreTest {
    private val week = 202647

    @AfterTest fun tidy() { Keep.setPrivate(false); VbPosture.live = false; VbPosture.forced = null; VbPosture.forget() }

    private fun labelled(stats: StatsStore, n: Int, post: FloatArray): List<Tap> {
        val gen = SyntheticTyper(7)
        val taps = ArrayList<Tap>()
        repeat(n) { i ->
            val code = gen.alphabet[i % gen.alphabet.length].code
            val t = gen.tap(code, 150)
            t.posture = post
            taps.add(t)
            stats.addLabelled(listOf(TapLabel(t, code, PosClass.INNER, 5, false)), Tier.PLAIN, week, false)
        }
        return taps
    }

    @Test fun labelledTapsAreSplitByPostureAndRoundTripTheExport() {
        val stats = StatsStore(Random(1))
        labelled(stats, 200, floatArrayOf(0.25f, 0.75f, 0f))
        val w1 = stats.postureCells.filterKeys { it.posture == 1 }.values.sumOf { it[0] }
        val w0 = stats.postureCells.filterKeys { it.posture == 0 }.values.sumOf { it[0] }
        assertEquals(150.0, w1, 1e-3); assertEquals(50.0, w0, 1e-3)
        assertTrue(stats.postureCells.keys.none { it.posture == 2 })
        stats.keepPostureModel(DoubleArray(PostureLearned.SIZE) { it * 0.5 })
        stats.setCalibration(1, listOf(IntArray(VbPosture.CALIB_FIELDS.size) { it }, IntArray(VbPosture.CALIB_FIELDS.size) { if (it == 1) 1 else 2 * it }))
        val d = CollectData(stats, TimingLog { 20779L }, TuningLog { 20779L })
        val text = CollectCodec.toText(d)
        val back = CollectCodec.fromText(text, { 20779L })
        assertEquals(text, CollectCodec.toText(back))
        assertEquals(stats.postureCells.size, back.stats.postureCells.size)
        assertEquals(stats.postureModel!!.toList(), back.stats.postureModel!!.toList())
        assertEquals(2, back.stats.calibrationCount(1))
        // numbers only: the posture sections hold no letters beyond their field names
        assertTrue(!text.contains("quick brown"))
    }

    @Test fun nothingIsKeptFromAPrivateField() {
        val stats = StatsStore(Random(2))
        Keep.setPrivate(true)
        labelled(stats, 50, floatArrayOf(0f, 1f, 0f))
        stats.keepPostureModel(DoubleArray(PostureLearned.SIZE) { 1.0 })
        assertTrue(stats.postureCells.isEmpty())
        assertNull(stats.postureModel)
        // the detector moves in memory but counts nothing and learns nothing there
        val gen = SyntheticTyper(3)
        VbPosture.forget()
        repeat(30) { VbPosture.onTap(gen.tap(gen.alphabet[it % 5].code, 120), null, week) }
        assertTrue(stats.counters.isEmpty())
    }

    @Test fun eraseRemovesEverythingOfPosture() {
        val stats = StatsStore(Random(3))
        labelled(stats, 50, floatArrayOf(0f, 0f, 1f))
        stats.keepPostureModel(DoubleArray(PostureLearned.SIZE) { 1.0 })
        stats.setCalibration(0, listOf(IntArray(VbPosture.CALIB_FIELDS.size)))
        stats.clear()
        assertTrue(stats.postureCells.isEmpty()); assertNull(stats.postureModel); assertEquals(0, stats.calibrationCount(0))
        assertTrue(stats.isEmpty())
    }

    @Test fun theSwitchOffOrTwoThumbsKeepThePooledCentres() {
        val pooled = OffsetTable("sig", listOf(KeyOffset('a'.code, 3f, 4f, 10)), emptyList())
        VbPosture.forget()
        VbPosture.live = false
        assertNull(VbPosture.decidingTable("sig", pooled))
        VbPosture.forced = dev.vibeboard.engine.decode.Posture.RIGHT
        assertNull(VbPosture.decidingTable("sig", pooled), "switch off: never a posture table")
        VbPosture.live = true; VbPosture.forced = null
        assertNull(VbPosture.decidingTable("sig", pooled), "two thumbs (the start): the pooled centres")
        assertNull(VbPosture.decidingTable("sig", null), "no personal centres: nothing")
    }

    @Test fun collectorCountsThePosturePerTap() {
        val stats = StatsStore(Random(4))
        val gen = SyntheticTyper(5)
        VbPosture.forget()
        repeat(100) { VbPosture.onTap(gen.tap(gen.alphabet[it % gen.alphabet.length].code, 140), stats, week) }
        val total = VbPosture.NAMES.sumOf { stats.counter(week, "posture.taps.$it") }
        assertEquals(100L, total)
        assertTrue(stats.postureModel != null, "the learned sums are stored (every 50 taps)")
    }
}
