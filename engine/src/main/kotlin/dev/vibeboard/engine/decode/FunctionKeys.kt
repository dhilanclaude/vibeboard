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
    /** the range of the learned correction (nats) */
    const val BIAS_MIN = -2.0
    const val BIAS_MAX = 2.0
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
}
