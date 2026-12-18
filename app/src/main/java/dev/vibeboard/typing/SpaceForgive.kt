// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.inputmethodservice.InputMethodService
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.Window
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.latin.settings.Settings

/**
 * Forgiving space bar (setting `vb_space_forgiving`, off by default; docs/engine-decoder.md, section "Forgiving space bar"). A touch that starts on the space bar and
 * slips off it still types a space.
 *  - A (PointerTracker.vbSpaceForgiven): a finger that went down on the space bar (not a key swipe, no popup panel) and then leaves every key, for example by rolling
 *    out below the bottom edge of the keyboard, keeps the space bar as its key while it is within [KEEP_KEY_HEIGHTS] key heights of where it went down. Counter
 *    `spaceforgive.kept` when the lift then types the space.
 *  - B ([StripForwarder]): the window of the keyboard extends below the keyboard view over the strip of the screen where the system's navigation bar sits. A touch that goes
 *    down in the top [STRIP_KEY_HEIGHTS] key heights of that strip (never reaching the keyboard view) is handed to the keyboard view as a touch at the bottom edge of
 *    the keyboard, and so are the rest of that finger's events. Counter `spaceforgive.strip`.
 * Nothing here ever throws into a touch path: a failure is counted (`spaceforgive.error`) and the touch is left alone.
 */
object SpaceForgive {
    const val C_KEPT = "spaceforgive.kept"
    const val C_STRIP = "spaceforgive.strip"
    const val C_ERROR = "spaceforgive.error"
    const val LOG_TAG = "VbSpaceForgive"

    /** tests read the counters here (the collector is not running in a unit test) */
    @Volatile @JvmField var countHook: ((String) -> Unit)? = null

    @JvmStatic fun count(name: String) {
        try { countHook?.invoke(name) } catch (_: Throwable) {}
        VbTouch.counted(name)
    }

    /** a finger that left every key keeps the space bar within this many key heights of its down point */
    const val KEEP_KEY_HEIGHTS = 1.5
    /** the part of the strip under the keyboard that is forwarded: this many key heights (or the whole strip when it is lower) */
    const val STRIP_KEY_HEIGHTS = 0.6

    /** A: the finger is [dx], [dy] px from where it went down; [keyHeight] is the keyboard's usual key height in px. */
    @JvmStatic fun keeps(dx: Int, dy: Int, keyHeight: Int): Boolean {
        if (keyHeight <= 0) return false
        val limit = KEEP_KEY_HEIGHTS * keyHeight
        return dx.toDouble() * dx + dy.toDouble() * dy <= limit * limit
    }

    /** B: how many px below the keyboard view a touch may land and still be forwarded (the strip's own height when that is less than 0.6 key heights) */
    @JvmStatic fun stripReach(keyHeight: Int, stripHeight: Int): Int = minOf(stripHeight, Math.round(STRIP_KEY_HEIGHTS * keyHeight).toInt()).coerceAtLeast(0)

    /**
     * B: whether a touch at the global ([x], [y]) is in the part of the strip that is forwarded: x inside the keyboard view ([viewLeft] until [viewRight]) and y from the
     * view's bottom edge down by [stripReach] ([windowBottom] is the bottom of the window, which bounds the strip).
     */
    @JvmStatic fun inStrip(x: Int, y: Int, viewLeft: Int, viewRight: Int, viewBottom: Int, keyHeight: Int, windowBottom: Int): Boolean {
        val reach = stripReach(keyHeight, windowBottom - viewBottom)
        return reach > 0 && x >= viewLeft && x < viewRight && y >= viewBottom && y < viewBottom + reach
    }

    /** B: the y, in the keyboard view's own coordinates, where a touch from the strip is put: the last pixel row of the keys ([keyBottom], the lowest edge of the keys at its x), never below the view */
    @JvmStatic fun forwardY(keyBottom: Int, viewHeight: Int): Int = minOf(viewHeight - 1, keyBottom - 1).coerceAtLeast(0)

    /** the lowest edge of the keys that cover [x] (keyboard coordinates), or the keyboard's height when no key does */
    private fun bottomOfKeysAt(keyboard: helium314.keyboard.keyboard.Keyboard?, x: Int): Int {
        var bottom = -1
        for (key in keyboard?.sortedKeys ?: emptyList()) {
            if (x >= key.x && x < key.x + key.width && key.y + key.height > bottom) bottom = key.y + key.height
        }
        return if (bottom > 0) bottom else keyboard?.mOccupiedHeight ?: 0
    }

    /** the keyboard window's decor view gets the touches that no child took (the strip under the keyboard belongs to the system's navigation bar views) */
    @JvmStatic fun install(ime: InputMethodService?) {
        try {
            val window: Window = ime?.window?.window ?: return
            window.decorView.setOnTouchListener(StripForwarder({ KeyboardSwitcher.getInstance().mainKeyboardView }, ::eligibleNow))
        } catch (t: Throwable) {
            count(C_ERROR)
        }
    }

    /** the setting is read at each touch-down; only on the main keyboard (not the emoji or clipboard view, not a popup panel, not the floating keyboard) */
    private fun eligibleNow(): Boolean {
        val sv = Settings.getValues()
        if (!sv.mVbTyping.spaceForgiving || sv.mIsFloatingKeyboard) return false
        val ks = KeyboardSwitcher.getInstance()
        return !ks.isShowingEmojiPalettes && !ks.isShowingClipboardHistory && !ks.isShowingPopupKeysPanel
    }

    /**
     * The decor view's touch listener. [view] is the keyboard view, [eligible] says whether a touch may be forwarded now (setting on, main keyboard). A touch that no child
     * of the window took arrives here with its DOWN; returning true on the DOWN makes the window deliver the rest of that finger's events here too (they are dispatched to the
     * view itself, as no child holds the touch), and they are handed on with the same shift. Any other finger is left to the window.
     */
    class StripForwarder(private val view: () -> MainKeyboardView?, private val eligible: () -> Boolean) : View.OnTouchListener {
        private var pointerId = -1
        private var shiftX = 0f
        private var shiftY = 0f
        private var downTime = 0L

        override fun onTouch(v: View, me: MotionEvent): Boolean {
            return try {
                handle(v, me)
            } catch (t: Throwable) {
                pointerId = -1
                count(C_ERROR)
                false
            }
        }

        private fun handle(decor: View, me: MotionEvent): Boolean {
            when (me.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointerId = -1
                    if (!eligible()) return false
                    val kv = view() ?: return false
                    val keyHeight = kv.keyboard?.mMostCommonKeyHeight ?: return false
                    if (!kv.isShown || kv.width <= 0 || kv.height <= 0) return false
                    val dl = IntArray(2); decor.getLocationOnScreen(dl)
                    val kl = IntArray(2); kv.getLocationOnScreen(kl)
                    val gx = (me.getX(0) + dl[0]).toInt()
                    val gy = (me.getY(0) + dl[1]).toInt()
                    if (!inStrip(gx, gy, kl[0], kl[0] + kv.width, kl[1] + kv.height, keyHeight, dl[1] + decor.height)) return false
                    // the finger's events reach the keyboard view in its own coordinates, moved so that the first lands at the same x on the last pixel row of the keys there
                    // (the view's bottom edge minus one, or higher where the keys end above it: the part of the view under the keys belongs to no key)
                    val keyBottom = bottomOfKeysAt(kv.keyboard, gx - kl[0])
                    val targetY = forwardY(keyBottom, kv.height)
                    shiftX = (dl[0] - kl[0]).toFloat()
                    shiftY = (dl[1] + targetY - gy).toFloat()
                    pointerId = me.getPointerId(0)
                    downTime = me.downTime
                    count(C_STRIP)
                    Log.d(LOG_TAG, "forwarded a touch below the keyboard: global x=$gx y=$gy, keyboard view bottom=${kl[1] + kv.height}, keys end at $keyBottom, forwarded to y=$targetY, key height=$keyHeight")
                    forward(kv, me, MotionEvent.ACTION_DOWN, 0)
                    return true
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> {
                    if (pointerId < 0) return false
                    val index = me.findPointerIndex(pointerId)
                    val action = me.actionMasked
                    if (index < 0) { if (action == MotionEvent.ACTION_CANCEL) pointerId = -1; return true }
                    if (action == MotionEvent.ACTION_POINTER_UP && me.actionIndex != index) return true // another finger lifted
                    val kv = view()
                    val forwarded = when (action) {
                        MotionEvent.ACTION_POINTER_UP -> MotionEvent.ACTION_UP
                        else -> action
                    }
                    if (kv != null) forward(kv, me, forwarded, index)
                    if (forwarded != MotionEvent.ACTION_MOVE) pointerId = -1
                    return true
                }
            }
            return pointerId >= 0
        }

        /** a one-finger copy of [index] of [me], moved by the shift of this touch, to the keyboard view */
        private fun forward(kv: View, me: MotionEvent, action: Int, index: Int) {
            val props = MotionEvent.PointerProperties(); me.getPointerProperties(index, props)
            val coords = MotionEvent.PointerCoords(); me.getPointerCoords(index, coords)
            coords.x += shiftX
            coords.y += shiftY
            val ev = MotionEvent.obtain(downTime, me.eventTime, action, 1, arrayOf(props), arrayOf(coords), me.metaState, me.buttonState,
                me.xPrecision, me.yPrecision, me.deviceId, me.edgeFlags, me.source, me.flags)
            try {
                dev.vibeboard.predict.VbPredict.onTouch(ev.actionMasked, 1)
                kv.dispatchTouchEvent(ev)
            } finally {
                ev.recycle()
            }
        }
    }
}
