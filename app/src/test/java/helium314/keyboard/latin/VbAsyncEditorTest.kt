// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * An editor that applies the edits of a batch only at its end and answers every read inside the batch with the text from before it (a
 * Compose text field), telling the changes afterwards with onUpdateSelection. The sequence of a bug report: a word and a comma, Backspace held
 * through the comma and the word, released, a letter typed: the deleted word must not come back.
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
class VbAsyncEditorTest : VbInputHarness() {
    private val original = ShadowInputMethodService.asyncBatch

    @BeforeTest fun asyncEditor() {
        ShadowInputMethodService.asyncBatch = true
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
    }

    @AfterTest fun restore() { ShadowInputMethodService.asyncBatch = original }

    @Test fun `the editor applies a batch at its end`() {
        key('a'.code)
        key('b'.code)
        assertEquals("ab", text)
        latinIME.mInputLogic.mConnection.beginBatchEdit()
        ShadowInputMethodService.callLog.clear()
        latinIME.mInputLogic.mConnection.commitText("zz", 1)
        assertEquals("ab", text) // not applied yet
        latinIME.mInputLogic.mConnection.endBatchEdit()
        assertEquals("zz", text) // commitText replaces the composing "ab"
        assertEquals(1, ShadowInputMethodService.pendingUpdates.size)
        handleMessages()
        assertTrue(ShadowInputMethodService.pendingUpdates.isEmpty())
    }

    private fun typeWordAndComma() {
        setText("")
        type("abcd,")
        assertEquals("abcd, ", text)
    }

    private fun deleteEvent(repeat: Boolean) = latinIME.onEvent(helium314.keyboard.event.Event.createSoftwareKeypressEvent(
        helium314.keyboard.event.Event.NOT_A_CODE_POINT, helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.DELETE, 0,
        helium314.keyboard.latin.common.Constants.NOT_A_COORDINATE, helium314.keyboard.latin.common.Constants.NOT_A_COORDINATE, repeat))

    /** the editor tells about a change a few milliseconds after the call, the keyboard's own delayed messages (resume) come later still */
    private fun editorTells() { while (deliverEditorUpdates()) { /* all of them */ } }

    @Test fun `hold through the comma and the word, release, type a letter`() {
        typeWordAndComma()
        deleteEvent(false) // touch-down: the automatic space
        editorTells()
        assertEquals("abcd,", text)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100))
        deleteEvent(true) // the first repeat: the comma
        editorTells()
        assertEquals("abcd", text)
        handleMessages() // the resume that the first update posted comes now, with the key still down
        var guard = 0
        while (text.isNotEmpty() && guard++ < 40) {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
            deleteEvent(true)
            editorTells()
            if (guard == 2) handleMessages()
        }
        assertEquals("", text)
        assertEquals("", composer.typedWord, "the composer holds nothing of the deleted word")
        releaseBackspace()
        handleMessages()
        assertEquals("", text)
        key('x'.code)
        assertEquals("x", text)
        assertEquals("x", composer.typedWord)
        assertEquals("x", ShadowInputMethodService.composingText)
        key('y'.code)
        assertEquals("xy", text)
    }


    @Test fun `the same with a hold that stops in the middle, and with taps`() {
        type("one, two,")
        backspace()
        repeat(4) { backspaceRepeat(150) }
        releaseBackspace(); handleMessages()
        val rest = text
        assertTrue("one, two,  ".startsWith(rest), rest)
        key('x'.code)
        assertEquals(rest + "x", text)
        // taps to empty, then a letter
        setText("")
        type("abcd,")
        var guard = 0
        while (text.isNotEmpty() && guard++ < 30) backspace()
        handleMessages()
        assertEquals("", text)
        key('q'.code)
        assertEquals("q", text)
        assertEquals("q", composer.typedWord)
    }

    @Test fun `no resume while Backspace is held`() {
        typeWordAndComma()
        backspace()
        backspaceRepeat(100)
        val before = ShadowInputMethodService.callLog.size
        repeat(3) { backspaceRepeat(50) }
        handleMessages()
        assertFalse(ShadowInputMethodService.callLog.drop(before).any { it == "setComposingRegion" }, ShadowInputMethodService.callLog.drop(before).toString())
    }
}
