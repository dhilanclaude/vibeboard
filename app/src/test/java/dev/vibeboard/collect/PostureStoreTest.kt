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
        assertNull(VbPosture.decidingTable("sig", null), "no personal centres: nothing")
    }

    @Test fun sideUnknownTableIsBetweenTheTwoOneThumbTablesAndTowardTwoThumbs() {
        fun t(x: Float, y: Float) = OffsetTable("sig", listOf(KeyOffset('a'.code, x, y, 10), KeyOffset(' '.code, 1f, 1f, 10)), emptyList())
        val two = t(10f, 0f); val right = t(30f, 8f); val left = t(-10f, 0f)
        val s = dev.vibeboard.engine.decode.PostureDetector.UNKNOWN_SHRINK
        val half = VbPosture.mix(two, right, left, 0.5).offsets.first { it.code == 'a'.code }
        assertEquals((10.0 + s * (10.0 - 10.0)).toFloat(), half.x, 1e-4f)     // the mean of right and left is the two-thumb value here
        assertEquals((0.0 + s * (4.0 - 0.0)).toFloat(), half.y, 1e-4f)
        val allRight = VbPosture.mix(two, right, left, 1.0).offsets.first { it.code == 'a'.code }
        assertEquals((10.0 + s * 20.0).toFloat(), allRight.x, 1e-4f)
        assertEquals(1f, VbPosture.mix(two, right, left, 1.0).offsets.first { it.code == ' '.code }.x, 1e-6f)   // the space bar is not moved
    }

    /** labeled taps of [codes] attributed by [post], landing [dx] key pitches right of the key's center */
    private fun attributed(stats: StatsStore, gen: SyntheticTyper, codes: String, reps: Int, post: FloatArray, dx: Float) {
        repeat(reps) { for (ch in codes) {
            val t0 = gen.tap(ch.code, 150)
            val t = Tap(t0.code, t0.x + dx * TestKb.P, t0.y, t0.downMs, TestKb.geometry, 0, 20f, 15f, 0.1f, 0.4f)
            t.upMs = t0.upMs; t.posture = post
            stats.addLabelled(listOf(TapLabel(t, ch.code, PosClass.INNER, 5, false)), Tier.PLAIN, week, false)
        } }
    }

    @Test fun oneThumbTapsDoNotMoveTheTwoThumbCentres() {
        val stats = StatsStore(Random(6)); val gen = SyntheticTyper(8)
        val codes = "qwerasdfzxcujiopklmnbh"
        val g = TestKb.geometry
        val pooled = OffsetTable(g.profile.signature, codes.map { KeyOffset(it.code, 0f, 0f, 100) }, emptyList())
        val two = floatArrayOf(1f, 0f, 0f); val right = floatArrayOf(0f, 1f, 0f)
        attributed(stats, gen, codes, 20, two, 0f)
        val before = VbPosture.build(stats, g, pooled, dev.vibeboard.engine.decode.Posture.TWO)
        // a long stretch of right-thumb taps that land far to the right
        attributed(stats, gen, codes, 40, right, 0.3f)
        val after = VbPosture.build(stats, g, pooled, dev.vibeboard.engine.decode.Posture.TWO)
        for (o in before.offsets) {
            assertEquals(o.x, after[o.code]!!.x, 1e-4f, "two-thumb centre x of ${o.code}")
            assertEquals(o.y, after[o.code]!!.y, 1e-4f)
        }
        // the right thumb's centers did move, by most of the 0.3 pitch
        val r = VbPosture.build(stats, g, pooled, dev.vibeboard.engine.decode.Posture.RIGHT)
        val moved = codes.map { r[it.code]!!.x - before[it.code]!!.x }.average()
        assertTrue(moved > 0.2 * TestKb.P, "right-thumb centres moved $moved px")
    }

    @Test fun sideUnknownCentresBuiltFromThePostureTablesLieBetweenTheThumbsAndAreShrunk() {
        val stats = StatsStore(Random(7)); val gen = SyntheticTyper(9)
        val codes = "qwerasdfzxcujiopklmnbh"
        val g = TestKb.geometry
        val pooled = OffsetTable(g.profile.signature, codes.map { KeyOffset(it.code, 0f, 0f, 100) }, emptyList())
        attributed(stats, gen, codes, 20, floatArrayOf(1f, 0f, 0f), 0f)
        attributed(stats, gen, codes, 40, floatArrayOf(0f, 1f, 0f), 0.3f)
        attributed(stats, gen, codes, 40, floatArrayOf(0f, 0f, 1f), -0.3f)
        val two = VbPosture.build(stats, g, pooled, dev.vibeboard.engine.decode.Posture.TWO)
        val r = VbPosture.build(stats, g, pooled, dev.vibeboard.engine.decode.Posture.RIGHT)
        val l = VbPosture.build(stats, g, pooled, dev.vibeboard.engine.decode.Posture.LEFT)
        val half = VbPosture.mix(two, r, l, 0.5); val allRight = VbPosture.mix(two, r, l, 1.0); val allLeft = VbPosture.mix(two, r, l, 0.0)
        val s = dev.vibeboard.engine.decode.PostureDetector.UNKNOWN_SHRINK.toFloat()
        for (ch in codes) {
            val c = ch.code
            assertTrue(allRight[c]!!.x > half[c]!!.x && half[c]!!.x > allLeft[c]!!.x, "more weight on the right thumb moves the center right ($ch)")
            assertEquals(two[c]!!.x + s * (r[c]!!.x - two[c]!!.x), allRight[c]!!.x, 1e-3f, "full weight on the right thumb: the shrunk right-thumb center ($ch)")
            assertTrue(allRight[c]!!.x < r[c]!!.x, "never as far as the right thumb's own center ($ch)")
        }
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
