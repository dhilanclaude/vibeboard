// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The touch term with a tail ([TapFieldParams.tailWeight], docs/engine-decoder.md "A touch term with a tail"): off it is the function before; on, the borders
 * without context stay where they were between letters of equal widths, a tap deep in a neighbor's cell counts less against its aim, and Balanced and
 * Protected keep their guarantees (every key keeps its center and an area; a tap in the core keeps the decision without context) at every context weight
 * the learner can apply. Synthetic geometry, priors and offsets.
 */
class TapFieldTailTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val letters = ('a'..'z').map { it.code }

    private fun sharp(code: Int): KeyPrior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.9999 else 0.0 }, 0.0, 1)
    private fun randomPrior(r: Random): KeyPrior = when (r.nextInt(3)) {
        0 -> sharp(letters[r.nextInt(26)])
        1 -> KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (r.nextInt(3) == 0) 1e-6 else r.nextDouble() }, 0.0, 1)
        else -> KeyPrior(DoubleArray(KeyPrior.CODES.size) { Math.pow(r.nextDouble(), 12.0) }, 0.0, 1)
    }
    private fun field(prior: KeyPrior?, p: TapFieldParams, offsets: Map<Int, DoubleArray> = emptyMap(), sigma: Double = 0.22, slip: Double = 0.01) =
        TapField(geo, codes, { offsets[it] }, sigma, prior, p, sigmaYP = sigma * 1.14, slip = slip)
    private fun centre(c: Int) = geo.byCode[c]!!.let { doubleArrayOf(it.cx, it.cy) }
    private fun lostCentres(f: TapField): List<Char> = letters.filter { c -> val p = centre(c); f.decide(p[0], p[1], c) != c }.map { it.toChar() }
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

    @Test fun withoutTheTailTheFunctionIsTheOneBefore() {
        val r = Random(3)
        for (mode in listOf(TapMode.PROTECTED, TapMode.BALANCED, TapMode.FREE)) {
            val p = TapFieldParams.of(mode, 1.2)!!
            assertTrue(p.withTail(false) === p && !p.tail)
            val back = p.withTail(true).withTail(false)
            val prior = randomPrior(r)
            val a = field(prior, p); val b = field(prior, back)
            repeat(3000) {
                val x = r.nextDouble() * geo.widthPx; val y = r.nextDouble() * 4 * geo.pitch
                val k = geo.keyAt(x, y) ?: return@repeat
                assertEquals(a.decide(x, y, k.code), b.decide(x, y, k.code))
                assertEquals(a.logTouch(k.code, x, y), b.logTouch(k.code, x, y))
            }
        }
    }

    @Test fun withoutContextTheLetterBordersStay() {
        // equal widths for every letter and no slips (whose neighbor sets differ at the row ends): the border between two letters of a row is the same line with either touch term
        val g = field(null, TapFieldParams.free(1.0), slip = 0.0); val t = field(null, TapFieldParams.free(1.0).withTail(true), slip = 0.0)
        var n = 0; var differ = 0
        for (row in listOf("qwertyuiop", "asdfghjkl")) {
            val y = geo.byCode[row[0].code]!!.cy
            var x = geo.byCode[row.first().code]!!.cx
            while (x < geo.byCode[row.last().code]!!.cx) {
                val k = geo.keyAt(x, y)!!
                n++; if (g.decide(x, y, k.code) != t.decide(x, y, k.code)) differ++
                x += 0.5
            }
        }
        assertEquals(0, differ, "points of $n")
    }

    @Test fun aTapDeepInTheNeighborsCellCountsLessAgainstItsAim() {
        val g = field(null, TapFieldParams.free(1.0), slip = 0.0); val t = field(null, TapFieldParams.free(1.0).withTail(true), slip = 0.0)
        val e = geo.byCode['e'.code]!!; val r = geo.byCode['r'.code]!!
        fun llr(f: TapField, frac: Double): Double { val x = e.cx + frac * (r.cx - e.cx); return f.logTouch('e'.code, x, e.cy) - f.logTouch('r'.code, x, e.cy) }
        // at r's center the single Gaussian puts e 10 nats below r (sigma 0.22), the tail about 7
        assertTrue(llr(t, 1.0) > llr(g, 1.0) + 2.0, "tail ${llr(t, 1.0)} gauss ${llr(g, 1.0)}")
        // near the border the narrow part decides: the tail is at least as sure there
        assertTrue(llr(t, 0.4) >= llr(g, 0.4), "tail ${llr(t, 0.4)} gauss ${llr(g, 0.4)}")
        assertEquals(0.0, llr(t, 0.5), 1e-9)
    }

    @Test fun balancedAndProtectedKeepEveryCenterAndAnAreaWithTheTail() {
        val r = Random(77)
        val priors = letters.map { sharp(it) } + List(26) { randomPrior(r) }
        val bad = ArrayList<String>(); var maps = 0; var pieces = 0
        for (mode in listOf(TapMode.BALANCED, TapMode.PROTECTED)) for (g in listOf(0.5, 1.0, 2.0)) for (sg in listOf(0.18, 0.22, 0.3)) for ((pi, p) in priors.withIndex()) {
            val f = field(p, TapFieldParams.of(mode, g, tail = true)!!, sigma = sg, slip = 0.01)
            val (m, w, h) = labelMap(f, 3)
            maps++
            val present = m.toHashSet()
            val lost = lostCentres(f); val noArea = letters.filter { it !in present }
            val res = RegionCheck.check(m, w, h, minWidth = 4, tipPx = 4, crumbsOk = true)
            if (lost.isNotEmpty() || noArea.isNotEmpty()) bad += "$mode gamma $g sigma $sg prior $pi: centers lost $lost without area $noArea"
            if (mode == TapMode.BALANCED && res.problems.isNotEmpty()) pieces++
            // at the largest slip share the function takes the centers still hold
            assertEquals(emptyList(), lostCentres(field(p, TapFieldParams.of(mode, g, tail = true)!!, sigma = sg, slip = TapField.MAX_SLIP)), "$mode slip max gamma $g sigma $sg prior $pi")
        }
        println("TAILSHAPES $maps maps (Balanced and Protected with the tail): ${bad.size} with a lost center or a letter without area; Balanced maps with a small second piece or sliver: $pieces of ${maps / 2}")
        assertTrue(bad.isEmpty(), "${bad.size} maps:\n" + bad.take(10).joinToString("\n"))
        // the tail lets a sure key reach the border of two other keys within its reach (its wide part decays slowly): small second pieces, no lost key.
        // Owner's decision 2026-11-29: Balanced's cap 6 accepted with this many layouts with a second piece under the tail (cap 5: 16, bound 25 then). The bound
        // exists so that a later change cannot make it worse unnoticed.
        assertTrue(pieces <= 114, "second pieces in $pieces Balanced maps, bound 114")
    }

    @Test fun aTapInTheCoreKeepsTheDecisionWithoutContextWithTheTail() {
        val r = Random(1128)
        var n = 0
        for (trial in 0 until 80) {
            val g = listOf(0.2, 0.5, 1.0, 1.5, 2.0)[trial % 5]
            val mode = if (trial % 2 == 0) TapMode.BALANCED else TapMode.PROTECTED
            val sigma = 0.15 + 0.2 * r.nextDouble(); val slip = TapField.MAX_SLIP * r.nextDouble()
            val prior = randomPrior(r)
            val p = TapFieldParams.of(mode, g, tail = true)!!
            val f = field(prior, p, sigma = sigma, slip = slip); val zero = field(null, p, sigma = sigma, slip = slip)
            for (k in geo.keys) {
                if (!f.isCandidate(k.code)) continue
                repeat(20) {
                    val x = k.cx + (r.nextDouble() - 0.5) * 0.5 * k.w; val y = k.cy + (r.nextDouble() - 0.5) * 0.5 * k.h
                    if (!f.inCore(x, y, k.code) || zero.decide(x, y, k.code) != k.code) return@repeat
                    n++
                    assertEquals(k.code, f.decide(x, y, k.code), "$mode core of ${k.code.toChar()} gamma $g trial $trial")
                }
            }
        }
        assertTrue(n > 5000, "core points $n")
    }
}
