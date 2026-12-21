// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.ln
import kotlin.math.pow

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

    /**
     * How likely an emoji is at a word start, by the language model (docs section 209): the emoji key's share there is multiplied by [emojiFactor] (in [TapField.decideFunction] its log
     * adds to the neighbors' leads outside [MAX_LEAD], as a correction does: inside the cap it changed nothing where the space bar is likely, at the end of a word). The model gives p, the
     * chance that the next token begins with an emoji (docs section 146: it tells the places an emoji follows from the others with AUC 0.82 on public tweets, and the odds
     * that one follows grow with p to the power 0.5 to 0.65, [EMOJI_POWER]). The factor is p^[EMOJI_POWER] over its mean at this user's word starts ([emojiNorm]), so the learned
     * share stays the share on average: the key keeps less of its cell where the model sees no emoji coming and more where it does. At least 1/[EMOJI_DOWN] of the share (a model
     * that is sure no emoji comes is still wrong now and then); [EMOJI_UP] is high enough to be no bound in practice (the share's own, 0.5, is): with the strip's 4 the places where an
     * emoji is likely could not make up for the many where it is not, and the mean factor fell to about 0.6 where p spreads over three orders of magnitude. A factor above 1 only lowers the
     * neighbors' leads (the key keeps more of its own cell).
     */
    const val EMOJI_POWER = 0.6
    const val EMOJI_DOWN = 8.0
    const val EMOJI_UP = 100.0
    /** the mean of p^[EMOJI_POWER] before any is learned: that of p = [EMOJI_USUAL] (about the median p after a word where the emoji list has one, docs section 146), weighing as [EMOJI_NORM_WEIGHT] word starts */
    const val EMOJI_USUAL = 6e-5
    const val EMOJI_NORM_WEIGHT = 50.0
    /** p^[EMOJI_POWER] is counted times this (counters are whole numbers) */
    const val EMOJI_SCALE = 1e6

    /** the mean of p^[EMOJI_POWER] over [n] word starts whose sum (times [EMOJI_SCALE]) is [scaledSum], shrunk to the starting one */
    fun emojiNorm(n: Long, scaledSum: Long): Double = (scaledSum / EMOJI_SCALE + EMOJI_NORM_WEIGHT * EMOJI_USUAL.pow(EMOJI_POWER)) / (n + EMOJI_NORM_WEIGHT)

    /** what the model's chance [p] of an emoji (NaN or negative: not known) does to the emoji key's share at a word start, with the learned mean [norm] ([emojiNorm]) */
    fun emojiFactor(p: Double, norm: Double): Double =
        if (p.isNaN() || p < 0.0 || norm <= 0.0) 1.0 else (p.coerceAtLeast(1e-12).pow(EMOJI_POWER) / norm).coerceIn(1 / EMOJI_DOWN, EMOJI_UP)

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
