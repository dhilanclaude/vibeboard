// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.ln

/**
 * Key targets over the function keys (the option "Key targets over function keys"; docs/engine-decoder.md "Key targets over function keys"): the numbers
 * [TapField.decideFunction] decides with. Which function key is wanted cannot be read from the text, so a function key has no prior of its own: it has a
 * share of the presses ([share]), learned from how often it was pressed on purpose, and a correction ([bias]) learned from how often the presses in its
 * cell turned out to be slips. Pure functions of counts; any thread.
 */
object FunctionKeys {
    /** the function keys that can lose area; [id] is part of the counters' names; [start], [inside]: the share of the presses at a word start and inside a word before anything is learned */
    enum class Kind(val id: String, val start: Double, val inside: Double) {
        SHIFT("shift", 0.02, 0.003),
        SYMBOLS("symbols", 0.01, 0.005),
        LANGUAGE("language", 0.002, 0.0005),
        EMOJI("emoji", 0.004, 0.001),
        BACKSPACE("backspace", 0.05, 0.05),
        ENTER("enter", 0.02, 0.01),
    }

    /** pseudo-presses of the starting share, and pseudo-slips of the starting correction */
    const val SHARE_WEIGHT = 300.0
    const val BIAS_WEIGHT = 4.0
    /** the range of the learned correction (nats); a positive one adds to the context's lead outside [MAX_LEAD] (docs section 208), so the slips can move an edge further than the context alone may */
    const val BIAS_MIN = -2.0
    const val BIAS_MAX = 4.0
    /** the most another key's context term may lead the function key's (nats), whatever the context and the correction say (2: no islands, and most of a simulated typist's slips are caught; 3 and 4 catch a little more, leave islands and, with the touch tail, lose up to twice as many meant presses, docs section 124) */
    const val MAX_LEAD = 2.0
    /** a share is never taken as less than this */
    const val MIN_SHARE = 1e-4

    /** the share of all [presses] (at a word start or inside a word) that were this key on purpose ([intended]), shrunk to the starting share */
    fun share(kind: Kind, start: Boolean, intended: Long, presses: Long): Double {
        val s0 = if (start) kind.start else kind.inside
        return ((intended + SHARE_WEIGHT * s0) / (maxOf(presses, intended) + SHARE_WEIGHT)).coerceIn(MIN_SHARE, 0.5)
    }

    /**
     * The correction of the slips' odds (nats): [slips] presses in the key's cell that turned out to be aimed at another key, against [expected], the
     * number the touch term and the context (without this correction) expected of the same presses.
     */
    fun bias(slips: Long, expected: Double): Double = ln((slips + BIAS_WEIGHT) / (expected + BIAS_WEIGHT)).coerceIn(BIAS_MIN, BIAS_MAX)

    /**
     * How far below its printed center the presses meant for a key land, as a fraction of the cell's height (0 or more, at most [AIM_MAX]): the mean of [n] meant
     * presses whose offsets from the center sum to [sum] (fractions of the height, down positive), shrunk toward the printed center with weight n / (n + [AIM_PRIOR])
     * as the key level of the learned letter centers is. A key pressed high keeps its printed center: the aim only ever takes area from the key, from the top.
     */
    fun aimY(n: Long, sum: Double): Double = if (n <= 0) 0.0 else (sum / (n + AIM_PRIOR)).coerceIn(0.0, AIM_MAX)
    /** the pseudo-presses at the printed center of [aimY] (the key prior of the learned letter centers) */
    const val AIM_PRIOR = 8.0
    /** the farthest the learned aim goes below the printed center: half the cell, its bottom edge (as the learned letter centers and the marks' vertical part are clamped) */
    const val AIM_MAX = 0.5

    // ---- where the slips land: each edge of a function key moves in where the presses toward the key on that side outnumber the meant ones (docs section 208)

    /** the four sides of a function key's cell; [id] is part of the counters' names */
    enum class Side(val id: String) { TOP("top"), BOTTOM("bottom"), LEFT("left"), RIGHT("right") }

    /** the bands along each edge: [EDGE_BANDS] of [EDGE_BAND] (a fraction of the cell's height or width) each, from the edge in */
    const val EDGE_BANDS = 3
    const val EDGE_BAND = 0.1
    /** the most an edge moves in: the bands' depth, which leaves the middle 40 % of the key (the smooth core) */
    const val INSET_MAX = 0.3
    /** meant presses assumed in every band: a band goes only when its slips outnumber its meant presses by more than this */
    const val EDGE_PRIOR = 2.0

    /** the side of the cell [cell] that the key [k] lies beyond: above or below when its center is above the top edge or below the bottom edge, else left or right */
    fun side(cell: Key, k: Key): Side = when {
        k.cy < cell.cy - cell.h / 2 -> Side.TOP
        k.cy > cell.cy + cell.h / 2 -> Side.BOTTOM
        k.cx < cell.cx -> Side.LEFT
        else -> Side.RIGHT
    }

    /** how far a touch at ([fx], [fy]) (fractions of the cell's width and height from its center, down and right positive) is from the edge on [side], as a fraction of the cell */
    fun depth(side: Side, fx: Double, fy: Double): Double = when (side) {
        Side.TOP -> fy + 0.5
        Side.BOTTOM -> 0.5 - fy
        Side.LEFT -> fx + 0.5
        Side.RIGHT -> 0.5 - fx
    }

    /** the band of a touch at [depth] from an edge, -1 beyond the bands (or outside the cell) */
    fun band(depth: Double): Int = if (depth < 0.0 || depth >= INSET_MAX) -1 else minOf((depth / EDGE_BAND).toInt(), EDGE_BANDS - 1)

    /**
     * How far an edge moves in: through the deepest band whose [slips] (presses toward the key on that side: slips read from what followed, and touches that key took and kept) outnumber
     * its [meant] presses by more than [EDGE_PRIOR]; the bands outside it go with it (a touch nearer the edge is no likelier meant). 0 while no band does.
     */
    fun inset(slips: LongArray, meant: LongArray): Double {
        var deepest = -1
        for (b in 0 until EDGE_BANDS) if (slips[b] > meant[b] + EDGE_PRIOR) deepest = b
        return (deepest + 1) * EDGE_BAND
    }

    /** the sides (bit [Side.ordinal]) whose inset [inset] holds a touch at ([fx], [fy]) (as in [depth]); 0: none */
    fun insetSides(inset: DoubleArray, fx: Double, fy: Double): Int {
        var m = 0
        for (sd in Side.entries) if (inset[sd.ordinal] > 0.0) { val d = depth(sd, fx, fy); if (d >= 0.0 && d < inset[sd.ordinal]) m = m or (1 shl sd.ordinal) }
        return m
    }
}
