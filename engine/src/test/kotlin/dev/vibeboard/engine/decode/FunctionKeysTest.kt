// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Key targets over the function keys ([TapField.decideFunction], [FunctionKeys]): synthetic geometry (the standard one with an emoji key) and priors. */
class FunctionKeysTest {
    private val emoji = Key(-9, 3.0 * 108, 657.0, 108.0, 142.0)
    private val geo: KeyboardGeometry = KeyboardGeometry.standard().let { g ->
        KeyboardGeometry(g.widthPx, g.pitch, g.keys.map { if (it.code == 32) Key(32, 5.5 * 108, it.cy, 4 * 108.0, it.h) else it } + emoji)
    }
    private val codes = TapField.candidates(geo)
    private val fns = geo.keys.filter { it.code < 0 }
    private fun sharp(code: Int, touches: Int = 1) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.9999 else 0.0 }, 0.0, touches)
    private fun random(r: Random) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { Math.pow(r.nextDouble(), 12.0) }, 0.0, r.nextInt(2))
    private fun field(p: TapFieldParams, prior: KeyPrior?, sigma: Double, off: (Int) -> DoubleArray? = { null }) = TapField(geo, codes, off, sigma, prior, p, sigmaYP = sigma * 1.14, slip = 0.01)
    private fun modes(g: Double, tail: Boolean) = listOf(TapFieldParams.balanced(g).withTail(tail), TapFieldParams.free(g).withTail(tail), TapFieldParams.protected(g).withTail(tail))
    private fun grid(k: Key, step: Double, f: (Double, Double) -> Unit) {
        var y = k.cy - k.h / 2 + step / 2
        while (y < k.cy + k.h / 2) { var x = k.cx - k.w / 2 + step / 2; while (x < k.cx + k.w / 2) { f(x, y); x += step }; y += step }
    }

    @Test fun withoutContextAFunctionKeyKeepsItsWholeCell() {
        for (p in modes(1.0, true)) { val f = field(p, null, 0.25); for (k in fns) grid(k, 9.0) { x, y -> assertEquals(TapField.KEEP, f.decideFunction(x, y, k, 1e-4, 2.0)) } }
    }

    @Test fun aLikelyNeighborTakesTheEdgeBesideItAndAnUnlikelyOneNothing() {
        val f = field(TapFieldParams.balanced(1.0).withTail(true), sharp(32), 0.25)
        val right = emoji.cx + emoji.w / 2 - 4
        assertEquals(32, f.decideFunction(right, emoji.cy, emoji, 0.001, 0.0))
        assertEquals(TapField.KEEP, f.decideFunction(emoji.cx, emoji.cy, emoji, 0.001, 0.0))
        assertEquals(TapField.KEEP, f.decideFunction(emoji.cx - emoji.w / 2 + 4, emoji.cy, emoji, 0.001, 0.0))   // beside the comma, which is not expected
        // a key pressed often on purpose keeps more than one that hardly ever is, and slips cost it more
        fun kept(share: Double, bias: Double): Int { var n = 0; grid(emoji, 3.0) { x, y -> if (f.decideFunction(x, y, emoji, share, bias) == TapField.KEEP) n++ }; return n }
        assertTrue(kept(0.2, 0.0) > kept(0.001, 0.0)); assertTrue(kept(0.3, 2.0) < kept(0.3, 0.0)); assertTrue(kept(0.3, -2.0) > kept(0.3, 0.0))
    }

    @Test fun theMiddleAndMostOfEveryFunctionKeyStaysItsOwn() {
        val r = Random(11)
        var worst = 1.0; var where = ""; var digits = 0
        val off = { c: Int -> doubleArrayOf(((c * 37) % 60 - 30).toDouble(), ((c * 53) % 60 - 30).toDouble()) }
        for (g in listOf(0.5, 1.0, 2.0)) for (tail in listOf(false, true)) for (p in modes(g, tail)) for (s in listOf(0.15, 0.25, 0.35)) for (o in listOf<(Int) -> DoubleArray?>({ null }, off))
            for (pr in "azxmlp .,".map { sharp(it.code, 0) } + List(3) { random(r) }) {
                val f = field(p, pr, s, o)
                for (k in fns) {
                    var n = 0; var own = 0
                    grid(k, 9.0) { x, y ->
                        val c = f.decideFunction(x, y, k, 1e-4, 2.0); n++
                        if (c == TapField.KEEP) own++ else if (c in 48..57) digits++
                        // the core: 40 % of the cell's width and height is inside the smooth core (u < 0.4)
                        if (max(abs(x - k.cx) / k.w, abs(y - k.cy) / k.h) < 0.16) assertEquals(TapField.KEEP, c, "the middle of ${k.code}")
                    }
                    if (own.toDouble() / n < worst) { worst = own.toDouble() / n; where = "key ${k.code} g $g tail $tail s $s" }
                }
            }
        println("FNKEYS smallest share of its cell a function key keeps: %.3f (%s)".format(worst, where))
        assertEquals(0, digits)
        assertTrue(worst >= MIN_KEPT, "kept %.3f (%s)".format(worst, where))
    }

    @Test fun whatAKeyTakesOfAFunctionKeyIsInOnePieceWithIt() {
        val r = Random(3); var tips = 0; var maps = 0; var bad = 0; var before = 0
        val w = geo.widthPx.toInt(); val step = 4
        for (p in modes(1.0, true) + modes(1.0, false)) for (s in listOf(0.2, 0.3)) for (pr in listOf(sharp(32), sharp('x'.code), sharp('m'.code), random(r), random(r))) {
            val f = field(p, pr, s)
            val gw = w / step; val gh = 730 / step
            val g = IntArray(gw * gh); val g0 = IntArray(gw * gh)
            for (j in 0 until gh) for (i in 0 until gw) {
                val x = i * step + 2.0; val y = j * step + 2.0
                val k = geo.printedKey(x, y)
                val c = if (k.code < 0) f.decideFunction(x, y, k, 0.003, 0.0).let { if (it == TapField.KEEP) k.code else it } else f.decide(x, y, k.code)
                g[j * gw + i] = c + 100; g0[j * gw + i] = (if (k.code < 0) k.code else c) + 100
            }
            // the pieces of the function keys and of the keys that took from them; minWidth 1: only islands count
            val res = RegionCheck.check(g, gw, gh, minWidth = 1, tipPx = 6, crumbsOk = true)
            // (Free's reach can leave islands among the letters under random priors: the same map without the function keys' part tells)
            val old = RegionCheck.check(g0, gw, gh, minWidth = 1, tipPx = 6, crumbsOk = true).problems.size
            before += old; bad += maxOf(0, res.problems.size - old); tips += res.tips; maps++
            if (res.problems.isNotEmpty()) println("FNKEYS ${p.capNats} s $s: ${res.problems}")
        }
        println("FNKEYS $maps maps, $tips tips, $before islands without the option, $bad more with it")
        assertEquals(0, bad)
    }

    @Test fun theSharesAndTheCorrectionFollowTheCounts() {
        val k = FunctionKeys.Kind.EMOJI
        assertEquals(k.inside, FunctionKeys.share(k, false, 0, 0), 1e-9)
        assertTrue(FunctionKeys.share(k, false, 0, 5000) < k.inside)
        assertEquals(0.02, FunctionKeys.share(k, false, 200, 10_000), 0.001)
        assertTrue(FunctionKeys.share(k, false, 0, Long.MAX_VALUE / 2) >= FunctionKeys.MIN_SHARE)
        assertEquals(0.0, FunctionKeys.bias(0, 0.0), 1e-9)
        assertTrue(FunctionKeys.bias(10, 1.0) > 1.0); assertTrue(FunctionKeys.bias(0, 10.0) < -1.0)
        assertEquals(FunctionKeys.BIAS_MAX, FunctionKeys.bias(1000, 0.0)); assertEquals(FunctionKeys.BIAS_MIN, FunctionKeys.bias(0, 1000.0))
    }

    /** taps aimed at the emoji key and at its neighbors (their own touch spread), decided with the context expecting the neighbor at [pn]: printed in docs section 128 */
    @Test fun whatItCostsAndWhatItGains() {
        val r = Random(5)
        fun gauss(sx: Double, sy: Double): DoubleArray { val w = if (r.nextDouble() < 0.04) 2.0 else 0.94; return doubleArrayOf(r.nextGaussian() * sx * w * 108, r.nextGaussian() * sy * w * 108) }
        for ((g, tail) in listOf(0.5 to false, 1.0 to true)) for (s in listOf(0.22, 0.28)) for (pn in listOf(0.1, 0.5, 0.9)) for (share in listOf(0.0005, 0.004, 0.05)) {
            var lost = 0; var n = 0; var slips = 0; var saved = 0; var wrong = 0
            for ((code, ax) in listOf(120 to 0.0, 122 to 0.0, 44 to 0.0, 32 to -1.5)) {
                val prior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) pn else (1 - pn) / (KeyPrior.CODES.size - 1) }, 0.0, 1)
                val f = TapField(geo, codes, { null }, s, prior, TapFieldParams.balanced(g).withTail(tail), sigmaYP = s * 1.14, slip = 0.01)
                val k = geo.byCode[code]!!
                repeat(20_000) {
                    val a = gauss(s, s * 1.14)
                    val x = emoji.cx + a[0]; val y = emoji.cy + a[1]
                    if (geo.printedKey(x, y) === emoji) { n++; if (f.decideFunction(x, y, emoji, share, 0.0) != TapField.KEEP) lost++ }
                    val b = gauss(s, s * 1.14)
                    val x2 = k.cx + ax * 108 + b[0]; val y2 = k.cy + b[1]
                    if (geo.printedKey(x2, y2) === emoji) { slips++; when (f.decideFunction(x2, y2, emoji, share, 0.0)) { code -> saved++; TapField.KEEP -> {}; else -> wrong++ } }
                }
            }
            println("FNKEYS sim tail $tail lead %.0f sd %.2f p %.1f share %.4f: emoji taps lost %.1f%%, slips into emoji saved %.0f%% of %d (to another key %d)".format(FunctionKeys.MAX_LEAD, s, pn, share, 100.0 * lost / n, 100.0 * saved / maxOf(1, slips), slips, wrong))
            assertTrue(lost < 0.2 * n, "emoji taps lost"); assertTrue(saved > (if (share > 0.01) 0.2 else 0.45) * slips, "slips saved")   // a key often pressed on purpose gives up little to a neighbor that is not expected
            assertTrue(wrong < 0.05 * slips, "slips to a third key")
        }
    }

    private companion object { const val MIN_KEPT = 0.42 }

    // ---- the emoji key's top: the key above learns from the slips that go up, and the key's own term follows where it is pressed

    /** a context in which x (the key above the emoji key) is unlikely, the space bar likely and the comma possible */
    private fun xUnlikely() = KeyPrior(DoubleArray(KeyPrior.CODES.size) { when (KeyPrior.CODES[it]) { 'x'.code -> 0.002; 32 -> 0.5; 44 -> 0.05; else -> 0.01 } }, 0.0, 1)
    private val xKey get() = geo.keys.first { it.code == 'x'.code }

    @Test fun theKeyAboveIsTheOneAboveTheTopEdge() {
        assertTrue(TapField.adjacent(emoji, xKey, geo.pitch) && xKey.cy < emoji.cy - emoji.h / 2, "x is the emoji key's neighbor above in this geometry")
    }

    @Test fun theCorrectionOfTheKeyAboveLetsItTakeTheTopAndOnlyThat() {
        for (p in modes(1.0, false)) {
            val f = field(p, xUnlikely(), 0.25)
            var before = 0; var after = 0
            grid(emoji, 3.0) { x, y ->
                val a = f.decideFunction(x, y, emoji, 0.004, 0.0)
                val b = f.decideFunction(x, y, emoji, 0.004, 0.0, biasUp = 2.0)
                if (a == 'x'.code) before++
                if (b == 'x'.code) after++
                if (a != b) assertEquals('x'.code, b, "with the key above's correction only x takes more ($x, $y): $p")
                if (b == 'x'.code) assertTrue(y < emoji.cy, "x takes from the top half only ($x, $y)")
                // a correction of the key above below the plain one changes nothing: it gets the larger of the two
                assertEquals(a, f.decideFunction(x, y, emoji, 0.004, 0.0, biasUp = -2.0))
                assertEquals(f.decideFunction(x, y, emoji, 0.004, 1.0), f.decideFunction(x, y, emoji, 0.004, 1.0, biasUp = 0.5))
            }
            assertTrue(after > before, "the slips that went up let x take part of the top: $before -> $after ($p)")
        }
    }

    @Test fun aLowAimTakesTheTopAndNeverGivesTheKeyArea() {
        for (p in modes(1.0, false)) for (pr in listOf(xUnlikely(), sharp(32), sharp('x'.code))) {
            val f = field(p, pr, 0.25)
            var topBefore = 0; var topAfter = 0
            grid(emoji, 3.0) { x, y ->
                val a = f.decideFunction(x, y, emoji, 0.004, 0.0)
                val b = f.decideFunction(x, y, emoji, 0.004, 0.0, aimY = 0.3)
                assertEquals(a, f.decideFunction(x, y, emoji, 0.004, 0.0, aimY = 0.0), "no aim: the decision before")
                if (b == TapField.KEEP) assertEquals(TapField.KEEP, a, "the aim never keeps a touch the key gave away before ($x, $y)")
                if (y < emoji.cy - emoji.h / 4) { if (a == TapField.KEEP) topBefore++; if (b == TapField.KEEP) topAfter++ }
            }
            assertTrue(topAfter <= topBefore)
        }
        // in the unlikely-x context, pressed low, the key gives part of its top quarter to x
        val f = field(TapFieldParams.balanced(1.0), xUnlikely(), 0.25)
        var lost = 0
        grid(emoji, 3.0) { x, y -> if (y < emoji.cy - emoji.h / 4 && f.decideFunction(x, y, emoji, 0.004, 0.0, aimY = 0.3) == 'x'.code) lost++ }
        var lostBefore = 0
        grid(emoji, 3.0) { x, y -> if (y < emoji.cy - emoji.h / 4 && f.decideFunction(x, y, emoji, 0.004, 0.0) == 'x'.code) lostBefore++ }
        assertTrue(lost > lostBefore, "x takes more of the top with the aim low: $lostBefore -> $lost")
    }

    @Test fun theOddsOfTheKeyAboveAreReportedApart() {
        val f = field(TapFieldParams.balanced(1.0), xUnlikely(), 0.25)
        val o = DoubleArray(2)
        f.decideFunction(emoji.cx, emoji.cy - emoji.h / 2 + 4, emoji, 0.004, 0.0, odds = o)
        assertTrue(o[1] > Double.NEGATIVE_INFINITY && o[1] <= o[0], "the best neighbor above's odds, at most the best neighbor's: ${o.toList()}")
        val one = DoubleArray(1)
        f.decideFunction(emoji.cx, emoji.cy - emoji.h / 2 + 4, emoji, 0.004, 0.0, odds = one)
        assertEquals(o[0], one[0], "an array of one still gets the best neighbor's odds")
    }

    @Test fun theAimIsLearnedFromMeantPressesShrunkAndOnlyDownward() {
        assertEquals(0.0, FunctionKeys.aimY(0, 0.0))
        assertEquals(0.0, FunctionKeys.aimY(50, -10.0), "pressed high: the printed center")
        assertEquals(0.2 * 40 / 48, FunctionKeys.aimY(40, 0.2 * 40), 1e-9)
        assertEquals(FunctionKeys.AIM_MAX, FunctionKeys.aimY(1000, 900.0))
    }
}
