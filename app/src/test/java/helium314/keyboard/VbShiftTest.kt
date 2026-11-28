// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import dev.vibeboard.settings.oldDefaults
import android.text.InputType
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.PointerTracker
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Sentence auto-capitalization and the Shift key, with the real keyboard view and touch events (like InputTest). */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowInputMethodService::class,
    ShadowLooper::class,
])
class VbShiftTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val keyboardSwitcher = KeyboardSwitcher.getInstance()
    private val element get() = keyboardSwitcher.keyboard?.mId?.element
    private var lastTouch = ""
    private val activePointers get() = PointerTracker::class.java.getDeclaredMethod("getActivePointerTrackerCount").apply { isAccessible = true }.invoke(null)

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
        keyboardSwitcher.onCreateInputView(latinIME, true)
        keyboardSwitcher.reloadMainKeyboard()
    }

    // pointers left down by an earlier test (see InputTest) are static state and count as a second finger: release them
    @AfterTest fun releasePointers() = releaseAllPointers()

    private fun releaseAllPointers() {
        keyboardSwitcher.mainKeyboardView?.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
    }

    @BeforeTest fun reset() {
        releaseAllPointers()
        lastTouch = ""
        keyboardSwitcher.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        latinIME.prefs().edit { clear(); oldDefaults() }
    }

    @Test fun `sentence capitalisation is off by default and does not shift the keyboard`() {
        startField()
        assertEquals(false, Settings.getValues().mAutoCap)
        assertEquals(KeyboardElement.ALPHABET, element)
        type('a')
        assertEquals("a", ShadowInputMethodService.text)
    }

    @Test fun `with sentence capitalisation on the keyboard starts shifted and one tap on Shift cancels the automatic capital`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CAP, true) }
        startField()
        assertEquals(KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED, element)

        touchKey(KeyCode.SHIFT, MotionEvent.ACTION_DOWN)
        touchKey(KeyCode.SHIFT, MotionEvent.ACTION_UP)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        // not caps lock, not manually shifted: plain lowercase
        assertEquals(KeyboardElement.ALPHABET, element)

        type('a')
        assertEquals("a", ShadowInputMethodService.text)
        assertEquals(KeyboardElement.ALPHABET, element)
    }

    @Test fun `without touching Shift the first letter is capitalised`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CAP, true) }
        startField()
        assertEquals(KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED, element)
        type('a')
        assertEquals("A", ShadowInputMethodService.text, "last touch: $lastTouch")
        assertEquals(KeyboardElement.ALPHABET, element) // and the next letter is not
    }

    @Test fun `a second quick tap on Shift is caps lock as usual`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CAP, true) }
        startField()
        touchKey(KeyCode.SHIFT, MotionEvent.ACTION_DOWN)
        touchKey(KeyCode.SHIFT, MotionEvent.ACTION_UP)
        touchKey(KeyCode.SHIFT, MotionEvent.ACTION_DOWN, 50L)
        touchKey(KeyCode.SHIFT, MotionEvent.ACTION_UP, 50L)
        assertEquals(KeyboardElement.ALPHABET_SHIFT_LOCKED, element)
    }

    @Test fun `Shift pressed and released with nothing automatic is a normal manual shift`() {
        startField()
        touchKey(KeyCode.SHIFT, MotionEvent.ACTION_DOWN)
        touchKey(KeyCode.SHIFT, MotionEvent.ACTION_UP)
        assertTrue(element == KeyboardElement.ALPHABET_MANUAL_SHIFTED)
        type('a')
        assertEquals("A", ShadowInputMethodService.text)
        assertEquals(KeyboardElement.ALPHABET, element)
    }

    private fun startField(inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) {
        ShadowInputMethodService.currentInputType = inputType
        val ei = EditorInfo()
        ei.inputType = inputType
        latinIME.mHandler.onStartInput(ei, false)
        latinIME.mHandler.onStartInputView(ei, false)
        keyboardSwitcher.updateShiftState(latinIME.currentAutoCapsState, null)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
    }

    private fun type(c: Char) {
        touchKey(c.lowercaseChar().code, MotionEvent.ACTION_DOWN)
        touchKey(c.lowercaseChar().code, MotionEvent.ACTION_UP)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
    }

    private fun touchKey(code: Int, action: Int, eventTime: Long = 0L) {
        val kb = keyboardSwitcher.keyboard!!
        val key = (kb.getKey(code) ?: kb.getKey(Character.toUpperCase(code)))!!
        val x = key.x + key.height / 2
        val y = key.y + key.width / 2
        lastTouch += " [active=$activePointers "; lastTouch += "code=$code key=${key.code} label=${key.label} x=$x y=$y element=${kb.mId.element} shiftMode=${keyboardSwitcher.keyboardCapsMode} action=$action]"
        val me = MotionEvent.obtain(0L, eventTime, action, x.toFloat(), y.toFloat(), 0)
        keyboardSwitcher.mainKeyboardView!!.onTouchEvent(me)
    }
}
