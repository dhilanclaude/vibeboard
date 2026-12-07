// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Bug hunt 2, area C: commit and revert (Backspace undo of an autocorrection, Enter, held Backspace, undo after cursor moves, more typing, a pick), and a revert with an editor that reports its changes late (fast typing).
 * and the same key sequences with an editor that tells about its changes late (fast typing): the final text must not depend on when the editor reports.
 * Synthetic text only.
 */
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
class VbHunt2CTest : VbInputHarness() {
    private val originalAsync = ShadowInputMethodService.asyncBatch

    @BeforeTest fun setUp() {
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000), word("Mondays", 400000))
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_ACTION_NONE
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
    }

    @AfterTest fun restore() { ShadowInputMethodService.asyncBatch = originalAsync }

    private fun revert(on: Boolean) = latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, on) }

    private fun raw(cp: Int) { latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(cp)) }
    private fun rawBackspace() {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
    }

    // ---------- revert, undo twice, after movement ----------

    @Test fun `revert then a second backspace deletes a letter of the typed word`() {
        revert(true)
        typeAt("monady ")
        assertEquals("monday ", text)
        backspace(); assertEquals("monady", text)
        backspace(); assertEquals("monad", text)
    }

    @Test fun `revert restores the capital the user typed`() {
        revert(true)
        typeShifted("monady"); key(' '.code)
        assertEquals("Monday ", text)
        backspace()
        assertEquals("Monady", text)
    }

    @Test fun `no revert after the cursor went away and came back`() {
        revert(true)
        typeAt("monady ")
        setCursorPosition(3); setCursorPosition(text.length)
        backspace()
        assertEquals("monday", text, "a plain Backspace: the space")
    }

    @Test fun `no revert after more typing`() {
        revert(true)
        typeAt("monady "); key('a'.code)
        backspace(); assertEquals("monday ", text)
        backspace(); assertEquals("monday", text)
    }

    @Test fun `revert in the middle of the text leaves the rest alone`() {
        revert(true)
        setText("zz  tail"); setCursorPosition(3)
        typeAt("monady "); backspace()
        assertTrue(text.contains("zz monady") && text.endsWith("tail") && !text.contains("monday") && text.split("tail").size == 2, text)
    }

    @Test fun `backspace after a pick takes only the space`() {
        revert(true)
        typeAt("monady"); pick("monday")
        assertTrue(text.endsWith(" "), text)
        val picked = text
        backspace()
        assertEquals(picked.dropLast(1), text)
    }

    @Test fun `a space after a revert does not correct again`() {
        revert(true)
        typeAt("monady "); backspace()
        key(' '.code)
        assertEquals("monady ", text)
    }

    @Test fun `held backspace after a revert deletes everything`() {
        revert(true)
        typeAt("monady "); backspace()
        var guard = 0
        while (text.isNotEmpty() && guard++ < 30) backspaceRepeat(50)
        releaseBackspace()
        assertEquals("", text)
        key('q'.code)
        assertEquals("q", text)
    }

    @Test fun `undo of an Enter correction restores the typed word`() {
        revert(true)
        typeAt("monady"); key('\n'.code)
        assertEquals("monday\n", text)
        backspace()
        assertTrue(text.startsWith("monady") && !text.contains("monday"), text)
    }

    // ---------- learning side effects ----------

    @Test fun `delete all after a correction leaves nothing and no revert`() {
        revert(true)
        typeAt("monady ")
        val n = text.length
        ShadowInputMethodService.selectionStart = 0; ShadowInputMethodService.selectionEnd = n
        latinIME.onUpdateSelection(n, n, 0, n, -1, -1); handleMessages()
        backspace()
        assertEquals("", text)
        key('q'.code)
        assertEquals("q", text)
    }

    @Test fun `held backspace right after a correction with reverts off`() {
        revert(false)
        typeAt("monady ")
        backspace()
        var guard = 0
        while (text.isNotEmpty() && guard++ < 30) backspaceRepeat(50)
        releaseBackspace()
        assertEquals("", text)
        key('q'.code)
        assertEquals("q", text)
    }

    // a fast Backspace right after the Space: the editor reports the Space's commit afterwards (old selection = where the revert put the cursor back)
    @Test fun `the space after a revert survives a late editor report`() {
        revert(true)
        type("monady")
        ShadowInputMethodService.asyncBatch = true
        raw(' '.code)
        rawBackspace()
        handleMessages() // the editor tells about both changes now
        ShadowInputMethodService.asyncBatch = false
        assertEquals("monady", text)
        key('x'.code)
        assertEquals("monady x", text)
    }

    @Test fun `the same in step`() {
        revert(true)
        type("monady"); key(' '.code); backspace()
        assertEquals("monady", text)
        key('x'.code)
        assertEquals("monady x", text)
    }
}
