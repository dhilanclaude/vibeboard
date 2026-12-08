// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.settings.oldDefaults
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.typing.TextReplacements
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
import kotlin.test.assertTrue

/**
 * The space after . , ; : ! ? is inserted at once (vb_autospace_immediate): the same automatic (WEAK) space as after a tapped suggestion.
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
open class VbAutospaceImmediateTest : VbInputHarness() {
    private fun typed(input: String): String {
        setText("")
        type(input)
        return text
    }

    private fun check(expected: Map<String, String>, message: String = "") =
        expected.forEach { (input, result) -> assertEquals(result, typed(input), "$message typed '$input'") }

    @Test fun `on by default`() {
        latinIME.prefs().edit { clear(); oldDefaults() }
        assertTrue(Settings.getValues().mVbTyping.autospaceImmediate)
    }

    @Test fun `marks after a word get their space at once`() {
        check(mapOf(
            "word," to "word, ", "word." to "word. ", "word;" to "word; ", "word:" to "word: ", "word!" to "word! ", "word?" to "word? ",
        ))
    }

    @Test fun `closing brackets get the space at once, opening quotes and currency signs none`() {
        check(mapOf(
            "word)" to "word) ", "word]" to "word] ", "word}" to "word} ", "word\"" to "word\"", "word$" to "word$",
            "(hi)there" to "(hi) there", "word)x" to "word) x",
        ))
    }

    @Test fun `the next letter or digit just follows, and a typed space is a real second space`() {
        check(mapOf(
            "word,x" to "word, x", "word.5" to "word. 5", "word, x" to "word,  x", "word. Next" to "word.  Next",
        ))
    }

    @Test fun `a mark right after the automatic space goes against the previous mark`() {
        check(mapOf(
            "word.." to "word.. ", "word..." to "word... ", "word!?" to "word!? ", "word?!" to "word?! ", "word.," to "word., ",
            "word.)" to "word.) ", "word,]" to "word,] ", "word:)" to "word:) ",
        ))
        // after the removed space the next word still gets its space
        check(mapOf("word...x" to "word... x", "word.)x" to "word.) x"))
    }

    @Test fun `a quote after the automatic space closes the quotation, or opens one`() {
        check(mapOf(
            "He said \"hi," to "He said \"hi, ", "He said \"hi.\"" to "He said \"hi.\" ",
            "He said,\"hi" to "He said, \"hi",
        ))
    }

    @Test fun `nothing changes after digits or when the mark does not follow a word`() {
        check(mapOf(
            "3.14" to "3.14", "10.30" to "10.30", "2.0" to "2.0", "5,x" to "5,x",
            "hi :)" to "hi:) ", ":)" to ":)", ".5" to ".5",
        ))
    }

    @Test fun `the exception switches apply to the immediate space, all four combinations`() {
        listOf(true, false).forEach { skipSingleLetter ->
            listOf(true, false).forEach { keepDomains ->
                latinIME.prefs().edit {
                    putBoolean(VbTypingSettings.PREF_AUTOSPACE_SKIP_SINGLE_LETTER, skipSingleLetter)
                    putBoolean(VbTypingSettings.PREF_AUTOSPACE_KEEP_DOMAINS, keepDomains)
                }
                check(mapOf(
                    "e.g." to if (skipSingleLetter) "e.g." else "e. g. ",
                    "a.m. x" to if (skipSingleLetter) "a.m. x" else "a. m.  x",
                    "J.R.R." to if (skipSingleLetter) "J.R.R." else "J. R. R. ",
                    "google.com " to if (keepDomains) "google.com " else "google. com ",
                    "google.org," to if (keepDomains) "google.org, " else "google. org, ",
                    "google.com." to if (keepDomains) "google.com. " else "google. com. ",
                    "hello." to "hello. ", "hello,x" to "hello, x", "file.txt " to "file. txt ",
                ), "skipSingleLetter=$skipSingleLetter keepDomains=$keepDomains")
            }
        }
    }

    @Test fun `Backspace deletes the space, the next Backspace the mark, then the word is resumed from the memory`() {
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000))
        typeAt("helo,")
        assertEquals("helo, ", text)
        backspace()
        assertEquals("helo,", text)
        backspace()
        assertEquals("helo", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(listOf("helo", "helo", "hello", "hell"), strip)
    }

    @Test fun `Enter takes the automatic space away`() {
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_ACTION_NONE
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        type("word.")
        assertEquals("word. ", text)
        type("\n")
        assertEquals("word.\n", text)
    }

    @Test fun `autocorrection of the word at the mark, automatic I and text replacements keep working`() {
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000))
        TextReplacements.publish("en", mapOf("omw" to "On my way"))
        check(mapOf(
            "monady," to "monday, ", "i," to "I, ", "i'm." to "I'm. ", "omw!" to "On my way! ", "omw. x" to "On my way.  x",
        ))
    }

    @Test fun `a pick and a mark`() {
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000))
        typeAt("helo")
        pick("hello")
        type(",")
        assertEquals("hello, ", text)
        type("x")
        assertEquals("hello, x", text)
        setText("")
        typeAt("helo")
        pick("hello")
        type(")")
        assertEquals("hello) ", text) // the space follows at once
    }

    @Test fun `double space after a word still makes a period`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true) }
        check(mapOf("hello  " to "hello. "))
    }

    @Test fun `never in URL and email fields`() {
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        ).forEach {
            ShadowInputMethodService.text = ""
            setInputType(it)
            check(mapOf("hello." to "hello.", "hello,world" to "hello,world", "google.com " to "google.com "), "inputType $it")
        }
    }

    @Test fun `switched off it is the deferred phantom space`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOSPACE_IMMEDIATE, false) }
        check(mapOf("word," to "word,", "word,x" to "word, x", "word.." to "word..", "word.)" to "word.)", "word!?" to "word!?"))
        // and the autospace after punctuation switch off means no space at all
        latinIME.prefs().edit {
            putBoolean(VbTypingSettings.PREF_AUTOSPACE_IMMEDIATE, true)
            putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, false)
        }
        check(mapOf("word," to "word,", "word,x" to "word,x"))
    }
}
