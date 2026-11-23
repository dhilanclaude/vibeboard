// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Every press of Backspace has the key feedback exactly once, whatever it deletes: a selection, nothing at all, a key event. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
    VbShadowFeedback::class,
])
class VbBackspacePressFeedbackTest : VbInputHarness() {
    @BeforeTest fun clear() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        VbShadowFeedback.haptics.clear()
        VbShadowFeedback.sounds.clear()
    }

    /** what KeyboardActionListenerImpl does: feedback in onPressKey (repeatCount 0 for the press), then the key code */
    private fun press() {
        latinIME.hapticAndAudioFeedback(KeyCode.DELETE, 0, HapticEvent.KEY_PRESS)
        backspace()
    }

    /** the key-down feedback alone: the fake editor cannot take a deletion before position 0 (a real one ignores it), and the press feedback
     *  is decided at the key down, before the key's event */
    private fun pressAtStart() = latinIME.hapticAndAudioFeedback(KeyCode.DELETE, 0, HapticEvent.KEY_PRESS)

    private fun repeat(n: Int) {
        latinIME.hapticAndAudioFeedback(KeyCode.DELETE, n, HapticEvent.KEY_REPEAT)
        backspaceRepeat()
    }

    private fun assertFeedback(n: Int, why: String) {
        assertEquals(n, VbShadowFeedback.haptics.size, "haptics: $why")
        assertEquals(n, VbShadowFeedback.sounds.size, "sounds: $why")
        VbShadowFeedback.haptics.clear()
        VbShadowFeedback.sounds.clear()
    }

    private fun select(start: Int, end: Int) {
        val oldStart = ShadowInputMethodService.selectionStart
        val oldEnd = ShadowInputMethodService.selectionEnd
        ShadowInputMethodService.selectionStart = start
        ShadowInputMethodService.selectionEnd = end
        latinIME.onUpdateSelection(oldStart, oldEnd, start, end, -1, -1)
        handleMessages()
    }

    @Test fun `the whole text selected and deleted`() {
        setText("we went to the market")
        select(0, 21)
        press()
        assertEquals("", text)
        assertFeedback(1, "select all + Backspace")
        (1..2).forEach { latinIME.hapticAndAudioFeedback(KeyCode.DELETE, it, HapticEvent.KEY_REPEAT) } // held on: nothing left to delete
        assertFeedback(0, "repeats with nothing to delete")
    }

    @Test fun `a selection in the middle`() {
        setText("we went to the market")
        select(3, 8)
        press()
        assertEquals("we to the market", text)
        assertFeedback(1, "selection + Backspace")
    }

    @Test fun `an empty field and the start of the text`() {
        setText("")
        pressAtStart()
        assertFeedback(1, "empty field")
        setText("market")
        setCursorPosition(0)
        pressAtStart()
        assertFeedback(1, "start of the text")
    }

    @Test fun `an ordinary press and a press after a word`() {
        typeAt("alpha beta ")
        press()
        assertFeedback(1, "press after a space")
        press()
        assertFeedback(1, "press in a word")
    }

    @Test fun `a field that gets key events`() {
        setInputType(InputType.TYPE_NULL)
        setText("")
        press()
        assertFeedback(1, "TYPE_NULL press")
        repeat(1); repeat(2); repeat(3)
        assertFeedback(3, "TYPE_NULL repeats: each one is a delete key event")
    }

    @Test fun `the cursor position is unknown`() {
        setText("leaving the city ")
        setCursorPosition(9)
        ShadowInputMethodService.nullReadsLeft = 1
        setCursorPosition(17)
        ShadowInputMethodService.nullReadsLeft = 0
        press()
        assertFeedback(1, "press with the cursor unknown")
    }
}
