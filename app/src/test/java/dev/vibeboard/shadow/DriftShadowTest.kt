// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.CollectCodec
import dev.vibeboard.collect.CollectData
import dev.vibeboard.collect.KeyTargetJob
import dev.vibeboard.collect.PosClass
import dev.vibeboard.collect.ShareAllowlist
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.TapLabel
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.Tier
import dev.vibeboard.collect.TimingLog
import dev.vibeboard.collect.TuningLog
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TouchModel
import java.io.File
import java.util.Random
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The short-term drift shadow (DriftShadow, docs/engine-decoder.md section 229): measure only. Synthetic typists only (random letters around the printed centers, a drift of a
 * known size or none); the decision function is the engine's (a snapshot's own field), so the tests check what the shadow does with it: the counters, that it reads and changes nothing.
 */
class DriftShadowTest {
    private val g = KeyboardGeometry.standard()
    private val pitch = g.pitch
    private val letters = "qwertyuiopasdfghjklzxcvbnm"

    private fun snap(sd: Double): KeyPriors.Snapshot =
        KeyPriors.Snapshot(1, "s", KeyPrior.flat(KeyPriorParams()), TouchModel.simple(g, sd), g, KeyPrior.flat(KeyPriorParams()), null, false, IntArray(0))

    /** a typist: taps land at the printed center + (an Ornstein-Uhlenbeck drift of SD [drift] key widths, time constant [tau] taps) + noise of SD [sd]; words of five letters */
    private class Typist(val g: KeyboardGeometry, val snap: KeyPriors.Snapshot, seed: Long, val sd: Double, val drift: Double, val tau: Double = 100.0) {
        val rnd = Random(seed)
        var dx = 0.0; var dy = 0.0
        var t = 1_000L
        val count = HashMap<String, Long>()
        val letters = "qwertyuiopasdfghjklzxcvbnm"
        fun word(n: Int = 5, gapMs: Long = 200): KeyTargetJob {
            val a = Math.exp(-1.0 / tau); val b = sqrt(1 - a * a)
            val taps = ArrayList<Tap>(); val labels = ArrayList<TapLabel>()
            for (i in 0 until n) {
                dx = a * dx + b * drift * rnd.nextGaussian(); dy = a * dy + b * drift * rnd.nextGaussian()
                val c = letters[rnd.nextInt(letters.length)]
                val k = g.byCode[c.code]!!
                val x = k.cx + (dx + sd * rnd.nextGaussian()) * g.pitch; val y = k.cy + (dy + sd * rnd.nextGaussian()) * g.pitch
                t += gapMs
                val tap = Tap(c.code, x.toFloat(), y.toFloat(), t, TestKb.geometry)
                tap.priorSnap = snap; tap.priorState = KeyPriors.READY_SAME
                taps += tap; labels += TapLabel(tap, c.code, PosClass.INNER, n, false)
            }
            return KeyTargetJob(taps, labels, IntArray(n) { it }, Tier.PLAIN, null) { name, v -> count[name] = (count[name] ?: 0L) + v }
        }
    }

    private fun run(ty: Typist, words: Int, epoch: Int = 0) { for (w in 0 until words) DriftShadow.run(ty.word(), epoch) }

    private fun tot(c: Map<String, Long>, n: String) = c[n] ?: 0L

    @Test fun theCountersAddUpAndMatchAnIndependentReplay() {
        DriftShadow.resetForTest()
        val sn = snap(0.2)
        val f = DriftShadow.liveField(sn)
        val ty = Typist(g, sn, 11, 0.2, 0.15)
        val jobs = List(400) { ty.word() }
        for (j in jobs) DriftShadow.run(j, 0)
        // an independent replay: plain formulas, no DriftTracker
        val hl = DriftShadow.HALF_LIVES
        val S = Array(3) { DoubleArray(3) }   // sx, sy, w per half-life
        var taps = 0L; var wrong = 0L; var shiftN = 0L
        val ll = LongArray(3); val w2r = LongArray(3); val r2w = LongArray(3); val sh = LongArray(3)
        for (j in jobs) for (l in j.labels) {
            val t = l.tap; val x = Math.floor(t.x.toDouble()); val y = Math.floor(t.y.toDouble())
            val printed = g.printedKey(x, y).code
            val base = f.decide(x, y, printed); val lb = f.logTouch(l.target, x, y)
            taps++; if (base != l.target) wrong++
            if (S[0][2] > 0) {
                shiftN++
                for (i in 0 until 3) {
                    val sx = (S[i][0] / (S[i][2] + 10.0)).coerceIn(-0.3, 0.3); val sy = (S[i][1] / (S[i][2] + 10.0)).coerceIn(-0.3, 0.3)
                    sh[i] += Math.round(hypot(sx, sy) * 1000.0)
                    val xs = x - sx * pitch; val ys = y - sy * pitch
                    val d = f.decide(xs, ys, printed)
                    ll[i] += Math.round((f.logTouch(l.target, xs, ys) - lb) * 1000.0)
                    if (base != l.target && d == l.target) w2r[i]++ else if (base == l.target && d != l.target) r2w[i]++
                }
            }
            val c = f.centreOf(l.target)!!
            val rx = (t.x - c[0]) / pitch; val ry = (t.y - c[1]) / pitch
            if (hypot(rx, ry) <= 0.6) for (i in 0 until 3) { val a = 0.5.pow(1.0 / hl[i]); S[i][0] = S[i][0] * a + rx; S[i][1] = S[i][1] * a + ry; S[i][2] = S[i][2] * a + 1.0 }
        }
        val c = ty.count
        assertEquals(taps, tot(c, DriftShadow.C_TAPS)); assertEquals(2000L, taps)
        assertEquals(wrong, tot(c, DriftShadow.C_WRONG)); assertEquals(shiftN, tot(c, DriftShadow.C_SHIFT_N))
        for (i in 0 until 3) {
            val h = hl[i]
            assertEquals(ll[i], tot(c, DriftShadow.name(h, DriftShadow.LL)), "ll $h"); assertEquals(w2r[i], tot(c, DriftShadow.name(h, DriftShadow.W2R)), "w2r $h")
            assertEquals(r2w[i], tot(c, DriftShadow.name(h, DriftShadow.R2W)), "r2w $h"); assertEquals(sh[i], tot(c, DriftShadow.name(h, DriftShadow.SHIFT)), "shift $h")
            // the identities: flips are bounded by what could flip; the net is the change in wrong keys
            assertTrue(w2r[i] <= wrong && r2w[i] <= taps - wrong)
        }
        assertTrue(wrong > 20 && w2r.sum() + r2w.sum() > 0, "the test stream must exercise flips: wrong $wrong flips ${w2r.sum() + r2w.sum()}")
        // the first tap of a session has no shift behind it
        assertEquals(taps - 1, shiftN)
        // every counter name is one of the 15
        assertEquals(15, DriftShadow.NAMES.size)
        assertTrue(c.keys.all { it in DriftShadow.NAMES })
    }

    @Test fun aDriftGivesAPositiveGainAndNoDriftAboutZero() {
        DriftShadow.resetForTest()
        val sn = snap(0.2)
        val drifting = Typist(g, sn, 5, 0.2, 0.2, 100.0)
        run(drifting, 4000, epoch = 0)   // 20,000 taps
        val n = tot(drifting.count, DriftShadow.C_TAPS).toDouble()
        val steady = Typist(g, sn, 6, 0.2, 0.0)
        DriftShadow.sessionStart()
        run(steady, 4000, epoch = DriftShadow.epoch())
        val m = tot(steady.count, DriftShadow.C_TAPS).toDouble()
        assertEquals(20000.0, n); assertEquals(20000.0, m)
        for (h in intArrayOf(25, 50)) {
            val gain = tot(drifting.count, DriftShadow.name(h, DriftShadow.LL)) / 1000.0 / n
            val net = (tot(drifting.count, DriftShadow.name(h, DriftShadow.W2R)) - tot(drifting.count, DriftShadow.name(h, DriftShadow.R2W))) / n
            assertTrue(gain > 0.03, "drift, half-life $h: log-likelihood gain per tap $gain")
            assertTrue(net > 0.004, "drift, half-life $h: net wrong to right per tap $net")
        }
        for (h in DriftShadow.HALF_LIVES) {
            val gain = tot(steady.count, DriftShadow.name(h, DriftShadow.LL)) / 1000.0 / m
            val net = (tot(steady.count, DriftShadow.name(h, DriftShadow.W2R)) - tot(steady.count, DriftShadow.name(h, DriftShadow.R2W))) / m
            assertTrue(Math.abs(gain) < 0.02, "no drift, half-life $h: log-likelihood gain per tap $gain")
            assertTrue(Math.abs(net) < 0.004, "no drift, half-life $h: net per tap $net")
        }
        println("DRIFT-TEST wrong per 1000 %.1f, flips per 1000 (hl25) %.1f".format(1000.0 * tot(drifting.count, DriftShadow.C_WRONG) / n, 1000.0 * (tot(drifting.count, DriftShadow.name(25, DriftShadow.W2R)) + tot(drifting.count, DriftShadow.name(25, DriftShadow.R2W))) / n))
        println("DRIFT-TEST drift: " + DriftShadow.HALF_LIVES.joinToString { h -> "hl$h ll/tap %.4f net/1000 %.2f".format(tot(drifting.count, DriftShadow.name(h, DriftShadow.LL)) / 1000.0 / n, 1000.0 * (tot(drifting.count, DriftShadow.name(h, DriftShadow.W2R)) - tot(drifting.count, DriftShadow.name(h, DriftShadow.R2W))) / n) })
        println("DRIFT-TEST none:  " + DriftShadow.HALF_LIVES.joinToString { h -> "hl$h ll/tap %.4f net/1000 %.2f".format(tot(steady.count, DriftShadow.name(h, DriftShadow.LL)) / 1000.0 / m, 1000.0 * (tot(steady.count, DriftShadow.name(h, DriftShadow.W2R)) - tot(steady.count, DriftShadow.name(h, DriftShadow.R2W))) / m) })
    }

    @Test fun theShadowChangesNoDecisionAndNoTap() {
        DriftShadow.resetForTest()
        val sn = snap(0.2)
        val f0 = DriftShadow.liveField(sn)
        val points = ArrayList<DoubleArray>()
        val rnd = Random(3)
        for (i in 0 until 3000) points.add(doubleArrayOf(rnd.nextDouble() * 1080.0, 100.0 + rnd.nextDouble() * 500.0))
        fun grid(f: dev.vibeboard.engine.decode.TapField) = points.map { p -> f.decide(Math.floor(p[0]), Math.floor(p[1]), g.printedKey(Math.floor(p[0]), Math.floor(p[1])).code) }
        val before = grid(f0)
        val ty = Typist(g, sn, 9, 0.2, 0.2)
        val jobs = List(300) { ty.word() }
        val snapshot = jobs.map { j -> j.taps.map { listOf(it.x.toDouble(), it.y.toDouble(), it.code.toDouble(), it.priorState.toDouble(), it.downMs.toDouble()) } }
        for (j in jobs) DriftShadow.run(j, 0)
        assertSame(f0, DriftShadow.liveField(sn), "the same decision function object: nothing rebuilt, nothing replaced")
        assertEquals(before, grid(DriftShadow.liveField(sn)), "the decisions of the keyboard at 3000 points")
        assertEquals(snapshot, jobs.map { j -> j.taps.map { listOf(it.x.toDouble(), it.y.toDouble(), it.code.toDouble(), it.priorState.toDouble(), it.downMs.toDouble()) } })
        assertTrue(jobs.all { j -> j.taps.all { it.priorSnap === sn } })
        // the shadow is a reader: the only files that mention it are its own, the shadow hook and the field start (the key decision, the key shapes and the picture never see it)
        val mentions = File("src/main/java").walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") && it.readText().let { s -> s.contains("DriftShadow") || s.contains("DriftTracker") } }.map { it.name }.toSet()
        assertEquals(setOf("DriftShadow.kt", "KeyTargetShadow.kt", "VbCollect.kt"), mentions)
    }

    @Test fun theStateIsInMemoryAndStartsOverAtASessionStartAndAfterAPause() {
        DriftShadow.resetForTest()
        val sn = snap(0.2)
        val ty = Typist(g, sn, 21, 0.2, 0.2)
        run(ty, 40)
        assertTrue(DriftShadow.shiftNow(1) > 0.0, "a shift after 200 taps of a drifting typist")
        // a session start: the next word begins at zero (its first tap is judged with no shift)
        DriftShadow.sessionStart()
        val before = tot(ty.count, DriftShadow.C_SHIFT_N)
        DriftShadow.run(ty.word(5), DriftShadow.epoch())
        assertEquals(before + 4, tot(ty.count, DriftShadow.C_SHIFT_N), "four of the five taps had a shift behind them, the first did not")
        // the same epoch goes on
        DriftShadow.run(ty.word(5), DriftShadow.epoch())
        assertEquals(before + 4 + 5, tot(ty.count, DriftShadow.C_SHIFT_N))
        // a pause of more than five minutes is a new session too
        ty.t += DriftShadow.GAP_MS + 1
        val w = ty.word(5)
        val b2 = tot(ty.count, DriftShadow.C_SHIFT_N)
        DriftShadow.run(w, DriftShadow.epoch())
        assertEquals(b2 + 4, tot(ty.count, DriftShadow.C_SHIFT_N))
        // a new process: nothing is read from anywhere
        DriftShadow.resetForTest()
        assertEquals(0.0, DriftShadow.shiftNow(0)); assertEquals(0.0, DriftShadow.shiftNow(2))
        // what the store keeps: weekly counters and nothing else (no tap, no key, no time, no shift)
        val store = StatsStore(Random(1))
        val ty2 = Typist(g, sn, 22, 0.2, 0.2)
        val week = 2650
        for (i in 0 until 100) { val j = ty2.word(); DriftShadow.run(KeyTargetJob(j.taps, j.labels, j.states, j.tier, null) { n, v -> store.count(week, n, v) }, 0) }
        val names = store.counters.keys.map { it.name }.toSet()
        assertTrue(names.isNotEmpty() && names.all { it in DriftShadow.NAMES }, "counter names $names")
        assertTrue(store.cells.isEmpty() && store.sample.isEmpty(), "no touch cell and no tap row was written")
        // and the export holds them as plain signed numbers (the log-likelihood gain can be negative), read back the same
        store.count(week, DriftShadow.name(5, DriftShadow.LL), -7_000L)
        val data = CollectData(store, TimingLog { 20779L }, TuningLog { 20779L })
        val text = CollectCodec.toText(data)
        val back = CollectCodec.fromText(text, { 1L })
        for (k in store.counters.keys) assertEquals(store.counters[k], back.stats.counters[k], k.name)
        assertEquals(store.counter(week, DriftShadow.name(5, DriftShadow.LL)), back.stats.counter(week, DriftShadow.name(5, DriftShadow.LL)))
    }

    @Test fun theCountersAreInTheFullExportOnlyNotOnTheShareList() {
        for (n in DriftShadow.NAMES) assertFalse(ShareAllowlist.counterAllowed(n), n)
    }

    @Test fun tapsThatAreNotJudgedAreLeftOut() {
        DriftShadow.resetForTest()
        val sn = snap(0.2)
        val ty = Typist(g, sn, 31, 0.2, 0.0)
        val j = ty.word(6)
        j.taps[0].priorSnap = null                 // no snapshot: the prior was not in play
        j.taps[1].fromFunction = true
        j.taps[2].assistive = true
        j.taps[3].acroInfo = 1                     // acronym-like
        DriftShadow.run(j, 0)
        assertEquals(2L, tot(ty.count, DriftShadow.C_TAPS))
        // a tap that landed far from the key it meant is judged but does not teach the mean
        DriftShadow.resetForTest()
        val far = Typist(g, sn, 32, 0.0, 0.0)
        val jf = far.word(3)
        val k = g.byCode[jf.labels[0].target]!!
        val stray = Tap(jf.labels[0].target, (k.cx + 0.9 * pitch).toFloat(), k.cy.toFloat(), 9_000L, TestKb.geometry).also { it.priorSnap = sn }
        DriftShadow.run(KeyTargetJob(listOf(stray), listOf(TapLabel(stray, jf.labels[0].target, PosClass.INNER, 1, false)), intArrayOf(0), Tier.PLAIN, null) { _, _ -> }, 0)
        assertEquals(0.0, DriftShadow.shiftNow(0), "a slip to 0.9 key widths is not learned from")
        // a tap in two labeled jobs counts once
        val ty3 = Typist(g, sn, 33, 0.2, 0.0)
        val j3 = ty3.word(4)
        DriftShadow.resetForTest()
        DriftShadow.run(j3, 0); DriftShadow.run(j3, 0)
        assertEquals(4L, tot(ty3.count, DriftShadow.C_TAPS))
    }

    @Test fun theKeyTargetHookHandsTheWordToTheDriftShadow() {
        DriftShadow.resetForTest()
        val was = KeyPriors.enabled
        DecoderShadow.inlineForTest = true
        try {
            KeyPriors.enabled = true   // the other shadows of the hook stand back; only the drift shadow's part is looked at
            val ty = Typist(g, snap(0.2), 51, 0.2, 0.1)
            val j = ty.word(5)
            for (t in j.taps) t.priorState = KeyPriors.NOT_IN_PLAY
            KeyTargetShadow.evaluate(j)
            assertEquals(5L, tot(ty.count, DriftShadow.C_TAPS))
            // a word none of whose taps kept a snapshot is not handed over
            val k = ty.word(3)
            for (t in k.taps) t.priorSnap = null
            KeyTargetShadow.evaluate(k)
            assertEquals(5L, tot(ty.count, DriftShadow.C_TAPS))
        } finally { KeyPriors.enabled = was; DecoderShadow.inlineForTest = false }
    }

    @Test fun theCostPerTapIsSmall() {
        DriftShadow.resetForTest()
        val sn = snap(0.2)
        val f = DriftShadow.liveField(sn)
        val ty = Typist(g, sn, 41, 0.2, 0.1)
        val warm = List(400) { ty.word() }; for (j in warm) DriftShadow.run(j, 0)
        val jobs = List(4000) { ty.word() }
        val t0 = System.nanoTime()
        for (j in jobs) DriftShadow.run(j, 0)
        val perTap = (System.nanoTime() - t0) / 1000.0 / (4000 * 5)
        // one decision of the keyboard's own function, for scale
        val pts = jobs.flatMap { j -> j.taps.map { doubleArrayOf(Math.floor(it.x.toDouble()), Math.floor(it.y.toDouble())) } }
        val pr = pts.map { g.printedKey(it[0], it[1]).code }
        var sink = 0
        for (r in 0 until 3) { for (i in pts.indices) sink += f.decide(pts[i][0], pts[i][1], pr[i]) }
        val t1 = System.nanoTime()
        for (r in 0 until 3) { for (i in pts.indices) sink += f.decide(pts[i][0], pts[i][1], pr[i]) }
        val perDecision = (System.nanoTime() - t1) / 1000.0 / (3 * pts.size)
        println("DRIFT-COST microseconds per labeled tap: shadow %.2f, one decision %.2f (sink %d)".format(perTap, perDecision, sink % 2))
        assertTrue(perTap < 200.0, "shadow cost per tap $perTap us")
        assertNotEquals(0.0, perDecision)
    }
}
