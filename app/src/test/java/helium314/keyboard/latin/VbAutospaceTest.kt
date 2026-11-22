// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * HeliBoard's "autospace after punctuation" (Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, InputLogic.handleSeparatorEvent).
 * The space is not typed at the mark: the mark puts the input into the phantom space state, and the space is inserted
 * when the next letter or digit is typed. These tests pin the edge cases as they are; Vibeboard only changes the default.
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
class VbAutospaceTest : VbInputHarness() {
    // these tables describe the deferred (phantom) space, see VbAutospaceImmediateTest for the immediate one
    @kotlin.test.BeforeTest fun deferredSpace() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOSPACE_IMMEDIATE, false) }
    }

    private fun typed(input: String): String {
        setText("")
        type(input)
        return text
    }

    private fun check(expected: Map<String, String>, message: String = "") = expected.forEach { (input, result) -> assertEquals(result, typed(input), "$message typed '$input'") }

    @Test fun `on by default`() {
        latinIME.prefs().edit { clear() }
        assertEquals(true, Settings.getValues().mAutospaceAfterPunctuation)
    }

    @Test fun `marks that get a space after them when a letter or digit follows`() {
        check(mapOf(
            "hello.world" to "hello. world", "hello,world" to "hello, world", "hello;x" to "hello; x", "hello:x" to "hello: x",
            "hello!x" to "hello! x", "hello?x" to "hello? x", "(hi)there" to "(hi) there", "hello]x" to "hello] x",
            "hello.5" to "hello. 5", "hello...world" to "hello... world",
        ))
    }

    @Test fun `no space is typed at the mark itself, and a typed space is not doubled`() {
        check(mapOf("hello." to "hello.", "...)" to "...)", "hi) there" to "hi) there", "hello. world" to "hello. world", "hello .x" to "hello .x"))
    }

    @Test fun `numbers are left alone, because digits are not composed as a word`() {
        check(mapOf("3.14" to "3.14", "10.30" to "10.30", "5.x" to "5.x", "5,x" to "5,x"))
    }

    @Test fun `stock behaviour without the exceptions splits abbreviations and domains`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOSPACE_SKIP_SINGLE_LETTER, false) }
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOSPACE_KEEP_DOMAINS, false) }
        check(mapOf("e.g." to "e. g.", "e.g. x" to "e. g. x", "google.com " to "google. com ", "a.b.c" to "a. b. c", "J.R.R." to "J. R. R."))
        // an email address is not split in a text field because of the @
        check(mapOf("x@y.com" to "x@y.com"))
    }

    @Test fun `no space after a period that follows a single letter word`() {
        check(mapOf(
            "e.g." to "e.g.", "e.g. x" to "e.g. x", "J.R.R. Tolkien" to "J.R.R. Tolkien", "U.S.A." to "U.S.A.", "a.b.c" to "a.b.c",
            "i.e. x" to "I.e. x", // automatic I turns the i into I
            "a.com " to "a.com ",
        ))
        // words of more than one letter still get the space
        check(mapOf("hello.world" to "hello. world", "ab.c" to "ab. c"))
    }

    @Test fun `a domain ending after the automatic space after a period is joined again`() {
        check(mapOf(
            "google.com " to "google.com ", "google.org x" to "google.org x", "google.net," to "google.net,", "google.edu/" to "google.edu/",
            "google.gov " to "google.gov ", "google.io " to "google.io ", "Google.COM " to "Google.COM ", "google.Com " to "google.Com ",
            "google.com." to "google.com.", "my-site.com " to "my-site.com ",
        ))
        // after the period of a word followed by "x": the next word starts normally
        check(mapOf("google.com x" to "google.com x", "google.com,x" to "google.com, x"))
    }

    @Test fun `the two exceptions work independently, all four combinations`() {
        listOf(true, false).forEach { skipSingleLetter ->
            listOf(true, false).forEach { keepDomains ->
                latinIME.prefs().edit {
                    putBoolean(VbTypingSettings.PREF_AUTOSPACE_SKIP_SINGLE_LETTER, skipSingleLetter)
                    putBoolean(VbTypingSettings.PREF_AUTOSPACE_KEEP_DOMAINS, keepDomains)
                }
                check(mapOf(
                    "e.g. x" to if (skipSingleLetter) "e.g. x" else "e. g. x",
                    "J.R.R. x" to if (skipSingleLetter) "J.R.R. x" else "J. R. R. x",
                    "google.com " to if (keepDomains) "google.com " else "google. com ",
                    "google.io," to if (keepDomains) "google.io," else "google. io,",
                    "hello.world " to "hello. world ", // never affected
                ), "skipSingleLetter=$skipSingleLetter keepDomains=$keepDomains")
            }
        }
    }

    @Test fun `nothing else is joined`() {
        check(mapOf(
            "file.txt " to "file. txt ", "hello.world " to "hello. world ", "google.comx " to "google. comx ", "google.co " to "google. co ",
            "www.google.com " to "www.google.com ", // no space is inserted after www. because that looks like a URL
            "end. com " to "end. com ", // a space typed by hand is not automatic
            "google.com" to "google. com", // joined when the word is committed
        ))
    }

    @Test fun `after a closing quote`() {
        check(mapOf("hello\"world\"x" to "hello\"world\" x", "say \"hi\"there" to "say \"hi\" there"))
    }

    @Test fun `URL and email fields never get spaces`() {
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        ).forEach {
            ShadowInputMethodService.text = ""
            setInputType(it)
            check(mapOf("hello.world" to "hello.world", "google.com" to "google.com", "hello,x" to "hello,x", "hello.5" to "hello.5"))
        }
    }

    @Test fun `backspace removes what is there, the inserted space is a normal character`() {
        setText("")
        type("hello.")
        backspace() // the pending space is dropped with the mark
        assertEquals("hello", text)
        type("x")
        assertEquals("hellox", text)
        setText("")
        type("hello.w")
        assertEquals("hello. w", text)
        backspace()
        assertEquals("hello. ", text)
        backspace()
        assertEquals("hello.", text)
        backspace()
        assertEquals("hello", text)
    }

    @Test fun `switched off nothing is inserted`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, false) }
        check(mapOf("hello.world" to "hello.world", "hello,world" to "hello,world", "e.g." to "e.g.", "google.com" to "google.com"))
    }
}
