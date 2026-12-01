// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyOffset
import dev.vibeboard.engine.OffsetTable
import dev.vibeboard.engine.decode.PostureLearned
import java.util.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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

    @Test fun uncalibratedTheSwitchOnKeepsThePooledCentres() {
        // dormant until calibrated: with the switch on but no calibration rounds the decision keeps the pooled centers (the test hooks still force a posture)
        val pooled = OffsetTable("sig", listOf(KeyOffset('a'.code, 3f, 4f, 10)), emptyList())
        VbPosture.forget()
        VbPosture.live = true; VbPosture.forced = null
        assertTrue(!VbPosture.calibrated())
        assertNull(VbPosture.decidingTable("sig", pooled), "not calibrated: the pooled centers")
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

    /** one calibration row in [VbPosture.CALIB_FIELDS] order */
    private fun calRow(posture: Int, key: Int, x100: Int, major: Int, minor: Int, ori: Int, pres: Int): IntArray {
        val r = IntArray(VbPosture.CALIB_FIELDS.size); val f = VbPosture.CALIB_FIELDS
        r[f.indexOf("posture")] = posture; r[f.indexOf("key")] = key; r[f.indexOf("x_100")] = x100; r[f.indexOf("major_100")] = major
        r[f.indexOf("minor_100")] = minor; r[f.indexOf("orientation_100")] = ori; r[f.indexOf("pressure_100")] = pres
        return r
    }

    @Test fun theSideModelComesFromTheStoredRoundsOfBothThumbs() {
        val rnd = Random(30)
        fun round(p: Int, ori: Int, minor: Int, pres: Int) = (0 until 40).map { calRow(p, 'a'.code + it % 20, if (it % 2 == 0) 200 else 800, 150, minor + rnd.nextInt(10), ori + rnd.nextInt(20), pres + rnd.nextInt(10)) } +
            calRow(p, 32, 500, 150, 100, 100, 50)       // a space tap is left out
        val right = round(1, 90, 120, 50); val left = round(2, -90, 80, 30)
        val m = assertNotNull(VbPosture.buildSide(right, left, 10.0))
        assertTrue(m.logOdds(1, 1.0, true, 1.2, 0.5) > 0 && m.logOdds(0, -1.0, true, 0.8, 0.3) < 0)
        assertNull(VbPosture.buildSide(right, emptyList(), 10.0), "no left round: no model")
        assertNull(VbPosture.buildSide(right.map { calRow(1, 'a'.code, 200, 0, 120, 90, 50) }, left, 10.0), "no touch ellipse reported: no model")
        // the store hands out the rows and a redone round replaces them
        val stats = StatsStore(Random(1)); assertNull(stats.calibrationRows(1))
        stats.setCalibration(1, right); assertEquals(right.size, stats.calibrationRows(1)!!.size)
    }

    @Test fun theBackupCopyKeepsTheCalibrationRoundsAndRestoresThemIntoAFreshStore() {
        val stats = StatsStore(Random(1))
        val rows = (0 until 6).map { calRow(1, "abcdef"[it].code, 100 + it, 150, 100, 90, 50) }
        stats.setCalibration(1, rows); stats.setCalibration(2, rows.take(3).map { calRow(2, it[VbPosture.CALIB_FIELDS.indexOf("key")], 300, 150, 100, 90, 50) })
        // the transport copy (no tap samples, see Stats.snapshot) carries the rounds; the codec and the merge into a fresh store (a restore after a reinstall) keep them
        val bytes = CollectCodec.toGzip(CollectData(stats.snapshot(withSample = false), TimingLog { 20779L }, TuningLog { 20779L }))
        val fresh = CollectData(StatsStore(Random(2)), TimingLog { 20779L }, TuningLog { 20779L })
        fresh.mergeOlder(CollectCodec.fromGzip(bytes) { 20779L })
        assertEquals(6, fresh.stats.calibrationCount(1)); assertEquals(3, fresh.stats.calibrationCount(2)); assertEquals(0, fresh.stats.calibrationCount(0))
        assertEquals(rows[3].toList(), fresh.stats.calibrationRows(1)!![3].toList())
        assertEquals(0L, fresh.stats.sampleSeen, "still no tap sample in the copy")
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

    @Test fun unknownSideTapsAreCountedAsUnknownNotRight() {
        val stats = StatsStore(Random(4))
        val gen = SyntheticTyper(5)
        VbPosture.forget()
        VbPosture.forcedUnknown = true
        try {
            repeat(20) { VbPosture.onTap(gen.tap(gen.alphabet[it % gen.alphabet.length].code, 140), stats, week) }
        } finally { VbPosture.forcedUnknown = false }
        assertEquals(20L, stats.counter(week, "posture.taps.one_unknown"))
        assertEquals(0L, stats.counter(week, "posture.taps.right"))
        assertEquals(0L, stats.counter(week, "posture.taps.left"))
        assertEquals(0L, stats.counter(week, "posture.switches"), "the switch counter reads the posture as before")
        assertTrue(dev.vibeboard.collect.ui.postureShares(listOf(0L, 0L, 0L, 20L)).contains("one thumb, side unknown 100.0 %"))
    }

    // ---- unknown-side taps and the per-thumb sums (docs/engine-decoder.md section 137)

    private val sig get() = TestKb.geometry.profile.signature
    private fun bothRounds(stats: StatsStore) {
        val rows = listOf(IntArray(VbPosture.CALIB_FIELDS.size) { it })
        stats.setCalibration(1, rows); stats.setCalibration(2, rows)
    }
    private fun slotWeight(stats: StatsStore, slot: Int) = stats.postureCells.filterKeys { it.posture == slot }.values.sumOf { it[0] }
    /** n taps of the posterior [post], landing [shift] key pitches to the right of where the synthetic typist lands */
    private fun shifted(stats: StatsStore, gen: SyntheticTyper, n: Int, post: FloatArray, shift: Double) {
        repeat(n) { i ->
            val code = gen.alphabet[i % gen.alphabet.length].code
            val t0 = gen.tap(code, 150)
            val t = Tap(code, t0.x + (shift * TestKb.P).toFloat(), t0.y, t0.downMs, TestKb.geometry, 0, 20f, 15f, 0.1f, 0.4f)
            t.upMs = t0.upMs; t.posture = post
            stats.addLabelled(listOf(TapLabel(t, code, PosClass.INNER, 5, false)), Tier.PLAIN, week, false)
        }
    }
    private fun meanDx(stats: StatsStore, posture: Int): Double {
        val s = stats.postureSums(sig, posture).values
        return s.sumOf { it[1] } / s.sumOf { it[0] }
    }

    @Test fun beforeCalibrationUnknownSideTapsStillEnterThePerThumbSumsAsToday() {
        val stats = StatsStore(Random(11))
        labelled(stats, 100, floatArrayOf(0.2f, 0.4f, 0.4f))
        assertEquals(40.0, stats.postureSums(sig, 1).values.sumOf { it[0] }, 1e-3)
        assertEquals(40.0, stats.postureSums(sig, 2).values.sumOf { it[0] }, 1e-3)
        assertEquals(40.0, slotWeight(stats, StatsStore.UNKNOWN_SLOT), 1e-3, "kept apart from the side-known sums")
        assertEquals(0.0, slotWeight(stats, 1), 1e-9)
    }

    @Test fun afterCalibrationNewUnknownSideTapsDoNotEnterThePerThumbSums() {
        val stats = StatsStore(Random(12))
        bothRounds(stats)
        labelled(stats, 100, floatArrayOf(0.2f, 0.4f, 0.4f))
        for (slot in intArrayOf(1, 2, 4, 5)) assertEquals(0.0, slotWeight(stats, slot), 1e-9, "slot $slot")
        assertEquals(20.0, slotWeight(stats, 0), 1e-3, "the two-thumb part is unchanged")
        assertTrue(stats.cells.isNotEmpty(), "the pooled centers still learn them")
        labelled(stats, 100, floatArrayOf(0f, 1f, 0f))
        assertEquals(100.0, slotWeight(stats, 1), 1e-3, "a side-known tap still enters")
    }

    @Test fun theUnknownSideSumsFadeByTheHalfLifeAfterCalibration() {
        val stats = StatsStore(Random(13))
        labelled(stats, 100, floatArrayOf(0.2f, 0.4f, 0.4f))
        val before = slotWeight(stats, StatsStore.UNKNOWN_SLOT)
        labelled(stats, 100, floatArrayOf(0f, 1f, 0f))
        assertEquals(before, slotWeight(stats, StatsStore.UNKNOWN_SLOT), 1e-9, "no fading before the calibration")
        bothRounds(stats)
        labelled(stats, 1000, floatArrayOf(0f, 1f, 0f))
        val want = before * Math.pow(0.5, 1000 / StatsStore.UNKNOWN_HALF_LIFE)
        assertEquals(want, slotWeight(stats, StatsStore.UNKNOWN_SLOT), want * 0.01)
    }

    @Test fun perThumbCentersConvergeToTheSideKnownTapsAfterCalibration() {
        // unknown-side taps land 0.3 pitch left of the right thumb's side-known taps (+0.1)
        val truth = StatsStore(Random(14)); shifted(truth, SyntheticTyper(21), 20000, floatArrayOf(0f, 1f, 0f), 0.1)
        val stats = StatsStore(Random(15))
        shifted(stats, SyntheticTyper(22), 1000, floatArrayOf(0.2f, 0.4f, 0.4f), -0.3)
        val mixed = meanDx(stats, 1) - meanDx(truth, 1)
        bothRounds(stats)
        shifted(stats, SyntheticTyper(21), 20000, floatArrayOf(0f, 1f, 0f), 0.1)
        val after = meanDx(stats, 1) - meanDx(truth, 1)
        assertTrue(Math.abs(mixed) > 0.3, "before: the unknown-side taps are the whole sum ($mixed)")
        // without the fade 400 of 20400 weight would stay, 0.4 pitch away: 0.0078 off; with it a quarter of that weight is left
        assertTrue(Math.abs(after) < 0.004, "after 20000 side-known taps the right thumb's mean is the side-known one ($after)")
    }

    @Test fun anOlderStoreIsSplitByTheShareOfUnknownSideTapsWhenRead() {
        val stats = StatsStore(Random(16))
        labelled(stats, 100, floatArrayOf(0f, 1f, 0f))
        repeat(3) { stats.count(week, "posture.one_side_unknown") }; stats.count(week, "posture.one_side_known")
        val text = CollectCodec.toText(CollectData(stats, TimingLog { 20779L }, TuningLog { 20779L }))
        val old = text.replaceFirst("\"schema\":" + CollectCodec.SCHEMA, "\"schema\":50")
        assertTrue(old != text, "the schema member was found")
        val back = CollectCodec.fromText(old, { 20779L }).stats
        assertEquals(25.0, slotWeight(back, 1), 1e-6); assertEquals(75.0, slotWeight(back, StatsStore.UNKNOWN_SLOT), 1e-6)
        assertEquals(100.0, back.postureSums(sig, 1).values.sumOf { it[0] }, 1e-6, "the right thumb's total is unchanged")
        val same = CollectCodec.fromText(text, { 20779L }).stats
        assertEquals(100.0, slotWeight(same, 1), 1e-6, "a current store is not split again")
        val t2 = CollectCodec.toText(CollectData(back, TimingLog { 20779L }, TuningLog { 20779L }))
        assertEquals(t2, CollectCodec.toText(CollectCodec.fromText(t2, { 20779L })))
    }
}
