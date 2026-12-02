// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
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
/** Holding Backspace: plain deletion calls only from the first repeat to the release, then words (vb_hold_backspace_words). */
class VbHeldBackspaceTest : VbInputHarness() {
    @kotlin.test.BeforeTest fun backspaceDoesNotRevert() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
    }

    private val log get() = ShadowInputMethodService.callLog

    private fun dictionary() {
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000), word("help", 8000))
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000))
        FakeDictionary.typing["wrold"] = listOf(word("world", 10000), word("wold", 9000))
    }

    @Test fun `no composing calls between the first repeat and the release, across words and an autocorrected one`() {
        dictionary()
        typeAt("helo monady wrold ")
        val original = text
        assertEquals("helo monday wrold ", original)
        backspace() // the press itself is the stock single tap
        assertTrue("setComposingRegion" in log || "setComposingText" in log) // a tap resumes the word as always
        log.clear()
        repeat(30) {
            backspaceRepeat()
            assertTrue(original.startsWith(text), "text '$text' is not what is left of '$original'")
        }
        val during = log.toList()
        assertTrue(during.count { it == "finishComposingText" } <= 1, during.toString())
        assertTrue(during.all { it == "finishComposingText" || it.startsWith("deleteSurroundingText") }, during.toString())
        assertEquals("", text)
        releaseBackspace()
        assertEquals("", text)
    }

    @Test fun `a held Backspace takes the rest of a contraction in one word step`() {
        for (apostrophe in listOf("'", "’")) {
            setText("say don${apostrophe}t")
            backspace() // the press: the t
            assertEquals("say don$apostrophe", text)
            backspaceRepeat() // one word step: "don'" with its apostrophe, not the apostrophe alone
            assertEquals("say ", text, "apostrophe $apostrophe")
            releaseBackspace()
        }
    }

    @Test fun `character mode deletes exactly one character per repeat and resumes the word once after the release`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_HOLD_BACKSPACE_WORDS, false) }
        dictionary()
        typeAt("helo monady wrold ")
        val original = text
        backspace()
        log.clear()
        repeat(10) { backspaceRepeat() }
        assertEquals(original.dropLast(11), text) // "helo mo"
        assertEquals(10, log.count { it.startsWith("deleteSurroundingText") })
        assertFalse("setComposingText" in log || "setComposingRegion" in log)
        log.clear()
        releaseBackspace()
        assertEquals(1, log.count { it == "setComposingRegion" }, log.toString()) // the word at the cursor, once
        assertEquals("mo", composer.typedWord)
        assertEquals(original.dropLast(11), text)
    }

    @Test fun `the press deletes a character, the held key then one word per step at a steady pace, one deletion call per step`() {
        typeAt("alpha beta gamma delta ")
        backspace() // the press: a single tap, "alpha beta gamma delta"
        log.clear()
        val texts = (1..10).map { backspaceRepeat(); text }
        assertEquals("alpha beta gamma ", texts[0]) // the first repeat takes the word under the cursor, no character phase
        assertEquals("alpha beta gamma ", texts[2]) // key repeats 50 ms apart: a word every third repeat
        assertEquals("alpha beta ", texts[3])
        assertEquals("alpha ", texts[6])
        assertEquals("", texts[9])
        assertEquals(4, log.count { it.startsWith("deleteSurroundingText") }, log.toString())
        assertEquals(1, log.count { it == "finishComposingText" })
        assertFalse("setComposingText" in log || "setComposingRegion" in log)
        releaseBackspace()
    }

    @Test fun `punctuation is a step of its own, with the whitespace before it`() {
        setText("hello, world foo.bar/baz)")
        backspace() // the press: ")" goes
        assertEquals("hello, world foo.bar/baz", text)
        val texts = (1..9).map { backspaceRepeat(150); text }
        assertEquals(listOf("hello, world foo.bar/", "hello, world foo.bar", "hello, world foo.", "hello, world foo", "hello, world ", "hello, ",
            "hello", "", ""), texts)
        releaseBackspace()
    }

    @Test fun `punctuation, newlines and emoji before the cursor`() {
        val original = "hi there!\nok 😀 done. 👍🏽"
        setText(original)
        backspace()
        repeat(60) {
            backspaceRepeat()
            assertTrue(original.startsWith(text), "'$text'")
            assertFalse(text.lastOrNull()?.isHighSurrogate() == true, "cut an emoji")
        }
        assertEquals("", text)
        releaseBackspace()
    }

    @Test fun `word steps stop at the start of the field`() {
        setText("one two")
        backspace()
        repeat(30) { backspaceRepeat() }
        assertEquals("", text)
        assertEquals(0, ShadowInputMethodService.cursor)
        releaseBackspace()
    }

    @Test fun `the memory still works after a hold`() {
        dictionary()
        typeAt("helo wrold")
        backspace()
        repeat(2) { backspaceRepeat() }
        assertEquals("helo ", text)
        releaseBackspace()
        backspace() // a single tap: the space goes and the word comes back through the memory
        assertEquals("helo", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(listOf("helo", "helo", "hello", "hell", "help"), strip)
    }

    @Test fun `a single tap is the stock behaviour`() {
        dictionary()
        typeAt("helo ")
        log.clear()
        backspace()
        assertEquals("helo", text)
        assertTrue("setComposingRegion" in log, log.toString())
    }

    @Test fun `another key ends the hold even without a release`() {
        dictionary()
        typeAt("helo wrold ")
        backspace()
        repeat(3) { backspaceRepeat() }
        typeAt("x")
        log.clear()
        backspace()
        backspace()
        assertTrue("setComposingText" in log || "setComposingRegion" in log, log.toString())
    }
}
