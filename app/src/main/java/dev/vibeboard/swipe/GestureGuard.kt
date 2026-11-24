// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

/**
 * One finger's choice between a long press and a word swipe while gestures are handled (Vibeboard swipe typing). Once one of them has happened, the
 * gesture stays it:
 *  - a long press that fired on a letter or number key (its popup shows, or its one popup character was typed) keeps the gesture a long press: it can
 *    never become a word swipe; sliding only selects among the popup's entries, and a lift after the popup went away types nothing;
 *  - when the long-press timer fires, a finger that is not resting is a swipe starting, whatever the configured timeout: it has moved [SLOP_KEY_WIDTHS]
 *    of a key or more from where it went down, or it moved at [SPEED_KEY_WIDTHS_PER_S] or faster over the last [SPEED_WINDOW_MS]. Then no popup opens,
 *    no other long-press timer starts for this finger, and the word swipe starts as soon as the finger is on another letter key, however slowly it
 *    moved (HeliBoard's own start needs a fast move first). A finger that is still at the timeout gets its popup and is a long press for good;
 *  - a finger that went [START_KEY_WIDTHS] of a key from where it went down before the timer fired has started a swipe at once (the timer is cancelled).
 * Keys other than letters and digits are not guarded: the space bar's hold-then-slide cursor control, Backspace's delete swipe and the modifiers keep
 * their own behaviour. PointerTracker owns one per finger; main thread only. Times are the touch events' uptime clock (ms).
 */
class GestureGuard {
    var longPressed = false; private set
    var swipeStarted = false; private set
    private var downX = 0
    private var downY = 0
    private var downCode = 0
    private var guarded = false
    private var maxDistSq = 0.0
    // the recent positions (ring), for the speed at the timeout
    private val xs = IntArray(RING); private val ys = IntArray(RING); private val ts = LongArray(RING)
    private var n = 0; private var at = 0

    /** the finger went down at ([x], [y]) on the key [code] (0: no key) at [time] */
    fun down(x: Int, y: Int, code: Int, time: Long = 0L) {
        longPressed = false; swipeStarted = false; downX = x; downY = y; downCode = code
        guarded = code > 0 && Character.isLetterOrDigit(code)
        maxDistSq = 0.0; n = 0; at = 0
        sample(x, y, time)
    }

    private fun sample(x: Int, y: Int, time: Long) {
        xs[at] = x; ys[at] = y; ts[at] = time; at = (at + 1) % RING; if (n < RING) n++
        val dx = (x - downX).toDouble(); val dy = (y - downY).toDouble()
        maxDistSq = maxOf(maxDistSq, dx * dx + dy * dy)
    }

    /** the long press fired (its popup opened, or its single popup character was typed); from then on, a lift after the popup went away types nothing */
    fun longPressFired() { if (!swipeStarted && guarded) longPressed = true }

    /**
     * A move to ([x], [y]) at [time] while no word swipe runs; [gestures]: gestures are handled for this finger now. True when this move starts the swipe
     * (the caller cancels the long-press timer).
     */
    fun moved(x: Int, y: Int, keyWidth: Int, gestures: Boolean, time: Long = 0L): Boolean {
        sample(x, y, time)
        if (swipeStarted || longPressed || !guarded || !gestures || keyWidth <= 0) return false
        val lim = START_KEY_WIDTHS * keyWidth
        if (maxDistSq < lim * lim) return false
        swipeStarted = true
        return true
    }

    /**
     * The long-press timer fired at [now]: whether the finger is resting (the long press may open its popup). Not resting = it has moved [SLOP_KEY_WIDTHS]
     * from its start, or its speed over the last [SPEED_WINDOW_MS] is [SPEED_KEY_WIDTHS_PER_S] or more; then this marks the swipe as started. Keys that are not
     * guarded, and gestures not handled, always rest.
     */
    fun restingAt(now: Long, keyWidth: Int, gestures: Boolean): Boolean {
        if (!guarded || !gestures || keyWidth <= 0 || longPressed) return true
        if (swipeStarted) return false
        val slop = SLOP_KEY_WIDTHS * keyWidth
        var moving = maxDistSq >= slop * slop
        if (!moving && n >= 2) {
            val last = (at - 1 + RING) % RING
            // the position SPEED_WINDOW_MS before now: the newest sample at or before that time, else the oldest one kept
            var j = -1
            for (k in 0 until n) { val i = (at - 1 - k + 2 * RING) % RING; if (ts[i] <= now - SPEED_WINDOW_MS) { j = i; break } }
            if (j < 0) j = (at - n + RING) % RING
            val dt = (now - ts[j]).coerceAtLeast(1L)
            val d = Math.hypot((xs[last] - xs[j]).toDouble(), (ys[last] - ys[j]).toDouble())
            moving = d / dt * 1000.0 >= SPEED_KEY_WIDTHS_PER_S * keyWidth
        }
        if (moving) swipeStarted = true
        return !moving
    }

    /** whether a long-press timer may start (or fire) for this finger */
    fun mayLongPress(): Boolean = !swipeStarted

    /** whether a word swipe may start for this finger */
    fun mayStartSwipe(): Boolean = !longPressed

    /** whether the word swipe starts now without HeliBoard's fast-move detection: the swipe has clearly started and the finger is on another key [code] */
    fun forceStart(code: Int): Boolean = swipeStarted && !longPressed && code != downCode

    companion object {
        /** before the timer fires, this far from the start is a swipe at once (phase2a-82's only criterion) */
        const val START_KEY_WIDTHS = 0.5
        /**
         * At the timer: moved this far = not resting. A fifth of a key is about Android's touch slop (8 dp) on a phone keyboard; resting fingers drift less
         * (docs/engine-swipe.md section 9.7).
         */
        const val SLOP_KEY_WIDTHS = 0.2
        /** At the timer: this fast over [SPEED_WINDOW_MS] = still moving (HeliBoard's own fast-move speed for a gesture start, 1.5 key widths a second) */
        const val SPEED_KEY_WIDTHS_PER_S = 1.5
        const val SPEED_WINDOW_MS = 40L
        private const val RING = 16
    }
}
