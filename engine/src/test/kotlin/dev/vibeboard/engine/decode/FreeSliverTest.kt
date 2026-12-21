// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * No slivers in Free (docs/engine-decoder.md, "No slivers in Free"). Free has neither a cap nor a core, and a key the context is sure of covers the centers of its neighbors through the slip share: a
 * neighbor is then left a strip or a crumb of a millimeter or two, two nearly parallel lines on the screen that nobody can hit (a keyboard with learned key centers had one in about a quarter of the
 * pictures). [TapFieldParams.sliverMin] gives such a key no region at all. Synthetic: a state like a long-learned one (every letter's center moved by up to a third of a key), the touch widths of a
 * practiced typist, the largest slip share, sure and mixed priors, and the region map of each state over the whole keyboard, as the key-shape picture is.
 */
class FreeSliverTest {
    private val geo = KeyboardGeometry.standard()
    private val codes = TapField.candidates(geo)
    private val letters = ('a'..'z').map { it.code }
    private val pitch = geo.pitch
    private val step = 3
    private val offsets: Map<Int, DoubleArray> = Random(20261221L).let { r -> letters.associateWith { doubleArrayOf((r.nextDouble() * 2 - 1) * 0.33 * pitch, (r.nextDouble() * 2 - 1) * 0.22 * pitch) } }

    private fun field(prior: KeyPrior?, p: TapFieldParams) = TapField(geo, codes, { offsets[it] }, 0.23, prior, p, sigmaYP = 0.26, slip = TapField.MAX_SLIP)

    /** [code] at 1 - 1e-4, every other key at the floor */
    private fun sharp(code: Int): KeyPrior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.9999 else 1e-6 }, 0.0, 1)

    /** a context: two or three letters share most of the probability (a prefix of a word the model knows in a few spellings), every other key sits near the floor */
    private fun mixed(r: Random): KeyPrior {
        val lead = (0 until 2 + r.nextInt(2)).map { letters[r.nextInt(26)] }
        val w = lead.associateWith { 0.2 + r.nextDouble() }
        val sum = w.values.sum()
        return KeyPrior(DoubleArray(KeyPrior.CODES.size) { w[KeyPrior.CODES[it]]?.let { v -> 0.999 * v / sum } ?: (1e-5 * (1 + r.nextDouble())) }, 0.0, 1)
    }

    private fun contexts(): List<KeyPrior> {
        val r = Random(7)
        return letters.map { sharp(it) } + List(40) { mixed(r) }
    }

    private val gammas = listOf(1.0, 1.233, 2.0)

    /** a letter whose whole region is narrower than this many key pitches (about 1.9 mm on a phone) is a sliver; the guard covers every region without a disk of a third of a key, so none is left */
    private val SLIM = 0.3

    private fun labelMap(f: TapField): Triple<IntArray, Int, Int> {
        val w = (geo.widthPx / step).toInt(); val h = (geo.keys.maxOf { it.cy + it.h / 2 } / step).toInt()
        val g = IntArray(w * h)
        for (j in 0 until h) for (i in 0 until w) {
            val x = i * step + step / 2.0; val y = j * step + step / 2.0
            val k = geo.keyAt(x, y) ?: geo.keys.minByOrNull { (it.cx - x) * (it.cx - x) + (it.cy - y) * (it.cy - y) }!!
            g[j * w + i] = f.decide(x, y, k.code)
        }
        return Triple(g, w, h)
    }

    /** the letters whose whole region is narrower than [frac] of a key (no disk that wide fits in it; a letter with no region at all is not counted: covering is what Free does) */
    private fun slimLetters(g: IntArray, w: Int, h: Int, frac: Double): List<Char> =
        Thin.inradii(g, w, h, Int.MIN_VALUE).filter { it.key in letters && 2 * it.value * step < frac * pitch }.keys.map { it.toChar() }

    private class Row(val slimOff: List<Char>, val slimOn: List<Char>, val changed: Int, val cells: Int, val dead: Int, val slimNoSlip: List<Char>)

    private fun rows(): List<Row> {
        val cs = contexts()
        val cases = ArrayList<Pair<KeyPrior, Double>>()
        for (p in cs) for (g in gammas) cases += p to g
        return Sweep.map(cases) { (p, g) ->
            val off = field(p, TapFieldParams.free(g, restLimits = false).withSliverMin(0.0)); val on = field(p, TapFieldParams.free(g, restLimits = false))
            val (a, w, h) = labelMap(off); val (b, _, _) = labelMap(on)
            var d = 0; for (i in a.indices) if (a[i] != b[i]) d++
            // for the notes: the same state without the slip share and without the guard (the sliding borders alone leave strips between two sure keys; the slip share adds the crumbs)
            val (c, _, _) = labelMap(TapField(geo, codes, { offsets[it] }, 0.23, p, TapFieldParams.free(g, restLimits = false).withSliverMin(0.0), sigmaYP = 0.26, slip = 0.0))
            Row(slimLetters(a, w, h, SLIM), slimLetters(b, w, h, SLIM), d, a.size, on.slivers, slimLetters(c, w, h, SLIM))
        }
    }

    @Test fun noKeyIsLeftAStripOrACrumb() {
        val rows = rows()
        val off = rows.count { it.slimOff.isNotEmpty() }; val on = rows.count { it.slimOn.isNotEmpty() }
        val changed = rows.sumOf { it.changed.toLong() }.toDouble() / rows.sumOf { it.cells.toLong() }
        val noSlip = rows.count { it.slimNoSlip.isNotEmpty() }
        println("FREESLIVER maps ${rows.size}: with a letter narrower than 0.3 of a key: without the guard $off, with it $on, without the guard and with no slip share $noSlip; cells whose decision changed ${"%.3f".format(100 * changed)} %; maps where a letter was given no region ${rows.count { it.dead > 0 }}")
        println("FREESLIVER examples without the guard: " + rows.filter { it.slimOff.isNotEmpty() }.take(6).joinToString(" ") { it.slimOff.joinToString("") })
        assertTrue(off >= 20, "the state of the report must reproduce without the guard (maps with a sliver: $off of ${rows.size})")
        assertEquals(0, on, "with the guard no letter's region is narrower than 0.3 of a key: ${rows.filter { it.slimOn.isNotEmpty() }.take(5).map { it.slimOn }}")
        // the guard takes the strips only: well under one cell in a hundred changes its decision (measured 2026-12-21: see the section in the docs)
        assertTrue(changed < 0.01, "cells changed ${100 * changed} %")
    }

    @Test fun theGuardLeavesAContextThatSqueezesNoKeyAlone() {
        // no prior, a flat prior and a mild one: no letter leads another by the deficit that squeezes it, so the decision is the one without the guard
        val flat = KeyPrior(DoubleArray(KeyPrior.CODES.size) { 1.0 / KeyPrior.CODES.size }, 0.0, 1)
        val mild = KeyPrior(DoubleArray(KeyPrior.CODES.size) { 1.0 + 0.3 * Math.sin(it * 1.7) }, 0.0, 1)
        for (p in listOf(flat, mild)) for (g in listOf(0.5, 1.0)) {
            val off = field(p, TapFieldParams.free(g, restLimits = false).withSliverMin(0.0)); val on = field(p, TapFieldParams.free(g, restLimits = false))
            assertEquals(0, on.slivers, "a mild context at gamma $g covers a letter")
            assertEquals(labelMap(off).first.toList(), labelMap(on).first.toList(), "gamma $g")
        }
    }

    @Test fun aSureKeyCoversTheStripsBesideIt() {
        // o is sure, i and p are beside it: at a high context weight they are covered completely, not left as strips; the keys far from o keep their cells
        val f = field(sharp('o'.code), TapFieldParams.free(2.0, restLimits = false))
        assertTrue(f.slivers >= 1, "slivers ${f.slivers}")
        val (g, w, h) = labelMap(f)
        assertEquals(emptyList(), slimLetters(g, w, h, SLIM))
        for (c in listOf('a', 's', 'z', 'b')) assertTrue(g.any { it == c.code }, "$c keeps a region")
    }

    @Test fun onlyFreeHasTheGuardAndEveryDerivedParameterSetKeepsIt() {
        assertEquals(TapFieldParams.FREE_SLIVER_MIN, TapFieldParams.free(1.0).sliverMin)
        assertEquals(0.0, TapFieldParams.protected(1.0).sliverMin); assertEquals(0.0, TapFieldParams.balanced(1.0).sliverMin); assertEquals(0.0, TapFieldParams.freeWithoutCore(1.0).sliverMin)
        val p = TapFieldParams.free(1.0)
        for (q in listOf(p.withGamma(1.5), p.withTail(true), p.withCap(5.0), p.withDigitsByTouch(false), p.withRestLimits(true), p.withMarkLead(1.0), p.withGroupLead(1.0), p.withMarkAllowance(1.0), p.withDigitLead(1.0),
            p.withPunctByTouch(false), p.withBarOffMarks(false))) assertEquals(TapFieldParams.FREE_SLIVER_MIN, q.sliverMin)
        assertEquals(0.0, p.withSliverMin(0.0).sliverMin)
    }

    @Test fun theDecisionStaysTheBruteForceDefinition() {
        // the sliver guard changes the context term of a covered letter only: decide equals the definition over every candidate
        val r = Random(3)
        for (c in listOf('o', 'e', 'h')) {
            val f = field(sharp(c.code), TapFieldParams.free(2.0, restLimits = false))
            for (n in 0 until 3000) {
                val x = r.nextDouble() * geo.widthPx; val y = 16 + r.nextDouble() * 560
                val k = geo.keyAt(x, y) ?: continue
                assertEquals(f.decideBrute(x, y, k.code), f.decide(x, y, k.code), "$c at $x, $y")
            }
        }
    }
}
