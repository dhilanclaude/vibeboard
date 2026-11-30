// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.start

import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.PopupKeysKeyboard
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings

/**
 * Sliding the finger on a key that has a long-press menu opens the menu at once, as if the long-press timer had just fired
 * at the finger's position, so nobody has to hold first. PointerTracker asks [eligible] when a touch goes down and
 * [movedFarEnough] on every move; the rest is decided here.
 */
object SlideOpensPopup {
    /**
     * Distance from the touch-down point, in key widths, that opens the menu. Half a key: ordinary tap jitter and the roll of
     * a finger while typing fast stay well below it (and do nothing), while the finger is still inside the key, so the menu
     * opens before HeliBoard's own key selection by dragging would switch to the neighboring key (it needs 8 dp beyond the edge).
     */
    const val THRESHOLD = 0.5f

    /** the setting vb_slide_opens_popup_distance, in percent of a key's width: default (= [THRESHOLD]) and the range of the slider */
    const val DEFAULT_PERCENT = 50
    const val MIN_PERCENT = 25
    const val MAX_PERCENT = 100
    const val STEP_PERCENT = 5

    private val excludedCodes = setOf(
        Constants.CODE_SPACE, KeyCode.DELETE, KeyCode.SHIFT, KeyCode.CAPS_LOCK, KeyCode.SYMBOL_ALPHA, KeyCode.SYMBOL, KeyCode.ALPHA,
        KeyCode.LANGUAGE_SWITCH, KeyCode.NUMPAD, KeyCode.DPAD,
    )

    /** the setting and key part of the decision, without Android objects */
    @JvmStatic
    fun allowed(enabled: Boolean, lettersEnabled: Boolean, code: Int, hasPopups: Boolean, modifier: Boolean, noPanelPopup: Boolean): Boolean {
        if (!enabled || !hasPopups || modifier || noPanelPopup || code in excludedCodes) return false
        return lettersEnabled || !Character.isLetter(code)
    }

    /**
     * Whether a touch that goes down on [key] of [keyboard] may open the menu by sliding. [inputModeFree] is false while a
     * swipe or gesture typing input mode is active, or the key has a swipe gesture of its own.
     */
    @JvmStatic
    fun eligible(key: Key?, keyboard: Keyboard?, inputModeFree: Boolean): Boolean {
        if (key == null || keyboard == null || !inputModeFree || keyboard is PopupKeysKeyboard) return false
        val s = Settings.getValues()?.mVbStart ?: return false
        return allowed(
            s.slideOpensPopup, s.slideOpensPopupLetters, key.code, key.isLongPressEnabled && !key.popupKeys.isNullOrEmpty(),
            key.isModifier, key.hasNoPanelAutoPopupKey()
        )
    }

    /**
     * No other input mode owns a slide that starts on the key [code]: not a key swipe (space bar, Backspace), and not a letter key while
     * gestures are handled (swipe typing); the period and the other keys keep their popup on slide.
     */
    @JvmStatic
    fun inputModeFree(code: Int, gesturesHandled: Boolean, keySwipeAllowed: Boolean): Boolean =
        !keySwipeAllowed && !(gesturesHandled && code > 0 && Character.isLetter(code))

    /** the finger is ([dx], [dy]) pixels from where it went down, on a key [keyWidth] pixels wide; it opens the menu beyond [percent] of the key width */
    @JvmStatic
    @JvmOverloads
    fun movedFarEnough(dx: Int, dy: Int, keyWidth: Int, percent: Int = DEFAULT_PERCENT): Boolean {
        val limit = percent.coerceIn(MIN_PERCENT, MAX_PERCENT) / 100f * keyWidth
        return dx.toLong() * dx + dy.toLong() * dy > limit * limit
    }
}
