// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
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
/** Digits are word characters (vb_digits_in_words) and digit slips are corrected (vb_fix_digit_slips). */
class VbDigitsTest : VbInputHarness() {
    @kotlin.test.BeforeTest fun numberRowAndWords() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true) }
        listOf("the" to 5000, "what" to 4000, "yesterday" to 800, "it" to 3000, "is" to 3000, "in" to 3000, "up" to 1000, "on" to 2000,
            "end" to 900, "gro" to 50, "ye" to 20, "hot" to 500, "hoy" to 100, "rth" to 5).forEach { FakeDictionary.valid[it.first] = it.second }
    }

    private fun typed(input: String): String {
        setText("")
        type(input)
        return text
    }

    private fun check(expected: Map<String, String>, message: String = "") = expected.forEach { (input, result) -> assertEquals(result, typed(input), "$message typed '$input'") }

    // ---- digits compose

    @Test fun `a digit starts or continues the composing word`() {
        typeAt("5he")
        assertEquals("5he", composer.typedWord)
        setText("")
        typeAt("wha5")
        assertEquals("wha5", composer.typedWord)
        setText("")
        typeAt("h2o")
        assertEquals("h2o", composer.typedWord)
        setText("")
        typeAt("2023")
        assertEquals("2023", composer.typedWord)
    }

    @Test fun `with the setting off a digit does not start a word`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DIGITS_IN_WORDS, false) }
        typeAt("5he")
        assertEquals("he", composer.typedWord)
        assertEquals("5he ", typed("5he "))
    }

    @Test fun `a number is never autocorrected, but suggestions can be shown and tapped`() {
        FakeDictionary.typing["2023"] = listOf(FakeDictionary.word("2024", 10000000), FakeDictionary.word("2003", 9000000))
        typeAt("2023")
        assertTrue(!suggestedWords.willAutoCorrect)
        assertEquals("2023", strip.first())
        assertTrue("2024" in strip, strip.toString())
        type(" ")
        assertEquals("2023 ", text)
        setText("")
        typeAt("2023")
        pick("2024")
        assertEquals("2024 ", text)
        setText("")
        typeAt("2023.")
        assertEquals("2023.", text)
    }

    @Test fun `numbers are left as typed and not learned`() {
        setText("")
        VbShadowFacilitator.learnedWords.clear()
        check(mapOf(
            "2023 " to "2023 ", "3.14" to "3.14", "10.30" to "10.30", "2.0" to "2.0", "5,x" to "5,x", "100" to "100", "12:45 " to "12:45 ",
            "3.14 is pi" to "3.14 is pi",
        ))
        assertTrue(VbShadowFacilitator.learnedWords.none { it.all(Char::isDigit) }, VbShadowFacilitator.learnedWords.toString())
    }

    @Test fun `a word with a digit is a word for the memory and for the immediate space`() {
        FakeDictionary.typing["h2o"] = listOf(FakeDictionary.word("hoo", 10000), FakeDictionary.word("hao", 9000))
        check(mapOf("h2o." to "h2o. ", "mp3, x" to "mp3,  x"))
        typed("h2o ")
        backspace()
        assertEquals("h2o", text)
        assertTrue(composer.isResumedFromMemory)
    }

    // ---- digit slips

    @Test fun `a digit in front of, inside and at the end of a word is corrected`() {
        check(mapOf("5he " to "the ", "wha5 " to "what ", "yes5erday " to "yesterday ", "go 5he " to "go the ", "8t is" to "it is"))
        check(mapOf("5he." to "the. ", "wha5," to "what, ", "5HE " to "THE "))
    }

    @Test fun `the strip shows the correction in the middle and the typed token on the left, tapping the token undoes it`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) } // Vibeboard default: the word comes back with its strip
        typeAt("5he")
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals(listOf("5he", "the", "5he"), strip)
        type(" ")
        assertEquals("the ", text)
        backspace()
        assertEquals("the", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(listOf("the", "5he"), strip)
        pick("5he")
        assertEquals("5he ", text)
        setText("")
        typeAt("wha5")
        pick("wha5")
        assertEquals("wha5 ", text)
    }

    @Test fun `forms that are meant as typed stay`() {
        check(mapOf(
            "5th " to "5th ", "2nd " to "2nd ", "3d " to "3d ", "4k " to "4k ", "10s " to "10s ", "2x " to "2x ", "mp3 " to "mp3 ", "h2o " to "h2o ",
            "b12 " to "b12 ", "covid19 " to "covid19 ", "gr8 " to "gr8 ", "2day " to "2day ", "100 " to "100 ", "a1 " to "a1 ", "5 " to "5 ",
        ))
    }

    @Test fun `two letter results only for the listed words, several results only if the letter below is clearly the most frequent`() {
        check(mapOf("7p " to "up ", "9n " to "9n ", "6e " to "6e ", "8t " to "it "))
        check(mapOf("ho5 " to "hot "))
        FakeDictionary.valid["hoy"] = 500
        FakeDictionary.valid["hot"] = 500
        check(mapOf("ho5 " to "ho5 "))
    }

    @Test fun `only with the number row, only with the setting, never in URL, email and password fields`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_FIX_DIGIT_SLIPS, false) }
        check(mapOf("5he " to "5he ", "wha5 " to "wha5 "))
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_FIX_DIGIT_SLIPS, true); putBoolean(Settings.PREF_SHOW_NUMBER_ROW, false) }
        check(mapOf("5he " to "5he ", "wha5 " to "wha5 "))
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true) }
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        ).forEach {
            ShadowInputMethodService.text = ""
            setInputType(it)
            check(mapOf("5he " to "5he ", "wha5 " to "wha5 "), "inputType $it")
        }
        // but a URL field with a space in it is a search
        assertEquals("go the ", typed("go 5he "))
    }

    @Test fun `rule 3 and mixed capitals`() {
        check(mapOf("5He " to "5He ", "5hE " to "5hE "))
    }
}
