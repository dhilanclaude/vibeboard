// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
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
 * A tap into existing text while the editor does not answer the keyboard's read (a busy app): the cursor is unknown, no suggestions are shown and Backspace
 * is a plain key event. The read is tried again (slowly, and on key presses with a growing pause) and the word at the cursor is resumed when it works,
 * without the user having to type a letter first.
 */
class VbCursorRetryTest : VbInputHarness() {
    private val connection get() = inputLogic.mConnection

    @kotlin.test.BeforeTest fun dictionary() {
        FakeDictionary.typing["big"] = listOf(word("big", 10000), word("bit", 9000))
        FakeDictionary.typing["bi"] = listOf(word("big", 10000), word("bit", 9000))
    }

    @Test fun `a tap while the editor does not answer is read again later and the word is resumed by itself`() {
        setText("hello big world")
        ShadowInputMethodService.nullReadsLeft = 1000
        setCursorPosition(9)
        assertEquals(-1, connection.expectedSelectionStart, "precondition: the read failed, the cursor is unknown")
        assertTrue(!composer.isComposingWord)
        ShadowInputMethodService.nullReadsLeft = 0 // the app is responsive again
        handleMessages() // the retries (delayed messages)
        assertEquals(9, connection.expectedSelectionStart, "the cursor is known again without a key press")
        assertTrue(composer.isComposingWord, "the word at the cursor is resumed")
        assertEquals("big", composer.typedWord)
    }

    @Test fun `a held backspace goes over to deleting words when the editor answers again`() {
        setText("hello big world")
        ShadowInputMethodService.nullReadsLeft = 1000
        setCursorPosition(9)
        assertEquals(-1, connection.expectedSelectionStart)
        backspace() // the editor still does not answer: a plain key event, one character
        assertEquals("hello bi world", text)
        ShadowInputMethodService.nullReadsLeft = 0
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(5000))
        repeat(8) { backspaceRepeat(100) }
        assertTrue(connection.expectedSelectionStart >= 0, "known again during the hold")
        assertTrue(text.length < "hello bi world".length - 3, "words go, not one character per step: '$text'")
    }
}
