// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowInputMethodService.Companion.composingEnd
import helium314.keyboard.ShadowInputMethodService.Companion.composingStart
import helium314.keyboard.ShadowInputMethodService.Companion.selectionEnd
import helium314.keyboard.ShadowInputMethodService.Companion.selectionStart
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression review 4: an editor that restarts its input connection in the middle of a word (a rotation, a focus flicker, an app that restarts on every key) must not take the word's
 * composition and suggestions away (0.4.0 resumed the word at the restart): the letters the keyboard typed itself since the start of the word are the word in progress again, once the
 * editor has said where they are, and only when the text before the cursor is exactly them after a separator.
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
class VbReview4RestartTest : VbInputHarness() {
    @BeforeTest fun dictionary() {
        FakeDictionary.typing["helo"] = listOf(word("hello", 20000000))
        FakeDictionary.typing["hel"] = listOf(word("help", 5000000))
        FakeDictionary.valid["hello"] = 5000
    }

    /** a real restart: the input is finished first, then started again with restarting = true, same text and cursor, no composing span */
    private fun restartSameField() {
        latinIME.mHandler.onFinishInputView(false); latinIME.mHandler.onFinishInput()
        val t = ShadowInputMethodService.text
        val c = selectionStart
        ShadowInputMethodService.text = t
        selectionStart = c; selectionEnd = c
        composingStart = -1; composingEnd = -1
        ShadowInputMethodService.autocompleteStart = -1
        val ei = EditorInfo()
        ei.inputType = ShadowInputMethodService.currentInputType
        latinIME.mHandler.onStartInput(ei, true)
        latinIME.mHandler.onStartInputView(ei, true)
        handleMessages()
    }

    private val composingText get() = if (composingStart < 0 || composingEnd < 0) "" else text.substring(composingStart, composingEnd)

    @Test fun anEditorThatRestartsAfterEveryKeyKeepsTheWordComposingWithSuggestions() {
        setText("I said ")
        restartSameField()
        for (c in "hel") { key(c.code); restartSameField() }
        key('o'.code)
        assertEquals("helo", composingText, "the word typed across the restarts is composing")
        assertTrue("hello" in strip, "suggestions for the word: $strip")
    }

    @Test fun aRestartInTheMiddleOfAWordKeepsItComposing() {
        setText("")
        type("hel")
        handleMessages()
        restartSameField()
        assertTrue(composer.isComposingWord, "the word typed before the restart is the word in progress again")
        key('o'.code)
        assertEquals("helo", composingText)
        assertTrue("hello" in strip, "suggestions for the word: $strip")
    }

    @Test fun aWordThatStoodThereBeforeIsNotComposedOverByTheCarry() {
        // the word being typed and a different text at the cursor after the restart (the editor changed it): nothing is composed over text the keyboard did not type
        setText("")
        type("hel")
        handleMessages()
        ShadowInputMethodService.text = "xyz"; selectionStart = 3; selectionEnd = 3
        restartSameField()
        assertEquals("", composingText, "text that is not the typed word is left alone")
        assertEquals("xyz", text)
    }

    /** the first words after a restart behave like the same keys without one: Space correction, double Space, Backspace after an autocorrection, a period after a word */
    @Test fun theFirstWordAfterARestartBehavesLikeWithoutOne() {
        val keys = listOf("helo ", "helo  ", "helo \b", "helo.", "helo \b\b", "hello  ", "helo , hel", "hel \b\bo ")
        for (k in keys) {
            fun run(restart: Boolean): String {
                setText("I said ")
                if (restart) restartSameField()
                for (c in k) { if (c == '\b') key(-5) else key(c.code) }
                handleMessages()
                return "$text|$composingText"
            }
            val base = run(false)
            val after = run(true)
            assertEquals(base, after, "keys '${k.replace('\b', '<')}' after a restart")
        }
    }

    @Test fun aChatAppThatClearsItsFieldAndRestartsAfterSending() {
        setText("")
        type("helo ")
        val base = text
        setText("I said sent")
        restartSameField()
        ShadowInputMethodService.text = ""; selectionStart = 0; selectionEnd = 0
        restartSameField()
        type("helo ")
        assertEquals(base, text)
    }
}
