// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.view.inputmethod.EditorInfo
import dev.vibeboard.typing.EditorTrace
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
 * A view restart without an input restart: the field kept its focus, its search or send action hid the keyboard, the user moved the cursor into the
 * text while it was hidden, and the view was shown again (Telegram's search field). The EditorInfo is the one from the time the field gained focus
 * (an empty field: selection 0). The keyboard must work from what the editor reported, and what it reads must correct what it believes.
 */
class VbViewRestartTest : VbInputHarness() {
    private val connection get() = inputLogic.mConnection

    @AfterTest fun off() { EditorTrace.start(false, false, null, 0, 0, false) }

    @kotlin.test.BeforeTest fun dictionary() {
        FakeDictionary.typing["random"] = listOf(word("random", 10000), word("randomly", 9000))
        FakeDictionary.typing["ran"] = listOf(word("ran", 10000), word("random", 9000))
        FakeDictionary.typing["rand"] = listOf(word("random", 10000), word("rand", 9000))
        FakeDictionary.typing["rando"] = listOf(word("random", 10000), word("rando", 9000))
    }

    /** the field is empty at its start (selection 0), two words are typed, the action hides the keyboard (no input finish) */
    private fun typedAndHidden(typed: String = "four random") {
        setInputType(0x80001)
        type(typed)
        ShadowInputMethodService.viewShown = false
        latinIME.onFinishInputView(false)
        handleMessages()
    }

    /** the editor's cursor moves while the view is hidden */
    private fun editorMovesWhileHidden(position: Int, old: Int) {
        ShadowInputMethodService.selectionStart = position
        ShadowInputMethodService.selectionEnd = position
        latinIME.onUpdateSelection(old, old, position, position, -1, -1)
    }

    /** the view is shown again without an input start; the EditorInfo still has the selection from the focus time (0) */
    private fun viewShownAgain() {
        ShadowInputMethodService.viewShown = true
        val ei = EditorInfo()
        ei.inputType = 0x80001
        ei.initialSelStart = 0; ei.initialSelEnd = 0
        latinIME.mHandler.onStartInputView(ei, false)
        handleMessages()
    }

    @Test fun `a view restart takes the position from the selection the editor reported while hidden, not from the stale EditorInfo`() {
        // a field longer than the cache: the text read cannot tell the position, only the editor's report can
        val long = "x".repeat(2000)
        typedAndHidden("four random")
        ShadowInputMethodService.text = long
        editorMovesWhileHidden(1500, 11)
        viewShownAgain()
        assertEquals(1500, connection.expectedSelectionStart, "the position the editor reported, not the initial 0")
        assertTrue(connection.vbCachedLength() > 0, "the text before the cursor is cached")
    }

    @Test fun `a read of 8 characters before a believed cursor at 0 corrects the position and the cache`() {
        typedAndHidden()
        // the editor's report never reached us (or never came): only the EditorInfo (0) and the text can tell
        ShadowInputMethodService.selectionStart = 8
        ShadowInputMethodService.selectionEnd = 8
        viewShownAgain()
        assertEquals(8, connection.expectedSelectionStart, "8 characters precede the cursor")
        assertEquals("four ran", connection.vbCachedTextBeforeCursor(), "the cache holds the text that was read")
    }

    @Test fun `after the restart the word under the cursor is resumed at the right place and suggestions show`() {
        typedAndHidden()
        editorMovesWhileHidden(8, 11)
        viewShownAgain()
        assertTrue(composer.isComposingWord, "the word is resumed")
        assertEquals("random", composer.typedWord)
        assertEquals(5, ShadowInputMethodService.composingStart, "composing region 5..11")
        assertEquals(11, ShadowInputMethodService.composingEnd)
        assertTrue(strip.isNotEmpty(), "suggestions show: $strip")
    }

    @Test fun `a held backspace after the restart behaves as in a healthy field`() {
        typedAndHidden()
        editorMovesWhileHidden(8, 11)
        viewShownAgain()
        backspace()
        repeat(6) { backspaceRepeat() }
        val broken = text
        // a healthy field: the same cursor reached by a tap while the keyboard was shown
        resetHarness()
        setInputType(0x80001)
        type("four random")
        setCursorPosition(8)
        backspace()
        repeat(6) { backspaceRepeat() }
        assertEquals(text, broken, "same result as in a field that never lost its position")
        assertTrue(broken.length < 11 - 3, "more than one character per repeat: '$broken'")
    }

    @Test fun `an update that nothing of ours explains is applied, an echo of our own typing is not`() {
        setText("")
        type("abc")
        // fast typing: the editor reports intermediate positions late, right after our writes
        assertTrue(connection.isBelatedExpectedUpdate(1, 2, 1, 2, -1, -1), "an echo of our own writes")
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(5000))
        assertFalse(connection.isBelatedExpectedUpdate(1, 2, 1, 2, -1, -1), "without a write of ours a long time: the editor's news")
        // no movement at all (a composing-only update) that disagrees with the belief is not an echo of a move either
        type("d")
        assertFalse(connection.isBelatedExpectedUpdate(2, 2, 2, 2, 0, 2), "an update that does not move the cursor cannot be the echo of a move")
    }

    @Test fun `a held backspace on a believed cursor 0 does not drop the editor's updates`() {
        typedAndHidden()
        ShadowInputMethodService.viewShown = true
        // belief forced to the wrong state of the trace: cursor 0, empty cache
        val f = RichInputConnection::class.java
        f.getDeclaredField("mExpectedSelStart").apply { isAccessible = true }.setInt(connection, 0)
        f.getDeclaredField("mExpectedSelEnd").apply { isAccessible = true }.setInt(connection, 0)
        (f.getDeclaredField("mCommittedTextBeforeComposingText").apply { isAccessible = true }.get(connection) as StringBuilder).setLength(0)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(5000))
        // the editor says 8,8 and then 7,7 ...: with nothing of ours pending these are its news
        assertFalse(connection.isBelatedExpectedUpdate(8, 8, 8, 8, 0, 3))
        assertFalse(connection.isBelatedExpectedUpdate(8, 7, 8, 7, -1, -1))
    }

    @Test fun `backspace reads the live selection and acts on it when a composing word sits over a believed empty field`() {
        setInputType(0x80001)
        type("four random")
        // the trace's state: the keyboard believes cursor 0 and no text, the editor has the cursor at 8, a word composing in the keyboard
        val f = RichInputConnection::class.java
        f.getDeclaredField("mExpectedSelStart").apply { isAccessible = true }.setInt(connection, 0)
        f.getDeclaredField("mExpectedSelEnd").apply { isAccessible = true }.setInt(connection, 0)
        (f.getDeclaredField("mCommittedTextBeforeComposingText").apply { isAccessible = true }.get(connection) as StringBuilder).setLength(0)
        ShadowInputMethodService.selectionStart = 8
        ShadowInputMethodService.selectionEnd = 8
        assertTrue(composer.isComposingWord, "precondition: a word is composing")
        backspace()
        assertEquals("four radom", text)
        assertEquals(7, connection.expectedSelectionStart, "the position is the editor's, minus the deleted character")
        assertEquals("four ra", connection.vbCachedTextBeforeCursor())
    }
}
