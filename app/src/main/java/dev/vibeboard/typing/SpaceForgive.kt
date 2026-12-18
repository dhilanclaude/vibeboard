// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.inputmethodservice.InputMethodService
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.Window
import dev.vibeboard.auto.AutoSettings
import dev.vibeboard.auto.AutoSpace
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.latin.settings.Settings

/**
 * Forgiving space bar (setting `vb_space_forgiving`; chosen by the keyboard unless the person set it, see dev.vibeboard.auto.AutoSpace; docs/engine-decoder.md, section "Forgiving space bar"). A tap that starts on the
 * space bar, or lands right under it, and slips off the keyboard still types a space. ONLY a space, and only a TAP ([SpaceTap]): short, small, not cancelled, no motion upward, one finger.
 *  - A (PointerTracker.vbSpaceRoll): a finger that went down on the space bar (not a key swipe, no popup panel) and then leaves every key, for example by rolling out below the bottom edge of the keyboard, keeps the
 *    space bar as its key while it is within [KEEP_KEY_HEIGHTS] key heights of where it went down, and the lift types the space if the touch was a tap. Counter `spaceforgive.kept`.
 *  - B ([StripForwarder]): the window of the keyboard extends below the keyboard view over the strip of the screen where the system's navigation bar sits. A touch that goes down in the top [STRIP_KEY_HEIGHTS] key heights
 *    of that strip, under the space bar (its width plus [SpaceTap.SIDE_MARGIN_KH] key heights on each side), is watched; if it is a tap, the keyboard view gets a touch on the space bar at that x. Under any other key it
 *    does nothing, as before this setting existed; a swipe up to home, a back swipe or a drag fails the tap test and types nothing. Counter `spaceforgive.strip`.
 * Nothing here ever throws into a touch path: a failure is counted (`spaceforgive.error`) and the touch is left alone.
 */
object SpaceForgive {
    const val C_KEPT = "spaceforgive.kept"
    const val C_STRIP = "spaceforgive.strip"
    const val C_ERROR = "spaceforgive.error"
    const val LOG_TAG = "VbSpaceForgive"
    private const val CODE_SPACE = 32

    /** tests read the counters here (the collector is not running in a unit test) */
    @Volatile @JvmField var countHook: ((String) -> Unit)? = null

    @JvmStatic fun count(name: String) {
        try { countHook?.invoke(name) } catch (_: Throwable) {}
        VbTouch.counted(name)
    }

    /** set while the strip's tap is handed to the keyboard view: the tracker does not count that touch a second time as a space tap (the strip counted it) */
    @Volatile @JvmField var forwarding = false

    /** a finger that left every key keeps the space bar within this many key heights of its down point */
    const val KEEP_KEY_HEIGHTS = SpaceTap.ROLL_TRAVEL_KH
    /** the part of the strip under the keyboard that is watched: this many key heights (or the whole strip when it is lower) */
    const val STRIP_KEY_HEIGHTS = 0.6

    /** whether the setting is in effect: the person's own stored value, else what the keyboard chose */
    @JvmStatic fun effective(vt: VbTypingSettings): Boolean = if (vt.spaceForgivingStored) vt.spaceForgiving else AutoSettings.spaceForgiveOn()

    /** A: the finger is [dx], [dy] px from where it went down; [keyHeight] is the keyboard's usual key height in px. */
    @JvmStatic fun keeps(dx: Int, dy: Int, keyHeight: Int): Boolean {
        if (keyHeight <= 0) return false
        val limit = KEEP_KEY_HEIGHTS * keyHeight
        return dx.toDouble() * dx + dy.toDouble() * dy <= limit * limit
    }

    /** B: how many px below the keyboard view a touch may land and still be watched (the strip's own height when that is less than 0.6 key heights) */
    @JvmStatic fun stripReach(keyHeight: Int, stripHeight: Int): Int = minOf(stripHeight, Math.round(STRIP_KEY_HEIGHTS * keyHeight).toInt()).coerceAtLeast(0)

    /**
     * B: whether a touch at the global ([x], [y]) is in the part of the strip that is watched: x inside the keyboard view ([viewLeft] until [viewRight]) and y from the
     * view's bottom edge down by [stripReach] ([windowBottom] is the bottom of the window, which bounds the strip).
     */
    @JvmStatic fun inStrip(x: Int, y: Int, viewLeft: Int, viewRight: Int, viewBottom: Int, keyHeight: Int, windowBottom: Int): Boolean {
        val reach = stripReach(keyHeight, windowBottom - viewBottom)
        return reach > 0 && x >= viewLeft && x < viewRight && y >= viewBottom && y < viewBottom + reach
    }

    /** B: the y, in the keyboard view's own coordinates, where a touch from the strip is put: the last pixel row of the keys ([keyBottom], the lowest edge of the space bar), never below the view */
    @JvmStatic fun forwardY(keyBottom: Int, viewHeight: Int): Int = minOf(viewHeight - 1, keyBottom - 1).coerceAtLeast(0)

    /** the space bar of the keyboard that lies under [x] (keyboard coordinates, within the side margin), or null: there is none, or another key is there */
    private fun spaceKeyAt(keyboard: helium314.keyboard.keyboard.Keyboard?, x: Int, keyHeight: Int): helium314.keyboard.keyboard.Key? {
        for (key in keyboard?.sortedKeys ?: emptyList()) {
            if (key.code == CODE_SPACE && SpaceTap.underSpace(x, key.x, key.x + key.width, keyHeight)) return key
        }
        return null
    }

    /** the keyboard window's decor view gets the touches that no child took (the strip under the keyboard belongs to the system's navigation bar views) */
    @JvmStatic fun install(ime: InputMethodService?) {
        try {
            val window: Window = ime?.window?.window ?: return
            window.decorView.setOnTouchListener(StripForwarder({ KeyboardSwitcher.getInstance().mainKeyboardView }, ::eligibleNow, ::forgiveNow, { AutoSpace.counting() }))
        } catch (t: Throwable) {
            count(C_ERROR)
        }
    }

    /** only on the main keyboard (not the emoji or clipboard view, not a popup panel, not the floating keyboard) */
    private fun eligibleNow(): Boolean {
        val sv = Settings.getValues()
        if (sv.mIsFloatingKeyboard) return false
        val ks = KeyboardSwitcher.getInstance()
        return !ks.isShowingEmojiPalettes && !ks.isShowingClipboardHistory && !ks.isShowingPopupKeysPanel
    }

    /** the setting is read at each touch-down */
    private fun forgiveNow(): Boolean = effective(Settings.getValues().mVbTyping)

    /**
     * The decor view's touch listener. [view] is the keyboard view, [eligible] says whether the main keyboard is showing, [forgive] whether the setting is in effect, [watching] whether the keyboard counts
     * what the setting would do ("Let the keyboard choose"). A touch that no child of the window took arrives here with its DOWN. It is taken (true) only if it is in the strip under the space bar and the
     * setting is in effect or the keyboard is watching; its later events then come here too. It is NOT handed to the keyboard at once: the whole touch is judged first ([SpaceTap.Track]), and only a tap
     * that lifts is handed on as a quick touch on the space bar (down and up). Anything else, a swipe up to home, a back swipe, a long rest, a second finger, a cancel, ends with nothing typed.
     */
    class StripForwarder(private val view: () -> MainKeyboardView?, private val eligible: () -> Boolean, private val forgive: () -> Boolean, private val watching: () -> Boolean) : View.OnTouchListener {
        private var pointerId = -1
        private var track: SpaceTap.Track? = null
        private var counted = false
        private var fx = 0; private var fy = 0           // where the tap is put in the keyboard view's coordinates
        private var downTime = 0L
        private var downEventTime = 0L

        override fun onTouch(v: View, me: MotionEvent): Boolean {
            return try {
                handle(v, me)
            } catch (t: Throwable) {
                pointerId = -1; track = null
                count(C_ERROR)
                false
            }
        }

        private fun reject() { if (!counted) { counted = true; AutoSpace.rejected(true) } }

        private fun handle(decor: View, me: MotionEvent): Boolean {
            when (me.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointerId = -1; track = null
                    if (!eligible()) return false
                    val kv = view() ?: return false
                    val keyHeight = kv.keyboard?.mMostCommonKeyHeight ?: return false
                    if (!kv.isShown || kv.width <= 0 || kv.height <= 0) return false
                    val dl = IntArray(2); decor.getLocationOnScreen(dl)
                    val kl = IntArray(2); kv.getLocationOnScreen(kl)
                    val gx = (me.getX(0) + dl[0]).toInt()
                    val gy = (me.getY(0) + dl[1]).toInt()
                    if (!inStrip(gx, gy, kl[0], kl[0] + kv.width, kl[1] + kv.height, keyHeight, dl[1] + decor.height)) return false
                    val on = forgive(); val watch = watching()
                    if (watch) AutoSpace.stripSeen()
                    val space = spaceKeyAt(kv.keyboard, gx - kl[0], keyHeight) ?: return false   // under any other key: nothing, as before the setting existed
                    if (!on && !watch) return false
                    fx = SpaceTap.intoSpace(gx - kl[0], space.x, space.x + space.width)
                    fy = forwardY(space.y + space.height, kv.height)

                    pointerId = me.getPointerId(0)
                    downTime = me.downTime; downEventTime = me.eventTime
                    track = SpaceTap.Track(gx, gy, me.eventTime, keyHeight, SpaceTap.STRIP_TRAVEL_KH)
                    counted = false
                    Log.d(LOG_TAG, "watching a touch below the keyboard: global x=$gx y=$gy, keyboard view bottom=${kl[1] + kv.height}, key height=$keyHeight")
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (pointerId < 0) return false
                    track?.secondFinger(); reject()
                    return true
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> {
                    if (pointerId < 0) return false
                    val tr = track
                    val action = me.actionMasked
                    if (action == MotionEvent.ACTION_CANCEL) { tr?.cancel(); reject(); end(); return true }
                    val index = me.findPointerIndex(pointerId)
                    if (index < 0) return true
                    if (action == MotionEvent.ACTION_POINTER_UP && me.actionIndex != index) return true // another finger lifted
                    val dl = IntArray(2); decor.getLocationOnScreen(dl)
                    val gx = (me.getX(index) + dl[0]).toInt(); val gy = (me.getY(index) + dl[1]).toInt()
                    if (action == MotionEvent.ACTION_MOVE) {
                        if (tr != null && !tr.move(gx, gy, me.eventTime)) reject()
                        return true
                    }
                    // the lift
                    val tap = tr != null && tr.lift(gx, gy, me.eventTime)
                    if (!tap) reject()
                    else {
                        AutoSpace.rescued(true, downEventTime, me.eventTime)
                        if (forgive()) handOn(view(), me, index)
                    }
                    end()
                    return true
                }
            }
            return pointerId >= 0
        }

        private fun end() { pointerId = -1; track = null }

        /** the tap as a quick touch on the space bar: down at the time it went down, up at the lift, both at ([fx], [fy]) of the keyboard view */
        private fun handOn(kv: MainKeyboardView?, me: MotionEvent, index: Int) {
            if (kv == null) return
            val props = MotionEvent.PointerProperties(); me.getPointerProperties(index, props)
            val coords = MotionEvent.PointerCoords(); me.getPointerCoords(index, coords)
            coords.x = fx.toFloat(); coords.y = fy.toFloat()
            val down = MotionEvent.obtain(downTime, downEventTime, MotionEvent.ACTION_DOWN, 1, arrayOf(props), arrayOf(coords), me.metaState, me.buttonState, me.xPrecision, me.yPrecision, me.deviceId, me.edgeFlags, me.source, me.flags)
            val up = MotionEvent.obtain(downTime, me.eventTime, MotionEvent.ACTION_UP, 1, arrayOf(props), arrayOf(coords), me.metaState, me.buttonState, me.xPrecision, me.yPrecision, me.deviceId, me.edgeFlags, me.source, me.flags)
            forwarding = true
            try {
                count(C_STRIP)
                dev.vibeboard.predict.VbPredict.onTouch(MotionEvent.ACTION_DOWN, 1)
                kv.dispatchTouchEvent(down)
                dev.vibeboard.predict.VbPredict.onTouch(MotionEvent.ACTION_UP, 1)
                kv.dispatchTouchEvent(up)
            } finally {
                forwarding = false
                down.recycle(); up.recycle()
            }
        }
    }
}
