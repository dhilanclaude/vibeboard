// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Free keeps every key's middle (docs/engine-decoder.md, "Free keeps every key's middle"). Without the core, a confidently predicted key covered its
 * neighbors whole once the context weight was above about 0.65: the slip tail holds the touch evidence at a key's center to about 6 nats, while the
 * context term opens gamma x ln 10^4. With [TapFieldParams.FREE_CORE] a tap in the central 40 % of a printed key keeps the decision without context,
 * at any context weight and any prior. Synthetic geometry, priors and offsets.
 */
class FreeCoreTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val letters = ('a'..'z').map { it.code }
    private val gammas = listOf(0.2, 0.5, 0.8, 1.0, 1.2, 1.5, 2.0)

    /** [code] at 1 - 1e-4, every other key at the floor: the sharpest prior the function sees (a model's letter table that is sure) */
    private fun sharp(code: Int): KeyPrior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.9999 else 0.0 }, 0.0, 1)
    private fun randomPrior(r: Random): KeyPrior = when (r.nextInt(3)) {
        0 -> sharp(letters[r.nextInt(26)])
        1 -> KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (r.nextInt(3) == 0) 1e-6 else r.nextDouble() }, 0.0, 1)
        else -> KeyPrior(DoubleArray(KeyPrior.CODES.size) { Math.pow(r.nextDouble(), 12.0) }, 0.0, 1)
    }
    private fun field(prior: KeyPrior?, p: TapFieldParams, offsets: Map<Int, DoubleArray> = emptyMap(), sigma: Double = 0.22, slip: Double = 0.01) =
        TapField(geo, codes, { offsets[it] }, sigma, prior, p, sigmaYP = sigma * 1.14, slip = slip)
    private fun centre(c: Int) = geo.byCode[c]!!.let { doubleArrayOf(it.cx, it.cy) }

    /** the letters whose printed center goes to another key */
    private fun lostCentres(f: TapField): List<Char> = letters.filter { c -> val p = centre(c); f.decide(p[0], p[1], c) != c }.map { it.toChar() }

    /** share of the printed cell of [code] that the function gives to [code] (2 px grid) and how many cells of other letters it covers more than half of */
    private fun area(f: TapField, code: Int): Pair<Double, Int> {
        var own = 0; var mine = 0
        val taken = HashMap<Int, IntArray>()
        var x = 1.0
        while (x < geo.widthPx) {
            var y = 1.0
            while (y < 5 * geo.pitch) {
                val k = geo.keyAt(x, y)
                if (k != null && f.isCandidate(k.code)) {
                    val d = f.decide(x, y, k.code)
                    if (k.code == code) { own++; if (d == code) mine++ }
                    else if (k.isLetter) { val t = taken.getOrPut(k.code) { IntArray(2) }; t[0]++; if (d == code) t[1]++ }
                }
                y += 2.0
            }
            x += 2.0
        }
        return mine.toDouble() / own to taken.values.count { it[1] * 2 > it[0] }
    }

    @Test fun withoutTheCoreASurePredictionCoversWholeNeighbors() {
        // the state of the two screenshots: e (or v) predicted with the model's certainty
        for (c in listOf('e', 'v')) {
            val lines = ArrayList<String>()
            for (g in gammas) {
                val old = field(sharp(c.code), TapFieldParams.freeWithoutCore(g)); val new = field(sharp(c.code), TapFieldParams.free(g))
                val (_, coveredOld) = area(old, c.code); val (_, coveredNew) = area(new, c.code)
                lines += "gamma $g: centers lost ${lostCentres(old)} cells covered over half $coveredOld | with the cap and core: ${lostCentres(new)} $coveredNew"
                assertEquals(emptyList(), lostCentres(new), "core, $c, gamma $g"); assertEquals(0, coveredNew, "cap, $c, gamma $g")
                if (g <= 0.5) assertEquals(emptyList(), lostCentres(old), "the first context weight kept every center")
                if (g >= 1.0) assertTrue(lostCentres(old).size >= 2, "$c at gamma $g: the state of the report (neighbors covered) should reproduce")
            }
            println("FREECORE sure '$c':\n  " + lines.joinToString("\n  "))
        }
    }

    @Test fun aTapInTheCoreKeepsTheDecisionWithoutContextAtAnyGamma() {
        val r = Random(1127)
        var n = 0; var movedOutside = 0; var lostBefore = 0; var pointsBefore = 0
        for (trial in 0 until 120) {
            val g = gammas[trial % gammas.size]
            val offsets = HashMap<Int, DoubleArray>()
            if (trial % 2 == 1) for (k in geo.keys) if (k.isLetter || k.isDigit) offsets[k.code] = doubleArrayOf((r.nextDouble() - 0.5) * 0.3 * geo.pitch, (r.nextDouble() - 0.5) * 0.3 * geo.pitch)
            val sigma = 0.15 + 0.2 * r.nextDouble(); val slip = TapField.MAX_SLIP * r.nextDouble()
            val prior = randomPrior(r)
            val f = field(prior, TapFieldParams.free(g), offsets, sigma, slip); val zero = field(null, TapFieldParams.free(g), offsets, sigma, slip)
            val old = field(prior, TapFieldParams.freeWithoutCore(g), offsets, sigma, slip)
            for (k in geo.keys) {
                if (!f.isCandidate(k.code)) continue
                repeat(40) {
                    val x = k.cx + (r.nextDouble() - 0.5) * TapFieldParams.FREE_CORE * k.w; val y = k.cy + (r.nextDouble() - 0.5) * TapFieldParams.FREE_CORE * k.h
                    if (!f.inCore(x, y, k.code)) return@repeat
                    val z = zero.decide(x, y, k.code)
                    if (z == k.code) {
                        n++
                        assertEquals(k.code, f.decide(x, y, k.code), "core of ${k.code.toChar()} at ($x, $y), gamma $g, trial $trial")
                        pointsBefore++; if (old.decide(x, y, k.code) != k.code) lostBefore++
                    }
                }
            }
            // outside the cores the context still moves taps
            repeat(400) {
                val x = r.nextDouble() * geo.widthPx; val y = r.nextDouble() * 4 * geo.pitch
                val k = geo.keyAt(x, y) ?: return@repeat
                if (f.isCandidate(k.code) && !f.inCore(x, y, k.code) && f.decide(x, y, k.code) != zero.decide(x, y, k.code)) movedOutside++
            }
        }
        println("FREECORE core points (no-context decision = printed key) $n: all kept; before the core $lostBefore of $pointsBefore went to another key; " +
            "points outside the cores moved by the context: $movedOutside")
        assertTrue(n > 20000)
        assertTrue(lostBefore > 0, "the random priors should include states that took centers without the core")
        assertTrue(movedOutside > 1000)
    }

    @Test fun belowTheFirstWeightTheCoreChangesNothingAtTheCenters() {
        // at gamma 0.5 the slip tail already protected every center: the core only adds the ring between the center and the core's edge
        val r = Random(5)
        repeat(30) {
            val p = randomPrior(r)
            assertEquals(emptyList(), lostCentres(field(p, TapFieldParams.freeWithoutCore(0.5))))
            assertEquals(emptyList(), lostCentres(field(p, TapFieldParams.free(0.5))))
        }
    }

    /** label map of [f] on a [step] px grid over the keyboard (printed key per grid point) */
    private fun labelMap(f: TapField, step: Int): Triple<IntArray, Int, Int> {
        val w = (geo.widthPx / step).toInt(); val h = (geo.keys.maxOf { it.cy + it.h / 2 } / step).toInt()
        val g = IntArray(w * h)
        for (j in 0 until h) for (i in 0 until w) {
            val x = i * step + step / 2.0; val y = j * step + step / 2.0
            val k = geo.keyAt(x, y) ?: geo.keys.minByOrNull { (it.cx - x) * (it.cx - x) + (it.cy - y) * (it.cy - y) }!!
            g[j * w + i] = f.decide(x, y, k.code)
        }
        return Triple(g, w, h)
    }

    /**
     * The shapes of Free at the context weights the learner can apply: every letter keeps one piece (raster crumbs of up to 4 cells of 2 px aside) that
     * holds its own printed center, no letter covers more than half of another's cell, for priors sure of each letter and random ones, at the user-level
     * slip share (0.01) and three touch widths. Without the cap and the core (the state of the report) the same maps have pieces, slivers and keys without
     * any area. At the largest slip share the decision function takes (0.015) the cores still hold every center; the remaining extra pieces are printed.
     */
    @Test fun regionsAreOnePieceHoldingTheirCenter() {
        val r = Random(77)
        val priors = letters.map { sharp(it) } + List(26) { randomPrior(r) }
        val bad = ArrayList<String>(); var oldBad = 0; var oldNoArea = 0; var maxSlipBad = 0; var maps = 0
        for (g in listOf(0.5, 1.0, 2.0)) for (sg in listOf(0.18, 0.22, 0.3)) for ((pi, p) in priors.withIndex()) {
            val f = field(p, TapFieldParams.free(g), sigma = sg, slip = 0.01)
            val (m, w, h) = labelMap(f, 2)
            val res = RegionCheck.check(m, w, h, minWidth = 4, tipPx = 4, crumbsOk = true)
            val present = m.toHashSet(); maps++
            val lost = lostCentres(f); val noArea = letters.filter { it !in present }
            val covered = if (pi < 26) area(f, letters[pi]).second else 0
            if (res.problems.isNotEmpty() || lost.isNotEmpty() || noArea.isNotEmpty() || covered > 0)
                bad += "gamma $g sigma $sg prior $pi: ${res.problems.take(3)} centers lost $lost without area $noArea covered $covered"
            val old = field(p, TapFieldParams.freeWithoutCore(g), sigma = sg, slip = 0.01); val (mo, wo, ho) = labelMap(old, 2)
            if (RegionCheck.check(mo, wo, ho, minWidth = 4, tipPx = 4, crumbsOk = true).problems.isNotEmpty()) oldBad++
            oldNoArea += letters.count { it !in mo.toHashSet() }
            val fx = field(p, TapFieldParams.free(g), sigma = sg, slip = TapField.MAX_SLIP); val (mx, wx, hx) = labelMap(fx, 2)
            if (RegionCheck.check(mx, wx, hx, minWidth = 4, tipPx = 4, crumbsOk = true).problems.isNotEmpty()) maxSlipBad++
            assertEquals(emptyList(), lostCentres(fx), "slip ${TapField.MAX_SLIP}, gamma $g sigma $sg prior $pi")
        }
        println("FREECORE shapes: $maps maps; with the cap and core ${bad.size} with a problem; without them $oldBad maps with pieces or slivers and $oldNoArea letters without any area; at slip ${TapField.MAX_SLIP} $maxSlipBad maps with an extra piece")
        assertTrue(bad.isEmpty(), "${bad.size} maps:\n" + bad.take(10).joinToString("\n"))
        assertTrue(oldBad > 0 && oldNoArea > 0)
    }
}
