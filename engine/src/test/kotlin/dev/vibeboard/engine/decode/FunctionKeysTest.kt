// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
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
        // with no cap on the lead (docs section 211) the learned correction adds to the context's lead (section 209): the worst case is measured with none, with 2 nats and with the most it can learn;
        // the model's word on the emoji key adds too (section 210): with an emoji as unlikely as it can count, alone and with the most correction
        val low = 1 / FunctionKeys.EMOJI_DOWN
        for ((bias, minKept, fac) in listOf(Triple(0.0, MIN_KEPT_NO_BIAS, 1.0), Triple(2.0, MIN_KEPT, 1.0), Triple(FunctionKeys.BIAS_MAX, MIN_KEPT_MOST, 1.0),
                Triple(0.0, MIN_KEPT_NO_EMOJI, low), Triple(FunctionKeys.BIAS_MAX, MIN_KEPT_NO_EMOJI_MOST, low))) {
        val r = Random(11)
        var worst = 1.0; var where = ""; var digits = 0
        val off = { c: Int -> doubleArrayOf(((c * 37) % 60 - 30).toDouble(), ((c * 53) % 60 - 30).toDouble()) }
        for (g in listOf(0.5, 1.0, 2.0)) for (tail in listOf(false, true)) for (p in modes(g, tail)) for (s in listOf(0.15, 0.25, 0.35)) for (o in listOf<(Int) -> DoubleArray?>({ null }, off))
            for (pr in "azxmlp .,".map { sharp(it.code, 0) } + List(3) { random(r) }) {
                val f = field(p, pr, s, o)
                for (k in fns) {
                    var n = 0; var own = 0
                    grid(k, 9.0) { x, y ->
                        val c = f.decideFunction(x, y, k, 1e-4, bias, shareFactor = fac); n++
                        if (c == TapField.KEEP) own++ else if (c in 48..57) digits++
                        // the core: 40 % of the cell's width and height is inside the smooth core (u < 0.4)
                        if (max(abs(x - k.cx) / k.w, abs(y - k.cy) / k.h) < 0.16) assertEquals(TapField.KEEP, c, "the middle of ${k.code}")
                    }
                    if (own.toDouble() / n < worst) { worst = own.toDouble() / n; where = "key ${k.code} g $g tail $tail s $s" }
                }
            }
        println("FNKEYS smallest share of its cell a function key keeps with a correction of %.0f and the model's factor %.3f: %.3f (%s)".format(bias, fac, worst, where))
        assertEquals(0, digits)
        assertTrue(worst >= minKept, "bias %.0f factor %.3f: kept %.3f (%s)".format(bias, fac, worst, where))
        }
    }

    @Test fun whatAKeyTakesOfAFunctionKeyIsInOnePieceWithIt() {
        val r = Random(3); var tips = 0; var maps = 0; var bad = 0; var before = 0
        val w = geo.widthPx.toInt(); val step = 4
        // with and without the model's word on the key (section 210: an emoji as unlikely as it counts)
        for (fac in listOf(1.0, 1 / FunctionKeys.EMOJI_DOWN)) for (p in modes(1.0, true) + modes(1.0, false)) for (s in listOf(0.2, 0.3)) for (pr in listOf(sharp(32), sharp('x'.code), sharp('m'.code), random(r), random(r))) {
            val f = field(p, pr, s)
            val gw = w / step; val gh = 730 / step
            val g = IntArray(gw * gh); val g0 = IntArray(gw * gh)
            for (j in 0 until gh) for (i in 0 until gw) {
                val x = i * step + 2.0; val y = j * step + 2.0
                val k = geo.printedKey(x, y)
                val c = if (k.code < 0) f.decideFunction(x, y, k, 0.003, 0.0, shareFactor = fac).let { if (it == TapField.KEEP) k.code else it } else f.decide(x, y, k.code)
                g[j * gw + i] = c + 100; g0[j * gw + i] = (if (k.code < 0) k.code else c) + 100
            }
            // the pieces of the function keys and of the keys that took from them; minWidth 1: only islands count
            val res = RegionCheck.check(g, gw, gh, minWidth = 1, tipPx = 6, crumbsOk = true)
            // (Free's reach can leave islands among the letters under random priors: the same map without the function keys' part tells)
            val old = RegionCheck.check(g0, gw, gh, minWidth = 1, tipPx = 6, crumbsOk = true).problems.size
            before += old; bad += maxOf(0, res.problems.size - old); tips += res.tips; maps++
            if (res.problems.isNotEmpty()) println("FNKEYS ${p.capNats} s $s factor $fac: ${res.problems}")
        }
        println("FNKEYS $maps maps, $tips tips, $before islands without the option, $bad more with it")
        assertEquals(0, bad)
    }

    @Test fun aKeyThatSpilledOverTheKeyAcrossAnEdgeGoesOnIntoTheFunctionKey() {
        // docs section 213: where the point just across an edge is a key's that is not the key printed there (the bar over the bottom of c), the point just inside is
        // never the function key's: no sharp corner that the key goes around. Where the printed key has its edge, the function key may keep it.
        val r = Random(7); var spills = 0; var kept = 0
        val off = { c: Int -> doubleArrayOf(((c * 37) % 60 - 30).toDouble(), ((c * 53) % 60 - 30).toDouble()) }
        val e = TapField.ACROSS * geo.pitch
        for (p in modes(1.0, true) + modes(1.0, false)) for (s in listOf(0.2, 0.3)) for (o in listOf<(Int) -> DoubleArray?>({ null }, off))
            for (pr in listOf(sharp(32), sharp('x'.code), sharp('m'.code), sharp(','.code), random(r), random(r))) for (fac in listOf(1.0, 1 / FunctionKeys.EMOJI_DOWN)) {
                val f = field(p, pr, s, o)
                for (k in fns) for (sd in FunctionKeys.Side.entries) {
                    val along = if (sd == FunctionKeys.Side.TOP || sd == FunctionKeys.Side.BOTTOM) k.w else k.h
                    var t = 2.0
                    while (t < along - 2.0) {
                        val (ix, iy, ax, ay) = when (sd) {
                            FunctionKeys.Side.TOP -> listOf(k.cx - k.w / 2 + t, k.cy - k.h / 2 + 0.5, k.cx - k.w / 2 + t, k.cy - k.h / 2 - e)
                            FunctionKeys.Side.BOTTOM -> listOf(k.cx - k.w / 2 + t, k.cy + k.h / 2 - 0.5, k.cx - k.w / 2 + t, k.cy + k.h / 2 + e)
                            FunctionKeys.Side.LEFT -> listOf(k.cx - k.w / 2 + 0.5, k.cy - k.h / 2 + t, k.cx - k.w / 2 - e, k.cy - k.h / 2 + t)
                            FunctionKeys.Side.RIGHT -> listOf(k.cx + k.w / 2 - 0.5, k.cy - k.h / 2 + t, k.cx + k.w / 2 + e, k.cy - k.h / 2 + t)
                        }
                        t += 3.0
                        val across = geo.keyAt(ax, ay) ?: continue
                        if (!f.isCandidate(across.code) || across.code in 48..57) continue
                        val owner = f.decide(ax, ay, across.code)
                        if (owner == across.code || owner in 48..57) continue
                        // the end of a spill, where its margin and so the depth it takes go to 0 (thinner than the half pixel looked at): within one step of a point it does not have
                        val step = if (sd == FunctionKeys.Side.TOP || sd == FunctionKeys.Side.BOTTOM) doubleArrayOf(3.0, 0.0) else doubleArrayOf(0.0, 3.0)
                        if (listOf(-1.0, 1.0).any { g -> val bx = ax + g * step[0]; val by = ay + g * step[1]; geo.keyAt(bx, by)?.code != across.code || f.decide(bx, by, across.code) != owner }) continue
                        spills++
                        if (f.decideFunction(ix, iy, k, 0.003, 0.0, shareFactor = fac) == TapField.KEEP) { kept++; println("FNKEYS kept a spilled edge: key ${k.code} $sd at (%.1f, %.1f), $owner over ${across.code}".format(ix, iy)) }
                    }
                }
            }
        println("FNKEYS edge points whose outside a key spilled over: $spills, kept by the function key: $kept")
        assertTrue(spills > 100, "the priors make spills"); assertEquals(0, kept)
    }

    // ---- docs section 214: the emoji key competes as a key, in its own cell

    private fun asKey(p: TapFieldParams, pr: KeyPrior, s: Double, pE: Double, off: (Int) -> DoubleArray? = { null }, ox: Double = 0.0, oy: Double = 0.0) =
        field(p, pr, s, off).withKey(emoji.code, pE, ox, oy)
    private fun keptAsKey(f: TapField): Int { var n = 0; grid(emoji, 3.0) { x, y -> if (f.decide(x, y, emoji.code) == emoji.code) n++ }; return n }

    @Test fun asAKeyTheEmojiKeyKeepsMoreTheLikelierItIsAndItsMiddleWithACore() {
        for (p in listOf(TapFieldParams.balanced(1.0).withTail(true), TapFieldParams.protected(1.0), TapFieldParams.free(1.0))) for (pr in listOf(xUnlikely(), sharp(32), random(Random(2)))) {
            val ks = listOf(1e-5, 1e-4, 1e-3, 1e-2, 0.1, 0.5).map { keptAsKey(asKey(p, pr, 0.25, it)) }
            println("FNKEYS as a key, cap ${p.capNats}: kept by probability 1e-5..0.5: $ks")
            for (i in 1 until ks.size) assertTrue(ks[i] >= ks[i - 1], "the likelier, the more it keeps: $ks")
            if (p.capNats == TapFieldParams.BALANCED_CAP) grid(emoji, 3.0) { x, y ->
                if (max(abs(x - emoji.cx) / emoji.w, abs(y - emoji.cy) / emoji.h) < 0.16) assertEquals(emoji.code, asKey(p, pr, 0.25, 1e-5).decide(x, y, emoji.code), "Balanced's core keeps the middle")
            }
        }
    }

    @Test fun asAKeyTheEmojiKeyChangesNoLettersCellAndNeverWinsOutsideItsOwn() {
        val r = Random(4)
        for (p in modes(1.0, true)) for (pr in listOf(xUnlikely(), sharp(32), sharp(','.code), random(r))) for (pE in listOf(1e-4, 0.01, 0.3)) {
            val plain = field(p, pr, 0.25); val f = plain.withKey(emoji.code, pE, 0.0, 0.0)
            var y = 450.0
            while (y < 730.0) { var x = 2.0
                while (x < geo.widthPx) { val k = geo.printedKey(x, y)
                    if (k.code >= 0 && plain.isCandidate(k.code)) assertEquals(plain.decide(x, y, k.code), f.decide(x, y, k.code), "a letter's cell as before at ($x, $y)")
                    x += 7.0 }
                y += 7.0 }
        }
    }

    @Test fun asAKeyTheEmojiKeysBorderGoesOnIntoTheKeysAroundIt() {
        // where the emoji key does not keep a point of its edge, the key there is the one just across (decided as a touch on the key printed across): its region goes
        // on with no step. Where it keeps a point whose outside is another key's than the printed one, its probability there is above that key's (the user's rule: then
        // the prior is too high); those are counted, not failed
        val r = Random(9); var lost = 0; var step = 0; var walls = 0; var kink = 0; var n = 0; val wallKinds = HashMap<String, Int>(); val stepKinds = HashMap<String, Int>()
        val e = TapField.ACROSS * geo.pitch
        val off = { c: Int -> doubleArrayOf(((c * 37) % 60 - 30).toDouble(), ((c * 53) % 60 - 30).toDouble()) }
        for (p in modes(1.0, true) + modes(1.0, false)) for (s in listOf(0.2, 0.3)) for (o in listOf<(Int) -> DoubleArray?>({ null }, off))
            for (pr in listOf(sharp(32), sharp('x'.code), sharp(','.code), xUnlikely(), random(r), random(r))) for (pE in listOf(1e-4, 3e-3)) {
                val plain = field(p, pr, s, o); val f = plain.withKey(emoji.code, pE, 0.0, 0.0)
                for (sd in FunctionKeys.Side.entries) {
                    val along = if (sd == FunctionKeys.Side.TOP || sd == FunctionKeys.Side.BOTTOM) emoji.w else emoji.h
                    var t = 2.0
                    while (t < along - 2.0) {
                        val q = when (sd) {
                            FunctionKeys.Side.TOP -> doubleArrayOf(emoji.cx - emoji.w / 2 + t, emoji.cy - emoji.h / 2 + 0.5, emoji.cx - emoji.w / 2 + t, emoji.cy - emoji.h / 2 - e)
                            FunctionKeys.Side.BOTTOM -> doubleArrayOf(emoji.cx - emoji.w / 2 + t, emoji.cy + emoji.h / 2 - 0.5, emoji.cx - emoji.w / 2 + t, emoji.cy + emoji.h / 2 + e)
                            FunctionKeys.Side.LEFT -> doubleArrayOf(emoji.cx - emoji.w / 2 + 0.5, emoji.cy - emoji.h / 2 + t, emoji.cx - emoji.w / 2 - e, emoji.cy - emoji.h / 2 + t)
                            FunctionKeys.Side.RIGHT -> doubleArrayOf(emoji.cx + emoji.w / 2 - 0.5, emoji.cy - emoji.h / 2 + t, emoji.cx + emoji.w / 2 + e, emoji.cy - emoji.h / 2 + t)
                        }
                        t += 3.0
                        val across = geo.keyAt(q[2], q[3]) ?: continue
                        if (!plain.isCandidate(across.code) || across.code in 48..57) continue
                        n++
                        val out = plain.decide(q[2], q[3], across.code)
                        val inside = f.decide(q[0], q[1], emoji.code)
                        if (inside != emoji.code) { lost++
                            if (inside != out) {
                                // the letters' walls: a key not beside the key printed across may not take a touch there (it is past the emoji key), so their border runs along the edge
                                if (!TapField.adjacent(geo.byCode[inside]!!, across, geo.pitch)) { walls++; wallKinds.merge("$sd ${inside}/${out}", 1, Int::plus) }
                                else { step++; stepKinds.merge("$sd ${inside}/${out}", 1, Int::plus); println("FNKEYS as a key: a step at ($sd %.1f, %.1f): $inside inside, $out across ${across.code}".format(q[0], q[1])) }
                            } }
                        else if (out != across.code) kink++
                    }
                }
            }
        println("FNKEYS as a key: $n edge points, $lost lost, $walls along a wall of the letters' rule, $step others to another key than across, $kink kept under another key's spill")
        println("FNKEYS as a key: walls (side inside/outside) $wallKinds; others $stepKinds")
        assertTrue(lost > 100); assertTrue(step <= lost / 100, "lost points go on from across: $step of $lost")
    }

    @Test fun asAKeyWhatTheEmojiKeyLosesIsInOnePieceWithTheKeysThatTakeIt() {
        val r = Random(3); var bad = 0; var maps = 0
        val w = geo.widthPx.toInt(); val step = 4
        for (pE in listOf(1e-4, 3e-3)) for (p in modes(1.0, true) + modes(1.0, false)) for (s in listOf(0.2, 0.3)) for (pr in listOf(sharp(32), sharp('x'.code), sharp('m'.code), random(r), random(r))) {
            val plain = field(p, pr, s); val f = plain.withKey(emoji.code, pE, 0.0, 0.0)
            val gw = w / step; val gh = 730 / step
            val g = IntArray(gw * gh); val g0 = IntArray(gw * gh)
            for (j in 0 until gh) for (i in 0 until gw) {
                val x = i * step + 2.0; val y = j * step + 2.0
                val k = geo.printedKey(x, y)
                val c = if (k.code == emoji.code) f.decide(x, y, k.code) else if (k.code < 0) k.code else plain.decide(x, y, k.code)
                g[j * gw + i] = c + 100; g0[j * gw + i] = (if (k.code < 0) k.code else c) + 100
            }
            val res = RegionCheck.check(g, gw, gh, minWidth = 1, tipPx = 6, crumbsOk = true)
            val old = RegionCheck.check(g0, gw, gh, minWidth = 1, tipPx = 6, crumbsOk = true).problems.size
            bad += maxOf(0, res.problems.size - old); maps++
            if (res.problems.size > old) println("FNKEYS as a key ${p.capNats} s $s pE $pE: ${res.problems}")
        }
        println("FNKEYS as a key: $maps maps, $bad more islands")
        assertEquals(0, bad)
    }

    @Test fun asAKeyAKeyPressedLowGivesUpItsTop() {
        val f0 = asKey(TapFieldParams.balanced(1.0).withTail(true), xUnlikely(), 0.25, 1e-3)
        val f1 = asKey(TapFieldParams.balanced(1.0).withTail(true), xUnlikely(), 0.25, 1e-3, oy = 0.25 * emoji.h)
        var top0 = 0; var top1 = 0; var bot0 = 0; var bot1 = 0
        grid(emoji, 3.0) { x, y ->
            val a = f0.decide(x, y, emoji.code) == emoji.code; val b = f1.decide(x, y, emoji.code) == emoji.code
            if (y < emoji.cy - emoji.h / 4) { if (a) top0++; if (b) top1++ } else if (y > emoji.cy + emoji.h / 4) { if (a) bot0++; if (b) bot1++ }
        }
        println("FNKEYS as a key, pressed low: top $top0 -> $top1, bottom $bot0 -> $bot1")
        assertTrue(top1 < top0, "its top goes"); assertTrue(bot1 >= bot0, "its bottom stays or grows")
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
        var worstLost = 0.0; var worstWrong = 0.0; var fewSaved = 0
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
            println("FNKEYS sim tail $tail sd %.2f p %.1f share %.4f: emoji taps lost %.1f%%, slips into emoji saved %.0f%% of %d (to another key %d)".format(s, pn, share, 100.0 * lost / n, 100.0 * saved / maxOf(1, slips), slips, wrong))
            worstLost = max(worstLost, lost.toDouble() / n); worstWrong = max(worstWrong, wrong.toDouble() / maxOf(1, slips))
            if (saved <= (if (share > 0.01) 0.2 else 0.45) * slips) fewSaved++   // a key often pressed on purpose gives up little to a neighbor that is not expected
        }
        println("FNKEYS sim worst: meant emoji taps lost %.1f%%, slips to a third key %.1f%%, settings that catch few slips %d".format(100 * worstLost, 100 * worstWrong, fewSaved))
        assertTrue(worstLost < SIM_MAX_LOST, "emoji taps lost"); assertEquals(0, fewSaved, "slips saved"); assertTrue(worstWrong < 0.05, "slips to a third key")
    }

    private companion object { const val SIM_MAX_LOST = 0.45; const val MIN_KEPT_NO_BIAS = 0.2; const val MIN_KEPT = 0.19; const val MIN_KEPT_MOST = 0.18; const val MIN_KEPT_NO_EMOJI = 0.18; const val MIN_KEPT_NO_EMOJI_MOST = 0.18 }

    // ---- the emoji key's top: the key above learns from the slips that go up, and the key's own term follows where it is pressed

    /** a context in which x (the key above the emoji key) is unlikely, the space bar likely and the comma possible */
    private fun xUnlikely() = KeyPrior(DoubleArray(KeyPrior.CODES.size) { when (KeyPrior.CODES[it]) { 'x'.code -> 0.002; 32 -> 0.5; 44 -> 0.05; else -> 0.01 } }, 0.0, 1)
    private val xKey get() = geo.keys.first { it.code == 'x'.code }

    @Test fun theKeyAboveIsTheOneAboveTheTopEdge() {
        assertTrue(TapField.adjacent(emoji, xKey, geo.pitch) && xKey.cy < emoji.cy - emoji.h / 2, "x is the emoji key's neighbor above in this geometry")
    }

    @Test fun theCorrectionOfTheKeyAboveLetsItTakeTheTopOrTheKeyThatHasItsEdgeThere() {
        val xKey = geo.byCode['x'.code]!!
        var corner = 0
        for (p in modes(1.0, false)) {
            val f = field(p, xUnlikely(), 0.25)
            var before = 0; var after = 0
            grid(emoji, 3.0) { x, y ->
                val a = f.decideFunction(x, y, emoji, 0.004, 0.0)
                val b = f.decideFunction(x, y, emoji, 0.004, 0.0, biasUp = 2.0)
                if (a == 'x'.code) before++
                if (b == 'x'.code) after++
                // x takes more; where the bottom of x's cell above the touch is another key's (the bar's, which the context expects), that key goes on into the
                // function key instead (docs section 212: no corner kept that x's region is cut off from)
                val e = 0.01 * geo.pitch
                val edge = f.decide(x.coerceIn(xKey.cx - xKey.w / 2 + e, xKey.cx + xKey.w / 2 - e), xKey.cy + xKey.h / 2 - e, 'x'.code)
                if (a != b) assertEquals(if (edge == 'x'.code) 'x'.code else edge, b, "with the key above's correction x, or the key that has its edge, takes more ($x, $y): $p")
                if (b == 32 && y < emoji.cy - emoji.h / 4) corner++
                if (b == 'x'.code) assertTrue(y < emoji.cy, "x takes from the top half only ($x, $y)")
                // a correction of the key above below the plain one changes nothing: it gets the larger of the two
                assertEquals(a, f.decideFunction(x, y, emoji, 0.004, 0.0, biasUp = -2.0))
                assertEquals(f.decideFunction(x, y, emoji, 0.004, 1.0), f.decideFunction(x, y, emoji, 0.004, 1.0, biasUp = 0.5))
            }
            assertTrue(after > before, "the slips that went up let x take part of the top: $before -> $after ($p)")
        }
        println("FNKEYS touches in the emoji key's top quarter the bar takes: $corner")
        assertTrue(corner > 0, "the bar, which has the bottom of x's cell at the corner, takes the corner")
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

    // ---- docs section 209: the learned correction, and the edges that move in where the slips land; section 211: no cap on the lead

    @Test fun theLeadOverAFunctionKeyHasNoCapAndALearnedCorrectionAddsToIt() {
        // two contexts that both put the space bar far above the key: with the cap of 2 nats (before section 211) they took the same; now the surer one takes more
        fun bar(pSpace: Double, bias: Double): Int {
            val pr = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == 32) pSpace else (1 - pSpace) / (KeyPrior.CODES.size - 1) }, 0.0, 1)
            val f = field(TapFieldParams.balanced(1.0).withTail(true), pr, 0.25)
            var n = 0; grid(emoji, 3.0) { x, y -> if (f.decideFunction(x, y, emoji, 0.001, bias) == 32) n++ }; return n
        }
        assertTrue(bar(0.9999, 0.0) > bar(0.3, 0.0), "no cap: a surer context takes more: ${bar(0.3, 0.0)} -> ${bar(0.9999, 0.0)}")
        assertTrue(bar(0.3, 2.0) > bar(0.3, 0.0), "a correction learned from slips adds: ${bar(0.3, 0.0)} -> ${bar(0.3, 2.0)}")
        // the most correction leaves the key no more than 2 nats do (the correction lifts every neighbor, so the bar alone may get a little less of it)
        val f = field(TapFieldParams.balanced(1.0).withTail(true), KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == 32) 0.9999 else 0.0001 / (KeyPrior.CODES.size - 1) }, 0.0, 1), 0.25)
        fun kept(bias: Double): Int { var n = 0; grid(emoji, 3.0) { x, y -> if (f.decideFunction(x, y, emoji, 0.001, bias) == TapField.KEEP) n++ }; return n }
        assertTrue(kept(FunctionKeys.BIAS_MAX) <= kept(2.0), "kept with the most correction ${kept(FunctionKeys.BIAS_MAX)}, with 2 nats ${kept(2.0)}")
        assertEquals(FunctionKeys.EDGE_BANDS * FunctionKeys.EDGE_BAND, FunctionKeys.INSET_MAX, 1e-12)
        assertEquals(4.0, FunctionKeys.BIAS_MAX); assertEquals(FunctionKeys.BIAS_MAX, FunctionKeys.bias(100_000, 0.0))
    }

    // ---- docs section 210: the model's chance of an emoji

    @Test fun theModelsChanceOfAnEmojiScalesTheEmojiKeysShareAroundItsLearnedMean() {
        val k = FunctionKeys.Kind.EMOJI
        val norm0 = FunctionKeys.emojiNorm(0, 0)
        assertEquals(FunctionKeys.EMOJI_USUAL.pow(FunctionKeys.EMOJI_POWER), norm0, 1e-12)
        // not known: nothing changes
        assertEquals(1.0, FunctionKeys.emojiFactor(Double.NaN, norm0)); assertEquals(1.0, FunctionKeys.emojiFactor(-1.0, norm0))
        // the usual chance: the share as learned; ten times less: less than half; very unlikely: an eighth at most; likely: more (bounded by the share's own bound)
        assertEquals(1.0, FunctionKeys.emojiFactor(FunctionKeys.EMOJI_USUAL, norm0), 1e-9)
        assertEquals(10.0.pow(-FunctionKeys.EMOJI_POWER), FunctionKeys.emojiFactor(FunctionKeys.EMOJI_USUAL / 10, norm0), 1e-9)
        assertEquals(1 / FunctionKeys.EMOJI_DOWN, FunctionKeys.emojiFactor(1e-12, norm0), 1e-12)
        assertTrue(FunctionKeys.emojiFactor(1e-2, norm0) > 10.0)
        // the mean is learned: a user whose word starts are mostly emoji-poor gets that as the neutral point, so the share stays the share on average
        val ps = List(1000) { if (it % 10 == 0) 1e-3 else 3e-6 }
        val sum = ps.sumOf { Math.round(it.pow(FunctionKeys.EMOJI_POWER) * FunctionKeys.EMOJI_SCALE) }
        val norm = FunctionKeys.emojiNorm(ps.size.toLong(), sum)
        val mean = ps.sumOf { FunctionKeys.emojiFactor(it, norm) } / ps.size
        assertEquals(1.0, mean, 0.05, "the factor's mean over this user's word starts")
        assertTrue(FunctionKeys.emojiFactor(3e-6, norm) < 0.6 && FunctionKeys.emojiFactor(1e-3, norm) > 2.0)
    }

    @Test fun anEmojiKeyTheModelSeesNoEmojiForKeepsLessOfItsCell() {
        val norm = FunctionKeys.emojiNorm(0, 0)
        fun prior(vararg ps: Pair<Char, Double>) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> ps.firstOrNull { it.first.code == KeyPrior.CODES[i] }?.second ?: 0.02 }, 0.0, 0)
        // a word start (c and x as letters begin words, the space bar unlikely) and the end of a word (the space bar and the comma likely)
        var lessSomewhere = 0
        for (pr in listOf(prior('c' to 0.05, 'x' to 0.002, ' ' to 0.01), prior(' ' to 0.5, ',' to 0.08, 'c' to 0.01, 'x' to 0.001))) for (p in modes(1.0, true)) {
            val f = field(p, pr, 0.25)
            fun dec(x: Double, y: Double, chance: Double) = f.decideFunction(x, y, emoji, FunctionKeys.Kind.EMOJI.start, 0.0, shareFactor = FunctionKeys.emojiFactor(chance, norm))
            fun kept(chance: Double): Int { var n = 0; grid(emoji, 2.0) { x, y -> if (dec(x, y, chance) == TapField.KEEP) n++ }; return n }
            val unlikely = kept(1e-7); val usual = kept(FunctionKeys.EMOJI_USUAL); val likely = kept(1e-2)
            println("FNKEYS emoji key keeps (of ${grid2(emoji)}) with the model's chance 1e-7 / usual / 1e-2: $unlikely / $usual / $likely")
            // (the island guard makes it not quite monotone: a key that would lead a little more may lose the touch as no piece of its region, a few pixels)
            val slack = grid2(emoji) / 200
            assertTrue(unlikely <= usual + slack && usual <= likely + slack, "$unlikely $usual $likely")
            if (unlikely < usual) lessSomewhere++
            // the middle stays
            assertEquals(TapField.KEEP, dec(emoji.cx, emoji.cy, 1e-12))
        }
        assertTrue(lessSomewhere >= 5, "an unlikely emoji shrinks the key ($lessSomewhere of 6)")
    }
    private fun grid2(k: Key): Int { var n = 0; grid(k, 2.0) { _, _ -> n++ }; return n }

    @Test fun theSidesDepthsAndBandsOfAnEdge() {
        assertEquals(FunctionKeys.Side.TOP, FunctionKeys.side(emoji, xKey))
        assertEquals(FunctionKeys.Side.RIGHT, FunctionKeys.side(emoji, geo.byCode[32]!!))
        assertEquals(FunctionKeys.Side.LEFT, FunctionKeys.side(emoji, geo.byCode[','.code]!!))
        assertEquals(0.05, FunctionKeys.depth(FunctionKeys.Side.TOP, 0.0, -0.45), 1e-12); assertEquals(0.95, FunctionKeys.depth(FunctionKeys.Side.BOTTOM, 0.0, -0.45), 1e-12)
        assertEquals(0.2, FunctionKeys.depth(FunctionKeys.Side.RIGHT, 0.3, 0.0), 1e-12); assertEquals(0.8, FunctionKeys.depth(FunctionKeys.Side.LEFT, 0.3, 0.0), 1e-12)
        assertEquals(0, FunctionKeys.band(0.0)); assertEquals(1, FunctionKeys.band(0.15)); assertEquals(2, FunctionKeys.band(0.29)); assertEquals(-1, FunctionKeys.band(0.3)); assertEquals(-1, FunctionKeys.band(-0.01))
        assertEquals(0.3, FunctionKeys.INSET_MAX, 1e-12)
        fun l(vararg v: Long) = v
        assertEquals(0.0, FunctionKeys.inset(l(0, 0, 0), l(0, 0, 0)))
        assertEquals(0.0, FunctionKeys.inset(l(2, 0, 0), l(0, 0, 0)), "two slips are not more than the assumed meant presses")
        assertEquals(0.1, FunctionKeys.inset(l(3, 0, 0), l(0, 0, 0)), 1e-12)
        assertEquals(0.2, FunctionKeys.inset(l(1, 6, 0), l(0, 1, 9)), 1e-12, "the band nearer the edge goes with a deeper one")
        assertEquals(0.0, FunctionKeys.inset(l(3, 0, 0), l(2, 0, 0)))
        assertEquals(0.3, FunctionKeys.inset(l(0, 0, 9), l(5, 5, 0)), 1e-12)
        val ins = DoubleArray(4).also { it[FunctionKeys.Side.TOP.ordinal] = 0.2; it[FunctionKeys.Side.RIGHT.ordinal] = 0.1 }
        assertEquals(1 shl FunctionKeys.Side.TOP.ordinal, FunctionKeys.insetSides(ins, 0.0, -0.35))
        assertEquals((1 shl FunctionKeys.Side.TOP.ordinal) or (1 shl FunctionKeys.Side.RIGHT.ordinal), FunctionKeys.insetSides(ins, 0.45, -0.45))
        assertEquals(0, FunctionKeys.insetSides(ins, 0.0, -0.25)); assertEquals(0, FunctionKeys.insetSides(ins, 0.35, 0.0))
    }

    private fun insets(top: Double = 0.0, left: Double = 0.0, right: Double = 0.0) = DoubleArray(4).also {
        it[FunctionKeys.Side.TOP.ordinal] = top; it[FunctionKeys.Side.LEFT.ordinal] = left; it[FunctionKeys.Side.RIGHT.ordinal] = right
    }

    @Test fun aTouchInAnInsetGoesToAKeyOnThatSideAndNothingElseChanges() {
        // where the space bar is likely it owns the bottom of the letters above too, and the inset follows it there; with x or e the keys above have their bottom edge
        val eLikely = KeyPrior(DoubleArray(KeyPrior.CODES.size) { when (KeyPrior.CODES[it]) { 'e'.code -> 0.3; 32 -> 0.02; else -> 0.02 } }, 0.0, 1)
        val aboveOwnTheirEdge = listOf(sharp('x'.code), eLikely)
        for (p in modes(1.0, false) + modes(1.0, true)) for (pr in listOf(xUnlikely(), sharp(32)) + aboveOwnTheirEdge) {
            val f = field(p, pr, 0.25)
            val ins = insets(top = 0.3, right = 0.1)
            var top = 0; var topAbove = 0
            val e = 0.01 * geo.pitch
            grid(emoji, 3.0) { x, y ->
                val a = f.decideFunction(x, y, emoji, 0.004, 0.0)
                val b = f.decideFunction(x, y, emoji, 0.004, 0.0, inset = ins)
                assertEquals(a, f.decideFunction(x, y, emoji, 0.004, 0.0, inset = DoubleArray(4)), "no inset: the decision before")
                val fx = (x - emoji.cx) / emoji.w; val fy = (y - emoji.cy) / emoji.h
                if (FunctionKeys.insetSides(ins, fx, fy) == 0) assertEquals(a, b, "outside the insets nothing changes ($x, $y) $p")
                else if (FunctionKeys.insetSides(ins, fx, fy) == 1 shl FunctionKeys.Side.TOP.ordinal) {
                    // only the top inset: the key that has the point straight above the top edge, or the key keeps it
                    val py = emoji.cy - emoji.h / 2 - e; val above = geo.keyAt(x, py)!!
                    assertTrue(b == TapField.KEEP || b == f.decide(x, py, above.code), "the top inset goes to the key across the edge ($x, $y): $b $p")
                    top++
                    if (b != TapField.KEEP && FunctionKeys.side(emoji, geo.byCode[b]!!) == FunctionKeys.Side.TOP) topAbove++
                }
                if (b == TapField.KEEP) assertEquals(TapField.KEEP, a, "an inset never gives the key a touch ($x, $y)")
            }
            if (pr in aboveOwnTheirEdge) assertTrue(topAbove > top / 2, "most of the top inset went to the keys above: $topAbove of $top ($p)")
        }
    }

    @Test fun whatTheInsetsGiveAwayIsInOnePieceWithTheKeysThatTakeIt() {
        // a step of 2 px: a touch in an inset joins the point 1 px across the edge, and specks the ordinary decision already leaves there (Free with a near-certain letter) show in both maps
        val r = Random(7); var bad = 0; var maps = 0
        val w = geo.widthPx.toInt(); val step = 2
        val ins = insets(top = 0.3, left = 0.2, right = 0.2)
        for (p in modes(1.0, true) + modes(1.0, false)) for (s in listOf(0.2, 0.3)) for (pr in listOf(sharp(32), sharp('x'.code), sharp('m'.code), xUnlikely(), random(r))) {
            val f = field(p, pr, s)
            val gw = w / step; val gh = 730 / step
            val g = IntArray(gw * gh); val g0 = IntArray(gw * gh)
            for (j in 0 until gh) for (i in 0 until gw) {
                val x = i * step + 1.0; val y = j * step + 1.0
                val k = geo.printedKey(x, y)
                val c = if (k.code < 0) f.decideFunction(x, y, k, 0.003, 0.0, inset = ins).let { if (it == TapField.KEEP) k.code else it } else f.decide(x, y, k.code)
                g[j * gw + i] = c + 100; g0[j * gw + i] = (if (k.code < 0) k.code else c) + 100
            }
            val res = RegionCheck.check(g, gw, gh, minWidth = 1, tipPx = 12, crumbsOk = true)
            // the map without the insets with every speck counted: an inset may extend a speck the ordinary decision leaves at the edge (it joins the point across), never make a new piece
            val old = RegionCheck.check(g0, gw, gh, minWidth = 1, tipPx = 0, crumbsOk = false).problems.size
            if (res.problems.size > old) {
                println("FNKEYS inset ${p.capNats} s $s: ${res.problems}")
                bad += res.problems.size - old
                // the grid samples the point across the edge only to within a pixel: where a border of the ordinary decision passes between the two (a sub-pixel coincidence), one row
                // of the inset may look cut off. Such a row is small; a piece of real size is a failure whatever the count
                for (pr in res.problems) { val px = Regex("second piece of (\\d+) px").find(pr)?.groupValues?.get(1)?.toInt(); assertTrue(px != null && px <= 40, "an inset made a piece: $pr") }
            }
            maps++
        }
        println("FNKEYS insets: $maps maps, $bad more islands (small rows only)")
        assertTrue(bad * 20 <= maps, "at most one small row in 20 maps: $bad in $maps")
    }
}
