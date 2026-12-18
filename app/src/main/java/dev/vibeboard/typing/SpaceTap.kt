// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * The tap test of the Forgiving space bar (pure, no Android). A touch is saved as a space only when it is a TAP: short, small, not cancelled, no motion upward and no second finger. Anything shaped like a
 * system gesture (the swipe up to home, the back swipe, a drag on the navigation bar or the notification shade) fails it even when Android does not cancel the touch, and so does a long rest.
 * The same test decides what the keyboard counts as a space that would have been saved (dev.vibeboard.auto.AutoSpace), so gestures are never counted as missed spaces.
 *
 * The numbers (docs/engine-decoder.md, "Forgiving space bar"):
 *  - [MAX_MS] 400: the lift comes within 400 ms of the touch. An ordinary tap lasts well under 150 ms; the long press of the space bar starts at 1.5 x the key long-press timeout (450 ms at the default of 300 ms),
 *    and a system gesture takes longer than a tap or goes far within a few move events.
 *  - [STRIP_TRAVEL_KH] 0.5: a touch in the strip under the keyboard moves at most half a key height (about 4 mm on a phone) from where it went down. An ordinary tap slides a fraction of a key, so a tap may wobble;
 *    a swipe up or a back swipe covers several key heights in 100 to 300 ms and fails within its first two or three move events.
 *  - [ROLL_TRAVEL_KH] 1.5: a touch that went down on the space bar and rolls off the bottom edge may move up to 1.5 key heights (the keyboard ends 0.57 below the center of the bar, the strip adds 0.6).
 *  - [UP_KH] 0.2: no motion upward of more than a fifth of a key height from the lowest point of the touch's start: a tap does not go up; a swipe up to home does at once.
 *  - [SIDE_MARGIN_KH] 0.2: a touch in the strip counts as under the space bar only within a fifth of a key height of its sides; under any other key (period, comma, Enter, 123) it does nothing.
 */
object SpaceTap {
    const val MAX_MS = 400L
    const val STRIP_TRAVEL_KH = 0.5
    const val ROLL_TRAVEL_KH = 1.5
    const val UP_KH = 0.2
    const val SIDE_MARGIN_KH = 0.2

    /** why a touch is not a tap (0: still one) */
    const val OK = 0
    const val TRAVEL = 1
    const val UPWARD = 2
    const val SLOW = 3
    const val CANCELLED = 4
    const val SECOND_FINGER = 5

    /** whether [x] (keyboard view coordinates) is under the space bar that spans [left] until [right], widened by [SIDE_MARGIN_KH] key heights on both sides */
    @JvmStatic fun underSpace(x: Int, left: Int, right: Int, keyHeight: Int): Boolean {
        val m = Math.round(SIDE_MARGIN_KH * keyHeight).toInt()
        return x >= left - m && x < right + m
    }

    /** [x] moved into the space bar's own span (a touch at the margin is typed as a touch on the bar's edge, never on the key next to it) */
    @JvmStatic fun intoSpace(x: Int, left: Int, right: Int): Int = x.coerceIn(left + 1, (right - 2).coerceAtLeast(left + 1))

    /** the lift of a touch that went down on the space bar and rolled off it: [durationMs] from the touch to the lift, [upwardPx] how far above its down point it went at most, [keyHeight] in px */
    @JvmStatic fun rollTap(durationMs: Long, upwardPx: Int, keyHeight: Int): Boolean = keyHeight > 0 && durationMs in 0..MAX_MS && upwardPx <= UP_KH * keyHeight

    /**
     * A touch watched from its first point. Feed it every move and the lift; [alive] says whether it is still a tap. Times are the events' own times in ms, positions in px (any one coordinate system).
     */
    class Track(private val downX: Int, private val downY: Int, private val downMs: Long, private val keyHeight: Int, private val travelKh: Double) {
        var why = OK; private set
        val alive: Boolean get() = why == OK

        private fun fail(w: Int) { if (why == OK) why = w }

        /** a move (or the lift's own position): false once the touch is no tap */
        fun move(x: Int, y: Int, ms: Long): Boolean {
            if (why != OK) return false
            if (ms - downMs > MAX_MS) { fail(SLOW); return false }
            val dx = (x - downX).toDouble(); val dy = (y - downY).toDouble()
            val limit = travelKh * keyHeight
            if (dx * dx + dy * dy > limit * limit) { fail(TRAVEL); return false }
            if (downY - y > UP_KH * keyHeight) { fail(UPWARD); return false }
            return true
        }

        /** the lift at ([x], [y]) at [ms]: true when the whole touch was a tap */
        fun lift(x: Int, y: Int, ms: Long): Boolean = move(x, y, ms)

        fun cancel() { fail(CANCELLED) }
        fun secondFinger() { fail(SECOND_FINGER) }
    }
}
