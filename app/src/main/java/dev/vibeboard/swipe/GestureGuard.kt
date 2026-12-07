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
 *  - a finger that went [START_KEY_WIDTHS] of a key from where it went down before the timer fired has started a swipe at once (the timer is canceled);
 *  - swipe start allowance (setting vb_swipe_start_ms, 200 ms by default since generation 1; [longPressFired], [popupMoved]): the popup still opens at the timeout, but the long
 *    press is final only at the later of the timeout and the allowance after the touch-down. Until then a finger that starts moving the way the rule above
 *    calls a swipe start, and not toward a popup key ([headingToPopup]), closes the popup without typing anything and goes on as a word swipe from where
 *    it went down (the trace is kept meanwhile). A single popup character that is typed at once waits for the allowance too ([deferLongPress]).
 * Keys other than letters and digits are not guarded: the space bar's hold-then-slide cursor control, Backspace's delete swipe and the modifiers keep
 * their own behavior. PointerTracker owns one per finger; main thread only. Times are the touch events' uptime clock (ms).
 */
class GestureGuard {
    var longPressed = false; private set
    var swipeStarted = false; private set
    private var downX = 0
    private var downY = 0
    private var downCode = 0
    private var guarded = false
    private var maxDistSq = 0.0
    private var downTime = 0L
    private var downPopup = false
    private var atTimer = false
    private var atPopup = false
    private var deferPending = false
    private var deferDone = false
    private var timerCounted = false
    /** the swipe start distance of this finger, in key widths (setting vb_swipe_start_distance; [START_KEY_WIDTHS] by default) */
    private var startKw = START_KEY_WIDTHS
    /** the long press's popup is open but not final yet (swipe start allowance, see [longPressFired]); [longPressed] is true meanwhile */
    var tentative = false; private set
    private var settleAt = 0L
    /** PROTOTYPE (swipe floor): the time of the newest sample, and how the swipe was marked started (0 none, 1 moved, 2 timer: rest limit, 3 timer: speed only, 4 popup closed) */
    private var lastTime = 0L
    var how = 0; private set
    /** where the finger was when the popup opened */
    var pressX = 0; private set
    var pressY = 0; private set
    // the recent positions (ring), for the speed at the timeout
    private val xs = IntArray(RING); private val ys = IntArray(RING); private val ts = LongArray(RING)
    private var n = 0; private var at = 0

    /** the finger went down at ([x], [y]) on the key [code] (0: no key) at [time] */
    fun down(x: Int, y: Int, code: Int, time: Long = 0L, popup: Boolean = false, startPercent: Int = DEFAULT_START_PERCENT) {
        startKw = startPercent / 100.0
        downTime = time; downPopup = popup; atTimer = false; atPopup = false; tentative = false
        deferPending = false; deferDone = false; timerCounted = false
        longPressed = false; swipeStarted = false; downX = x; downY = y; downCode = code
        guarded = code > 0 && Character.isLetterOrDigit(code)
        maxDistSq = 0.0; n = 0; at = 0; how = 0
        sample(x, y, time)
    }

    private fun sample(x: Int, y: Int, time: Long) {
        xs[at] = x; ys[at] = y; ts[at] = time; at = (at + 1) % RING; if (n < RING) n++
        lastTime = time
        val dx = (x - downX).toDouble(); val dy = (y - downY).toDouble()
        maxDistSq = maxOf(maxDistSq, dx * dx + dy * dy)
        if (longPressed) { lpMaxDown = maxOf(lpMaxDown, y - lpY); lpMaxDist = maxOf(lpMaxDist, Math.hypot((x - lpX).toDouble(), (y - lpY).toDouble())) }
    }

    /** the long press fired (its popup opened, or its single popup character was typed); from then on, a lift after the popup went away types nothing */
    @JvmOverloads fun longPressFired(timeoutMs: Int = 0, allowanceMs: Int = 0) {
        if (!swipeStarted && guarded) {
            longPressed = true
            val last = (at - 1 + RING) % RING
            lpX = xs[last]; lpY = ys[last]; lpMaxDown = 0; lpMaxDist = 0.0
            pressX = lpX; pressY = lpY
            // swipe start allowance: the long press is final only at the later of the timeout and the allowance, counted from the touch-down
            tentative = allowanceMs > timeoutMs
            settleAt = downTime + maxOf(timeoutMs, allowanceMs)
        }
    }

    /** the long press is final once [time] has reached the end of the allowance */
    fun settle(time: Long) { if (tentative && time >= settleAt) tentative = false }

    /**
     * A move to ([x], [y]) at [time] while the popup of a long press is open and not final yet ([tentative]); [heading]: the finger is on a popup key or on
     * its way to one (see [headingToPopup]). True when this is a word swipe starting: the finger moves the way build 88's rule calls a swipe start (it is
     * [SLOP_KEY_WIDTHS] from where it went down, or fast) and not toward a popup key. The caller closes the popup without typing anything; the swipe goes
     * on from the touch-down. A finger heading for a popup key makes the long press final at once.
     */
    fun popupMoved(x: Int, y: Int, time: Long, keyWidth: Int, heading: Boolean): Boolean {
        sample(x, y, time)
        settle(time)
        if (!tentative || keyWidth <= 0) return false
        val slop = slopKeyWidths() * keyWidth
        if (maxDistSq < slop * slop && !fast(time, keyWidth)) return false
        if (heading) { tentative = false; return false }
        tentative = false; longPressed = false; swipeStarted = true; atTimer = true; atPopup = true; how = 4
        count(C_POPUP_TO_SWIPE)
        return true
    }

    /**
     * Whether the finger at ([fx], [fy]) after a long press at ([px], [py]) (all in the popup panel's coordinates) is on one of the popup keys [rects]
     * (x, y, width, height of each) or on its way to one: within [HEAD_MARGIN] of a key's rectangle, or going within [HEAD_ANGLE_DEG] of the direction of
     * a key's center and not more than [HEAD_OVERSHOOT] key widths past it.
     */
    fun headingToPopup(px: Float, py: Float, fx: Float, fy: Float, rects: IntArray?, keyWidth: Int): Boolean {
        if (rects == null) return false
        val vx = (fx - px).toDouble(); val vy = (fy - py).toDouble(); val vl = Math.hypot(vx, vy)
        var i = 0
        while (i + 3 < rects.size) {
            val x = rects[i]; val y = rects[i + 1]; val w = rects[i + 2]; val h = rects[i + 3]; i += 4
            if (fx >= x - HEAD_MARGIN * w && fx <= x + w + HEAD_MARGIN * w && fy >= y - HEAD_MARGIN * h && fy <= y + h + HEAD_MARGIN * h) return true
            val dx = x + w / 2.0 - px; val dy = y + h / 2.0 - py; val dl = Math.hypot(dx, dy)
            if (vl <= 0.0 || dl <= 0.0) continue
            if ((vx * dx + vy * dy) / (vl * dl) >= COS_HEAD && vl <= dl + HEAD_OVERSHOOT * keyWidth) return true
        }
        return false
    }

    /**
     * The rest limit at the timer, in key widths: [SLOP_KEY_WIDTHS] at the default start distance, growing with a larger one (so that a long start distance is not
     * undone by the timer) and never more than the start distance when that is smaller.
     */
    fun slopKeyWidths(): Double = if (startKw >= START_KEY_WIDTHS) SLOP_KEY_WIDTHS * startKw / START_KEY_WIDTHS else minOf(SLOP_KEY_WIDTHS, startKw)

    /**
     * Whether the finger has gone far enough from where it went down for a word swipe to start (HeliBoard's own fast-move start included): always at the default start
     * distance or a smaller one (the move that is long enough starts the swipe by itself, see [moved]); with a larger one, only once the finger has gone that far.
     */
    fun distanceMet(keyWidth: Int): Boolean {
        if (tooEarly()) return false
        if (!guarded || keyWidth <= 0 || startKw <= START_KEY_WIDTHS) return true
        val lim = startKw * keyWidth
        return maxDistSq >= lim * lim
    }

    /** moving at [SPEED_KEY_WIDTHS_PER_S] or faster over the last [SPEED_WINDOW_MS] before [now] */
    private fun fast(now: Long, keyWidth: Int): Boolean {
        if (n < 2) return false
        val last = (at - 1 + RING) % RING
        // the position SPEED_WINDOW_MS before now: the newest sample at or before that time, else the oldest one kept
        var j = -1
        for (k in 0 until n) { val i = (at - 1 - k + 2 * RING) % RING; if (ts[i] <= now - SPEED_WINDOW_MS) { j = i; break } }
        if (j < 0) j = (at - n + RING) % RING
        val dt = (now - ts[j]).coerceAtLeast(1L)
        val d = Math.hypot((xs[last] - xs[j]).toDouble(), (ys[last] - ys[j]).toDouble())
        return d / dt * 1000.0 >= SPEED_KEY_WIDTHS_PER_S * keyWidth
    }

    /**
     * A key whose long press types its single popup character at once, resting at the timer, with an allowance running: how many ms to wait for the
     * allowance's end (0: no waiting, type now). The caller starts the long-press timer again for that long; a lift before it still counts as the long
     * press ([takeDeferPending]).
     */
    fun deferLongPress(now: Long, timeoutMs: Int, allowanceMs: Int): Int {
        if (!guarded || deferDone || allowanceMs <= timeoutMs) return 0
        val rest = downTime + allowanceMs - now
        if (rest <= 0) return 0
        deferDone = true; deferPending = true
        return rest.toInt()
    }

    /** a deferred long press is still waiting for its timer; cleared by reading */
    fun takeDeferPending(): Boolean { val v = deferPending; deferPending = false; return v }

    // after a long press on a letter or digit: how far the finger went from where the press fired (the popup opens above the key: a slide down is no choice
    // among its entries), counted at the lift (numbers only) so that the export shows how often a long press took what was meant as a swipe
    private var lpX = 0; private var lpY = 0; private var lpMaxDown = 0; private var lpMaxDist = 0.0

    /** a move while the long press's popup is showing (the popup takes the moves; this only follows the finger) */
    fun movedOnPopup(x: Int, y: Int, time: Long) = sample(x, y, time)

    /** the finger lifted: counts what a long press on a letter or digit was followed by ([keyWidth] the keyboard's common key width) */
    fun lifted(keyWidth: Int) {
        if (!guarded || !longPressed || keyWidth <= 0) return
        count(C_LP)
        if (lpMaxDist >= keyWidth) count(C_LP_SLID1)
        if (lpMaxDist >= 2.0 * keyWidth) count(C_LP_SLID2)
        if (lpMaxDown >= keyWidth) count(C_LP_DOWN1)
    }

    /**
     * A move to ([x], [y]) at [time] while no word swipe runs; [gestures]: gestures are handled for this finger now. True when this move starts the swipe
     * (the caller cancels the long-press timer).
     */
    fun moved(x: Int, y: Int, keyWidth: Int, gestures: Boolean, time: Long = 0L): Boolean {
        sample(x, y, time)
        if (swipeStarted || longPressed || !guarded || !gestures || keyWidth <= 0) return false
        val lim = startKw * keyWidth
        if (maxDistSq < lim * lim) return false
        swipeStarted = true; how = 1
        return true
    }

    /**
     * The long-press timer fired at [now]: whether the finger is resting (the long press may open its popup). Not resting = it has moved [SLOP_KEY_WIDTHS]
     * from its start, or its speed over the last [SPEED_WINDOW_MS] is [SPEED_KEY_WIDTHS_PER_S] or more; then this marks the swipe as started. Keys that are not
     * guarded, and gestures not handled, always rest.
     */
    fun restingAt(now: Long, keyWidth: Int, gestures: Boolean): Boolean {
        deferPending = false
        if (!guarded || !gestures || keyWidth <= 0 || longPressed) return true
        if (swipeStarted) return false
        val slop = slopKeyWidths() * keyWidth
        val byRest = maxDistSq >= slop * slop
        val minTravel = FIX_SPEED_MIN_KW * keyWidth
        val bySpeed = !byRest && maxDistSq >= minTravel * minTravel && fast(now, keyWidth)
        val moving = byRest || bySpeed
        if (moving) { swipeStarted = true; atTimer = true; how = if (byRest) 2 else 3 }
        if (!timerCounted) { timerCounted = true; count(if (moving) C_TIMER_MOVING else C_TIMER_RESTING) } // a deferred long press asks twice
        return !moving
    }

    /** whether a long-press timer may start (or fire) for this finger */
    fun mayLongPress(): Boolean = !swipeStarted

    /** whether a word swipe may start for this finger */
    fun mayStartSwipe(): Boolean = !longPressed

    /** whether the word swipe starts now without HeliBoard's fast-move detection: the swipe has clearly started and the finger is on another key [code] */
    @JvmOverloads fun forceStart(code: Int, keyWidth: Int = 0): Boolean {
        if (!swipeStarted || longPressed || code == downCode) return false
        if (tooEarly()) return false
        if (FIX_FORCE_DIST && keyWidth > 0) { val lim = startKw * keyWidth; if (maxDistSq < lim * lim) return false } // PROTOTYPE: the same distance test as the detected start
        return true
    }

    /** PROTOTYPE: no word swipe starts before [FIX_MIN_START_MS] after the touch-down (the points are kept; it starts at the next move after that) */
    private fun tooEarly() = FIX_MIN_START_MS > 0 && lastTime - downTime < FIX_MIN_START_MS

    /**
     * The word swipe started at [time] ([forced]: by [forceStart], else by HeliBoard's own detection); [longPressMs] the configured long-press timeout.
     * Noted for the swipe's row of numbers ([SwipeLog]): how it started, how long after the touch-down, whether the key under the touch-down has a popup.
     */
    fun swipeBegan(time: Long, forced: Boolean, longPressMs: Int) {
        val kind = if (!forced) SwipeLog.START_DETECTED else if (atPopup) SwipeLog.START_GUARD_POPUP else if (atTimer) SwipeLog.START_GUARD_TIMER else SwipeLog.START_GUARD_MOVED
        SwipeLog.started(kind, time - downTime, downPopup, longPressMs)
    }

    companion object {
        /** before the timer fires, this far from the start is a swipe at once (phase2a-82's only criterion) */
        const val START_KEY_WIDTHS = 0.5
        /** [START_KEY_WIDTHS] as a percent of a key width, the default of the setting vb_swipe_start_distance */
        const val DEFAULT_START_PERCENT = 50
        /**
         * At the timer: moved this far = not resting. A fifth of a key is about Android's touch slop (8 dp) on a phone keyboard; resting fingers drift less
         * (docs/engine-swipe.md section 9.7).
         */
        const val SLOP_KEY_WIDTHS = 0.2
        /** At the timer: this fast over [SPEED_WINDOW_MS] = still moving (HeliBoard's own fast-move speed for a gesture start, 1.5 key widths a second) */
        const val SPEED_KEY_WIDTHS_PER_S = 1.5
        const val SPEED_WINDOW_MS = 40L
        // PROTOTYPE knobs (swipe floor; the harness sets them, the shipped values would be constants): all off = main's behavior
        @JvmField var FIX_FORCE_DIST = false
        @JvmField var FIX_MIN_START_MS = 0
        @JvmField var FIX_SPEED_MIN_KW = 0.0
        private const val RING = 16
        /** popup keys: a finger within this share of a popup key's size from its rectangle is on it */
        const val HEAD_MARGIN = 0.25
        /** popup keys: going within this angle of the direction of a popup key's center is on the way to it */
        const val HEAD_ANGLE_DEG = 25.0
        private val COS_HEAD = Math.cos(Math.toRadians(HEAD_ANGLE_DEG))
        /** popup keys: but not more than this many key widths past that key's center */
        const val HEAD_OVERSHOOT = 0.5

        // counters (numbers only): what the long-press timer found on a guarded key while gestures were handled, and what followed a long press there
        const val C_TIMER_MOVING = "swipe.guard.timer_moving"
        const val C_TIMER_RESTING = "swipe.guard.timer_resting"
        const val C_LP = "longpress.letter"
        const val C_POPUP_TO_SWIPE = "swipe.guard.popup_to_swipe"
        const val C_LP_SLID1 = "longpress.letter.slid1"
        const val C_LP_SLID2 = "longpress.letter.slid2"
        const val C_LP_DOWN1 = "longpress.letter.down1"
        /** where the counts go (tests replace it) */
        @JvmField var count: (String) -> Unit = { try { dev.vibeboard.collect.VbCollect.countOnly(it) } catch (_: Throwable) {} }
    }
}
