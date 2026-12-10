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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The side effect of the Firefox fix ("after an input restart of the same field no word is resumed until a character is typed"): in an ORDINARY field the first word typed after a restart
 * must still compose, show suggestions and autocorrect exactly as without a restart; only the resume over text that already stood there is skipped, and the composition then starts fresh at
 * the cursor. (The trace of an address bar showed every letter after the rule going through commitText; this pins what an ordinary field does.)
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
class VbRestartComposeTest : VbInputHarness() {
    @BeforeTest fun dictionary() {
        FakeDictionary.typing["helo"] = listOf(word("hello", 20000000))
        FakeDictionary.typing["hel"] = listOf(word("help", 5000000))
        FakeDictionary.valid["hello"] = 5000
    }

    /** the editor restarts its connection to the same field (a tap, a focus change): same text, same cursor, no composing span, input restarted with restarting = true */
    private fun restartSameField(newText: String, cursor: Int, completionStart: Int = -1) {
        ShadowInputMethodService.text = newText
        selectionStart = cursor; selectionEnd = cursor
        composingStart = -1; composingEnd = -1
        ShadowInputMethodService.autocompleteStart = completionStart
        val ei = EditorInfo()
        ei.inputType = ShadowInputMethodService.currentInputType
        latinIME.mHandler.onStartInput(ei, true)
        latinIME.mHandler.onStartInputView(ei, true)
        handleMessages()
    }

    private val composingText get() = if (composingStart < 0 || composingEnd < 0) "" else text.substring(composingStart, composingEnd)

    @Test fun theFirstWordAfterARestartComposesAndShowsSuggestions() {
        setText("I said ")
        restartSameField("I said ", 7)
        assertFalse(composer.isComposingWord, "nothing resumed: the cursor is after a space")
        key('h'.code)
        assertTrue(composer.isComposingWord, "the first letter starts a composition")
        assertEquals("h", composingText)
        type("el")
        assertEquals("hel", composingText, "every letter extends the composition")
        assertTrue(composer.isComposingWord)
        assertTrue("help" in strip, "suggestions for the word being typed: $strip")
    }

    @Test fun theFirstWordAfterARestartIsAutocorrectedLikeWithoutARestart() {
        setText("I said ")
        type("helo ")
        val withoutRestart = text
        assertEquals("I said hello ", withoutRestart, "the baseline autocorrects")

        setText("I said ")
        restartSameField("I said ", 7)
        type("helo")
        assertEquals("helo", composingText)
        assertTrue(suggestedWords.willAutoCorrect, "autocorrection is armed: $strip")
        type(" ")
        assertEquals(withoutRestart, text)
    }

    @Test fun aLetterNextToAnExistingWordIsCommittedAndTheWordStaysUncomposed() {
        // the end of a word that stood there before the restart: only the resume is skipped, nothing is composed over text the keyboard did not type (the run does not start at a word boundary)
        setText("hello")
        assertTrue(composer.isComposingWord, "without a restart the word at the cursor is resumed")
        restartSameField("hello", 5)
        assertFalse(composer.isComposingWord, "after a restart it is not")
        key('s'.code)
        assertEquals("hellos", text, "nothing was deleted or re-sent")
        handleMessages()
        assertEquals("", composingText, "a continuation of an old word is not composed over")
        type(" ")
        assertEquals("hellos ", text)
    }

    private val uriType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI

    /**
     * Replay of the owner's trace (firefox-trace-2026-12-10c): an address bar, a tap accepted the highlighted segment and restarted the input, the editor reports the cursor after its highlight;
     * the next letter must go in with commitText (the editor then replaces its highlight), and from then on the letters typed since the restart are composed over our own run: suggestions and
     * autocorrection work for the word, as in an ordinary field.
     */
    @Test fun afterTheTapRestartTheLetterReplacesTheHighlightAndTheWordComposesFromThereOn() {
        FakeDictionary.typing["xy"] = listOf(word("xylophone", 5000000))
        setInputType(uriType)
        setText("en.wiktionary.org/wiki/something")
        restartSameField("en.wiktionary.org/wiki/something", 32, completionStart = 23)
        assertFalse(composer.isComposingWord, "nothing resumed over the editor's own text")
        ShadowInputMethodService.callLog.clear()
        key('x'.code)
        assertEquals("en.wiktionary.org/wiki/x", text, "the letter replaced the highlighted segment")
        assertTrue("commitText" in ShadowInputMethodService.callLog || "commitCodePoint" in ShadowInputMethodService.callLog || ShadowInputMethodService.callLog.none { it == "setComposingText" },
            "the first letter was committed, not composed: ${ShadowInputMethodService.callLog}")
        latinIME.onUpdateSelection(23, 23, 24, 24, -1, -1)   // the editor reports the letter: from 23 (where its highlight began) to 24; our own belief is still 33
        handleMessages()
        assertTrue(composer.isComposingWord, "the editor reported where the letter landed: the run is the word in progress")
        assertEquals("x", composer.typedWord)
        assertEquals(23, composingStart, "the composing region is exactly our run")
        assertEquals(24, composingEnd)
        assertEquals("en.wiktionary.org/wiki/", text.substring(0, 23), "earlier text is untouched")
        key('y'.code)
        assertEquals("en.wiktionary.org/wiki/xy", text)
        assertEquals("xy", composingText)
        assertTrue("xylophone" in strip, "suggestions for the word: $strip")
    }

    @Test fun anOrdinaryFieldNextToATextAfterTheCursorComposesItsOwnRun() {
        FakeDictionary.typing["xy"] = listOf(word("xylophone", 5000000))
        setText("say ")
        restartSameField("say ", 4)
        type("xy")
        handleMessages()
        assertEquals("xy", composingText)
        assertTrue("xylophone" in strip, "$strip")
    }

    @Test fun theNextWordAfterTheFirstOneComposesToo() {
        setText("")
        restartSameField("", 0)
        type("helo ")
        assertEquals("hello ", text)
        type("hel")
        assertEquals("hel", composingText)
        assertTrue("help" in strip, "suggestions for the second word: $strip")
    }

    @Test fun anotherRestartStartsTheRuleAgain() {
        setText("hello")
        restartSameField("hello", 5)
        key('s'.code)
        restartSameField("hellos", 6)
        assertFalse(composer.isComposingWord, "a second restart again resumes nothing")
        type(" ")
        key('h'.code)
        assertTrue(composer.isComposingWord)
    }
}
