// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

/**
 * One finger's choice between a long press and a word swipe while gestures are handled (Vibeboard swipe typing). Once one of them has happened, the
 * gesture stays it:
 *  - a long press that fired on a letter or number key (its popup shows, or its one popup character was typed) keeps the gesture a long press: it can
 *    never become a word swipe; sliding only selects among the popup's entries;
 *  - a finger that went more than [START_KEY_WIDTHS] key widths from where it went down before the long press fired has started a swipe: the long press
 *    can no longer fire (PointerTracker cancels its timer and starts no other for this finger), and the word swipe starts as soon as the finger is on
 *    another letter key, however slowly it moved (HeliBoard's own start needs a fast move first, which a slow, creeping start never makes).
 * Keys other than letters and digits are not guarded: the space bar's hold-then-slide cursor control, Backspace's delete swipe and the modifiers keep
 * their own behaviour. PointerTracker owns one per finger; main thread only.
 */
class GestureGuard {
    var longPressed = false; private set
    var swipeStarted = false; private set
    private var downX = 0
    private var downY = 0
    private var downCode = 0
    private var guarded = false

    /** the finger went down at ([x], [y]) on the key [code] (0: no key) */
    fun down(x: Int, y: Int, code: Int) {
        longPressed = false; swipeStarted = false; downX = x; downY = y; downCode = code
        guarded = code > 0 && Character.isLetterOrDigit(code)
    }

    /** the long press fired (its popup opened, or its single popup character was typed); from then on, a lift after the popup went away types nothing */
    fun longPressFired() { if (!swipeStarted && guarded) longPressed = true }

    /**
     * A move to ([x], [y]) while no word swipe runs; [gestures]: gestures are handled for this finger now. True when this move starts the swipe
     * (the caller cancels the long-press timer).
     */
    fun moved(x: Int, y: Int, keyWidth: Int, gestures: Boolean): Boolean {
        if (swipeStarted || longPressed || !guarded || !gestures || keyWidth <= 0) return false
        val dx = (x - downX).toDouble(); val dy = (y - downY).toDouble()
        val lim = START_KEY_WIDTHS * keyWidth
        if (dx * dx + dy * dy < lim * lim) return false
        swipeStarted = true
        return true
    }

    /** whether a long-press timer may start (or fire) for this finger */
    fun mayLongPress(): Boolean = !swipeStarted

    /** whether a word swipe may start for this finger */
    fun mayStartSwipe(): Boolean = !longPressed

    /** whether the word swipe starts now without HeliBoard's fast-move detection: the swipe has clearly started and the finger is on another key [code] */
    fun forceStart(code: Int): Boolean = swipeStarted && !longPressed && code != downCode

    companion object {
        /**
         * Half a key width: a finger holding a key for its popup moves far less before the popup shows (sliding to an entry comes after it), while
         * a creeping swipe start crosses it well before the long-press timeout (docs/engine-swipe.md, "Long press or swipe").
         */
        const val START_KEY_WIDTHS = 0.5
    }
}
