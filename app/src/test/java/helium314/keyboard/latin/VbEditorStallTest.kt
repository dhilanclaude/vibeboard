// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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
 * An editor that is slow to answer or does not answer at all (a busy app or phone: a read that times out on its way to the app
 * returns null). Backspace must keep deleting words when held and bring suggestions back, without the user having to tap elsewhere.
 */
class VbEditorStallTest : VbInputHarness() {
    @kotlin.test.BeforeTest fun backspaceDoesNotRevert() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        FakeDictionary.typing["worl"] = listOf(word("world", 10000), word("worm", 9000))
        FakeDictionary.typing["world"] = listOf(word("world", 10000), word("worlds", 9000))
        FakeDictionary.typing["thre"] = listOf(word("three", 10000), word("there", 9000))
    }

    private val connection get() = inputLogic.mConnection
    private val log get() = ShadowInputMethodService.callLog

    /** the editor tells about a cursor move it made itself (a Backspace sent as a key event, or a tap) */
    private fun editorMoved(old: Int, new: Int) {
        latinIME.onUpdateSelection(old, old, new, new, -1, -1)
        handleMessages()
    }

    /** a tap after which the editor does not answer the keyboard's read of the text */
    private fun tapWithoutAnswer(position: Int) {
        ShadowInputMethodService.nullReadsLeft = 1000 // vibeboard: the slow retries fail too (a busy editor)
        setCursorPosition(position)
        ShadowInputMethodService.nullReadsLeft = 0
        assertEquals(-1, connection.expectedSelectionStart, "precondition: the keyboard does not know where the cursor is")
    }

    /** one Backspace; if the keyboard sent it as a key event (cursor unknown), the editor reports the move like a real one does */
    private fun backspaceAndReport() {
        val before = ShadowInputMethodService.selectionStart
        val unknown = connection.expectedSelectionStart < 0
        backspace()
        if (unknown && ShadowInputMethodService.selectionStart != before) editorMoved(before, ShadowInputMethodService.selectionStart)
    }

    private fun holdStep() {
        val before = ShadowInputMethodService.selectionStart
        val unknown = connection.expectedSelectionStart < 0
        backspaceRepeat()
        if (unknown && ShadowInputMethodService.selectionStart != before) editorMoved(before, ShadowInputMethodService.selectionStart)
    }

    @Test fun `the editor's next report of a cursor move to the left makes the cursor known again`() {
        setText("hello world")
        setCursorPosition(5)
        tapWithoutAnswer(11)
        backspaceAndReport()
        assertEquals("hello worl", text)
        assertEquals(10, connection.expectedSelectionStart)
    }

    @Test fun `backspacing into a word brings its suggestions back after a read the editor did not answer`() {
        setText("hello world ")
        setCursorPosition(5)
        tapWithoutAnswer(12)
        backspaceAndReport() // the space
        log.clear()
        backspaceAndReport() // into "world"
        assertEquals("hello worl", text)
        assertEquals("worl", composer.typedWord, "the word before the cursor is resumed")
        assertTrue(strip.isNotEmpty(), "suggestions are shown")
    }

    @Test fun `held Backspace deletes whole words after a read the editor did not answer`() {
        setText("one two three four")
        setCursorPosition(3)
        tapWithoutAnswer(18)
        backspaceAndReport()
        log.clear()
        repeat(40) { holdStep() }
        releaseBackspace()
        assertTrue(log.any { it.startsWith("deleteSurroundingText:") && it.removePrefix("deleteSurroundingText:").toInt() > 1 },
            "a word at a time, not one character at a time: $log")
    }

    @Test fun `one slow read costs the suggestions after Backspace for seconds, not ten minutes`() {
        setText("hello world ")
        ShadowInputMethodService.readDelayMs = 300 // the app or the phone is busy for a moment
        setCursorPosition(11)
        setCursorPosition(12)
        ShadowInputMethodService.readDelayMs = 0
        assertTrue(connection.hasSlowInputConnection(), "precondition: one slow read puts the keyboard in the slow mode")
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11))
        assertFalse(connection.hasSlowInputConnection())
        backspace() // the space
        backspace() // into "world"
        assertEquals("worl", composer.typedWord, "the word before the cursor is resumed")
        assertTrue(strip.isNotEmpty(), "suggestions are shown")
    }

    /** one key; the editor then reports its new selection and composing region, like a real one does */
    private fun keyAndReport(c: Char) {
        val before = ShadowInputMethodService.selectionStart
        key(c.code)
        val after = ShadowInputMethodService.selectionStart
        if (after != before) {
            latinIME.onUpdateSelection(before, before, after, after, ShadowInputMethodService.composingStart, ShadowInputMethodService.composingEnd)
            handleMessages()
        }
    }

    /** a tap into "the" (its suggestions come back, so the editor marks it as composing), then a tap at the end the editor does not answer */
    private fun tapIntoWordThenTapEndWithoutAnswer() {
        setText("leaving the city for two weeks ")
        setCursorPosition(9)
        assertEquals("the", ShadowInputMethodService.composingText, "precondition: the tapped word is the editor's composing region")
        tapWithoutAnswer(31)
    }

    @Test fun `a word typed after a tap the editor did not answer goes in at the tapped position and nothing else changes`() {
        tapIntoWordThenTapEndWithoutAnswer()
        "good".forEach { keyAndReport(it) }
        assertEquals("good", composer.typedWord, "typed as one word")
        keyAndReport(' ')
        assertEquals("leaving the city for two weeks good ", text)
        assertEquals(36, ShadowInputMethodService.selectionStart)
    }

    @Test fun `when the editor does not answer the next read either, the letters still go in at its cursor`() {
        tapIntoWordThenTapEndWithoutAnswer()
        ShadowInputMethodService.nullReadsLeft = 1 // the read at the first letter fails too
        "good ".forEach { keyAndReport(it) }
        ShadowInputMethodService.nullReadsLeft = 0
        assertEquals("leaving the city for two weeks good ", text)
    }

    @Test fun `no composing region stays and nothing is addressed by position while the cursor is unknown`() {
        tapIntoWordThenTapEndWithoutAnswer()
        assertEquals(-1, ShadowInputMethodService.composingStart, "the tapped word is no longer composing")
        log.clear()
        assertFalse(connection.setSelection(4, 4))
        connection.setComposingRegion(8, 11)
        assertEquals(31, ShadowInputMethodService.selectionStart)
        assertEquals(-1, ShadowInputMethodService.composingStart)
        assertFalse(log.contains("setComposingRegion"), "$log")
    }
}
