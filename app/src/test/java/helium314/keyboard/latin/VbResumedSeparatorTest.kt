// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import android.text.InputType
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
import kotlin.test.assertTrue

/**
 * A separator (Space, a mark, Enter) on a resumed word that was not edited leaves the word exactly as it is in the editor: the typed
 * string is only restored by tapping it. All tests run with Vibeboard's real defaults: Backspace does not revert, space after a pick
 * and immediate space after punctuation on.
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
class VbResumedSeparatorTest : VbInputHarness() {
    @kotlin.test.BeforeTest fun realDefaults() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_ACTION_NONE
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        FakeDictionary.typing["teh"] = listOf(word("the", 700000), word("tea", 500000), word("ten", 400000))
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000), word("help", 8000))
    }

    // the three ways to get an autocorrected, a picked word, and an autocorrected word followed by a mark, resumed and unedited
    private fun resumedAutocorrected() { typeAt("teh "); assertEquals("the ", text); backspace(); assertResumed("the", listOf("the", "teh", "tea", "ten")) }
    private fun resumedPicked() { typeAt("helo"); pick("hello"); assertEquals("hello ", text); backspace(); assertResumed("hello", listOf("hello", "helo", "hell", "help")) }
    private fun resumedAfterMark() { typeAt("teh,"); assertEquals("the, ", text); backspace(); backspace(); assertResumed("the", listOf("the", "teh", "tea", "ten")) }

    private fun assertResumed(committed: String, strip: List<String>) {
        assertEquals(committed, text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(strip, this.strip) // committed word in the middle, typed string on its left
    }

    // ---- Space

    @Test fun `Space keeps an autocorrected word`() { resumedAutocorrected(); type(" "); assertEquals("the ", text) }
    @Test fun `Space keeps a picked word`() { resumedPicked(); type(" "); assertEquals("hello ", text) }
    @Test fun `Space keeps the word after backspacing over mark and space`() { resumedAfterMark(); type(" "); assertEquals("the ", text) }

    // ---- punctuation (with the immediate space)

    @Test fun `a mark keeps an autocorrected word`() { resumedAutocorrected(); type(","); assertEquals("the, ", text) }
    @Test fun `a mark keeps a picked word`() { resumedPicked(); type("."); assertEquals("hello. ", text) }
    @Test fun `a mark keeps the word after backspacing over mark and space`() { resumedAfterMark(); type("!"); assertEquals("the! ", text) }
    @Test fun `a closing bracket keeps an autocorrected word`() { resumedAutocorrected(); type(")"); assertEquals("the) ", text) }

    // ---- Enter

    @Test fun `Enter keeps an autocorrected word`() { resumedAutocorrected(); type("\n"); assertEquals("the\n", text) }
    @Test fun `Enter keeps a picked word`() { resumedPicked(); type("\n"); assertEquals("hello\n", text) }
    @Test fun `Enter keeps the word after backspacing over mark and space`() { resumedAfterMark(); type("\n"); assertEquals("the\n", text) }

    // ---- the typed string comes back only by tapping it

    @Test fun `tapping the typed string restores it, with the pick space`() {
        resumedAutocorrected()
        pick("teh")
        assertEquals("teh ", text)
        setText("")
        resumedPicked()
        pick("helo")
        assertEquals("helo ", text)
    }

    @Test fun `tapping the word in the middle keeps it`() {
        resumedAutocorrected()
        pick("the")
        assertEquals("the ", text)
    }

    // ---- after an edit it is a normal word again

    @Test fun `after an edit autocorrection applies as for any word`() {
        FakeDictionary.typing["thh"] = listOf(word("tho", 700000), word("thy", 500000))
        resumedAutocorrected()
        backspace() // "th", the composing word is edited now
        type("h")
        assertEquals("thh", text)
        type(" ")
        assertEquals("tho ", text)
    }

    @Test fun `Space after the revert setting is on is HeliBoard's revert`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true) }
        typeAt("teh ")
        backspace() // the typed word is back at once
        assertEquals("teh", text)
        type(" ")
        assertEquals("teh ", text)
    }

    @Test fun `a word that was typed as it is stays as it is`() {
        typeAt("helo ")
        backspace()
        assertTrue(composer.isResumedFromMemory)
        type(" ")
        assertEquals("helo ", text)
        backspace()
        type(",")
        assertEquals("helo, ", text)
    }
}
