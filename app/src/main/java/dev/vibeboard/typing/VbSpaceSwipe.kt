// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.math.abs

/**
 * When a touch that went down on the space bar becomes a swipe (see PointerTracker.onKeySwipe).
 *
 * HeliBoard ignores a space swipe for two thirds of the long-press time after the touch went down when a letter was typed just before
 * (its "fast typing" guard), so a quick slide right after typing does nothing and the release types a space. With vb_space_swipe_immediate
 * (the default) there is no waiting: a mostly horizontal swipe starts as soon as the finger is more than [thresholdFor] away from the
 * down point, and until then the touch stays a tap (release types one space, no cursor move). The distance is one letter-key width:
 * a space tap of a fast two-thumb typist drifts sideways by a fraction of a key (the touch slop is about a fifth of a key), so a sloppy
 * tap never reaches it, while a deliberate slide reaches it within the first tens of milliseconds. After the start the step distance is
 * the stock one, so the cursor ends where it would have with the stock behaviour.
 */
object VbSpaceSwipe {
    enum class Decision {
        /** immediate mode: a horizontal move that has not travelled far enough: still a tap, do nothing */
        WAIT,
        /** immediate mode: the swipe may run now, whatever the timing */
        GO,
        /** stock behaviour (switch off, or a vertical movement): the timed guard of HeliBoard applies */
        STOCK,
    }

    /** one letter-key width, never less than 1 px */
    fun thresholdFor(keyWidth: Int) = maxOf(1, keyWidth)

    fun decide(immediate: Boolean, alreadySwiping: Boolean, dx: Int, dy: Int, keyWidth: Int): Decision = when {
        !immediate -> Decision.STOCK
        alreadySwiping -> Decision.GO
        abs(dy) > abs(dx) -> Decision.STOCK // vertical swipe: unchanged
        abs(dx) > thresholdFor(keyWidth) -> Decision.GO
        else -> Decision.WAIT
    }

    /** one tick of the two-dimensional swipe: which axes are running and how many steps each has to move now */
    data class Plan(val armedX: Boolean, val armedY: Boolean, val stepsX: Int, val stepsY: Int)

    /**
     * The cursor swipe in two dimensions (vb_space_swipe_vertical). [dx], [dy] are measured from the reference point, which the caller moves on
     * by the steps it used. Each axis is armed on its own and stays armed until the finger lifts:
     * - horizontal: more than [thresholdFor] (a key width) away, as in [decide]; then [stepPx] per character, so the cursor ends where the stock
     *   swipe would have put it;
     * - vertical: at least [deadY] away (the dead zone, larger than [stepY] so that the first move is a whole line); then one line per [stepY].
     * Neither axis locks the other: a slide that starts mostly vertical can turn sideways and back, and the other axis stays quiet until its own
     * threshold is passed, so a horizontal swipe whose finger drifts a few millimetres up or down moves no lines.
     * Negative steps are left and up.
     */
    fun plan(armedX: Boolean, armedY: Boolean, dx: Int, dy: Int, keyWidth: Int, stepPx: Int, deadY: Int, stepY: Int): Plan {
        val ax = armedX || abs(dx) > thresholdFor(keyWidth)
        val ay = armedY || abs(dy) >= maxOf(deadY, stepY)
        return Plan(ax, ay, if (ax) dx / maxOf(1, stepPx) else 0, if (ay) dy / maxOf(1, stepY) else 0)
    }

    /** the 2D swipe is used: its switch and the immediate swipe are on, the horizontal action is Move cursor, the vertical one is None or Move cursor */
    fun twoDimensional(verticalSwitch: Boolean, immediate: Boolean, horizontalIsMoveCursor: Boolean, verticalIsNoneOrMoveCursor: Boolean) =
        verticalSwitch && immediate && horizontalIsMoveCursor && verticalIsNoneOrMoveCursor

    /**
     * Whether a line move may be sent. A DPAD key at the first or last line of an editor moves the focus to another view (and in a single line
     * field it does that at once), so: only in a multi-line field, up only with text before the cursor, down only with text after it
     * (the editor then moves to the start or end of the text instead of leaving the field).
     */
    fun mayMoveLine(multiLine: Boolean, steps: Int, textBefore: Boolean, textAfter: Boolean) =
        multiLine && steps != 0 && if (steps < 0) textBefore else textAfter
}
