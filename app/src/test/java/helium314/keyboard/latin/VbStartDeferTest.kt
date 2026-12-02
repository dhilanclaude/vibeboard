// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.ShadowInputMethodService.Companion.selectionEnd
import helium314.keyboard.ShadowInputMethodService.Companion.selectionStart
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
/**
 * The keyboard's window must come up at once when a field asks for it. A view start that waits for the editor's answer (an editor that is busy for a
 * quarter of a second, such as a browser's address bar that has just taken the focus from a web page) delays the window past the end of the system's
 * hide animation of the previous field, and the end of that animation hides the keyboard again: one tap on the field, focus but no keyboard.
 * So the start itself does not read the editor; the read follows as a message once the start has returned.
 */
class VbStartDeferTest : VbInputHarness() {
    @Test fun `a view start does not read the editor, the message after it does`() {
        ShadowInputMethodService.text = "hello big world"
        selectionStart = 15
        selectionEnd = 15
        val ei = EditorInfo()
        ei.inputType = ShadowInputMethodService.currentInputType
        ei.imeOptions = ShadowInputMethodService.currentImeOptions
        latinIME.mHandler.onStartInput(ei, false)
        latinIME.mHandler.onStartInputView(ei, false)
        assertEquals(-1, inputLogic.mConnection.expectedSelectionStart, "the start returned without waiting for the editor")
        handleMessages()
        assertEquals(15, inputLogic.mConnection.expectedSelectionStart, "the read followed")
    }
}
