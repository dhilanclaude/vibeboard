// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.math.abs

/** vb_space_swipe_sensitivity: when a touch on the space bar becomes a cursor swipe */
enum class SpaceSwipeMode(val id: String) {
    /** one character of travel (the per-character step), no guard */
    INSTANT("instant"),
    /** one character of travel, but in the first [VbSpaceSwipe.GUARD_MS] of the touch only a move of more than a key width counts */
    NORMAL("normal"),
    /** more than one key width of travel (the cursor then catches up with the finger) */
    CAREFUL("careful"),
    /** Vibeboard's swipe handling is off: HeliBoard's own timing */
    OFF("off");

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: NORMAL

        /** [chosen]: the new setting if it was ever set; [legacyOn]: the old switch vb_space_swipe_immediate if it was ever set (false = HeliBoard timing) */
        fun migrate(chosen: String?, legacyOn: Boolean?) = if (chosen != null) of(chosen) else if (legacyOn == false) OFF else NORMAL
    }
}

/**
 * When a touch that went down on the space bar becomes a swipe (see PointerTracker.onKeySwipe).
 *
 * HeliBoard ignores a space swipe for two thirds of the long-press time after the touch when a letter was typed just before, so a quick slide
 * right after typing did nothing and the release typed a space. Vibeboard decides by distance (and, in Normal, by a short guard time) instead.
 *
 * The cursor position is always travel / step (step = the per-character distance of HeliBoard, 10 dp), measured from the touch-down point, so
 * the first move is one character and the cursor never jumps after a dead zone, except in Careful, which starts only after a key width.
 *
 * Guard time [GUARD_MS] = 100 ms: a tap on a phone keyboard keeps the finger down for about 50 to 120 ms, and the sideways drift that makes a sloppy
 * tap look like a slide happens inside that time. A deliberate slide goes on for longer, and after the guard the cursor catches up with the
 * finger, so it only starts about 100 ms late; a quick flick of more than a key width is never delayed.
 */
object VbSpaceSwipe {
    const val GUARD_MS = 100L

    enum class Decision {
        /** immediate mode: a horizontal move that has not traveled far enough: still a tap, do nothing */
        WAIT,
        /** immediate mode: the swipe may run now, whatever the timing */
        GO,
        /** stock behavior (switch off, or a vertical movement): the timed guard of HeliBoard applies */
        STOCK,
    }

    /** the horizontal cursor swipe's distance per step in px: [tenthsDp] tenths of a dp (setting vb_space_swipe_step) at [density] px per dp, never less than 1 px */
    fun stepPxFor(tenthsDp: Int, density: Float) = maxOf(1, Math.round(tenthsDp / 10f * density))

    /** how many cursor steps a horizontal travel of [travelPx] makes with a step of [stepPx] (the swipe's own rule: whole steps, from the touch-down point) */
    fun cursorSteps(travelPx: Int, stepPx: Int) = travelPx / maxOf(1, stepPx)

    /** one letter-key width, never less than 1 px */
    fun thresholdFor(keyWidth: Int) = maxOf(1, keyWidth)

    /** the horizontal axis starts: [dx] px from the touch-down point, [elapsedMs] since it */
    fun horizontalStarts(mode: SpaceSwipeMode, dx: Int, keyWidth: Int, stepPx: Int, elapsedMs: Long): Boolean {
        val a = abs(dx)
        return when (mode) {
            SpaceSwipeMode.INSTANT -> a >= maxOf(1, stepPx)
            SpaceSwipeMode.NORMAL -> a >= maxOf(1, stepPx) && (elapsedMs >= GUARD_MS || a > thresholdFor(keyWidth))
            SpaceSwipeMode.CAREFUL -> a > thresholdFor(keyWidth)
            SpaceSwipeMode.OFF -> false
        }
    }

    fun decide(mode: SpaceSwipeMode, alreadySwiping: Boolean, dx: Int, dy: Int, keyWidth: Int, stepPx: Int, elapsedMs: Long): Decision = when {
        mode == SpaceSwipeMode.OFF -> Decision.STOCK
        alreadySwiping -> Decision.GO
        abs(dy) > abs(dx) -> Decision.STOCK // vertical swipe: unchanged
        horizontalStarts(mode, dx, keyWidth, stepPx, elapsedMs) -> Decision.GO
        else -> Decision.WAIT
    }

    /** one tick of the two-dimensional swipe: which axes are running and how many steps each has to move now */
    data class Plan(val armedX: Boolean, val armedY: Boolean, val stepsX: Int, val stepsY: Int)

    /**
     * The cursor swipe in two dimensions (vb_space_swipe_vertical). [dx], [dy] are measured from the reference point, which the caller moves on
     * by the steps it used (so the cursor is always travel / step). Each axis is armed on its own and stays armed until the finger lifts:
     * - horizontal: see [horizontalStarts]; then [stepPx] per character;
     * - vertical: at least [deadY] away (the dead zone, larger than [stepY] so that the first move is a whole line); then one line per [stepY].
     * Neither axis locks the other. Negative steps are left and up.
     */
    fun plan(mode: SpaceSwipeMode, armedX: Boolean, armedY: Boolean, dx: Int, dy: Int, keyWidth: Int, stepPx: Int, deadY: Int, stepY: Int, elapsedMs: Long): Plan {
        val ax = armedX || horizontalStarts(mode, dx, keyWidth, stepPx, elapsedMs)
        val ay = armedY || abs(dy) >= maxOf(deadY, stepY)
        return Plan(ax, ay, if (ax) dx / maxOf(1, stepPx) else 0, if (ay) dy / maxOf(1, stepY) else 0)
    }

    /** the 2D swipe is used: its switch is on, the swipe handling is not off, the horizontal action is Move cursor, the vertical one None or Move cursor */
    fun twoDimensional(verticalSwitch: Boolean, mode: SpaceSwipeMode, horizontalIsMoveCursor: Boolean, verticalIsNoneOrMoveCursor: Boolean) =
        verticalSwitch && mode != SpaceSwipeMode.OFF && horizontalIsMoveCursor && verticalIsNoneOrMoveCursor

    /**
     * Whether a line move may be sent. A DPAD key at the first or last line of an editor moves the focus to another view (and in a single line
     * field it does that at once), so: only in a multi-line field, up only with text before the cursor, down only with text after it
     * (the editor then moves to the start or end of the text instead of leaving the field).
     */
    fun mayMoveLine(multiLine: Boolean, steps: Int, textBefore: Boolean, textAfter: Boolean) =
        multiLine && steps != 0 && if (steps < 0) textBefore else textAfter

    // ---- counters (numbers only, see docs/vibeboard-collect-schema.md)

    /**
     * counter space_slide_typed_space: a touch on the space bar that moved at least one step sideways ([maxTravelPx]) and still ended as a typed
     * space: how often Instant would have swallowed a space. Not counted when the touch was a swipe.
     */
    fun slideEndedAsSpace(maxTravelPx: Int, stepPx: Int, wasSwipe: Boolean) = !wasSwipe && maxTravelPx >= maxOf(1, stepPx)

    /** counter space_swipe_cursor_moved: a space bar swipe that really moved the cursor (a line move that the field refused does not count) */
    fun swipeMovedCursor(wasSwipe: Boolean, cursorMoved: Boolean) = wasSwipe && cursorMoved
}
