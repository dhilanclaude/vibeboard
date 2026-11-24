// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.typing.LearnedCapitals
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.latin.FakeDictionary.whitelisted
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
/** Learned capitals (vb_learned_capitals): a form typed with Shift at least 3 times and in the (recent) majority comes out when the word is typed in lower case. */
class VbLearnedCapitalsTest : VbInputHarness() {
    @BeforeTest fun forgetEverything() { LearnedCapitals.model.clear() }

    /** [word] typed with Shift on its first letter in the middle of a sentence, [times] times; the text is left behind */
    private fun learnTitle(word: String, times: Int = 3) = repeat(times) { type("so "); typeShifted("$word ") }

    private fun typeAllCaps(word: String, element: KeyboardElement = KeyboardElement.ALPHABET_SHIFT_LOCKED) {
        FakeKeyboard.element = element
        type(word)
        FakeKeyboard.element = KeyboardElement.ALPHABET
        type(" ")
    }

    /** types "so <word> " in lower case and returns what the word came out as */
    private fun lowerResult(word: String): String {
        setText("")
        type("so $word ")
        return text.removePrefix("so ").trimEnd()
    }

    // ---------- learning ----------

    @Test fun `a capital typed with Shift three times is learned`() {
        learnTitle("john")
        assertEquals("John", LearnedCapitals.formFor("john"))
        assertEquals("John", lowerResult("john"))
        assertEquals("so John ", text)
    }

    @Test fun `one or two shifted uses are kept where typed but not learned`() {
        listOf(1, 2).forEach { n ->
            LearnedCapitals.model.clear()
            setText("")
            learnTitle("john", n)
            assertTrue(text.endsWith("so John "), "typed capital is kept: $text")
            assertNull(LearnedCapitals.formFor("john"), "after $n uses")
            assertEquals("john", lowerResult("john"), "after $n uses")
        }
    }

    @Test fun `the lower case majority wins back after lower case uses`() {
        learnTitle("john")
        assertEquals("John", lowerResult("john"))
        // an accepted correction is no lower case use: learned forms do not erase themselves
        repeat(5) { lowerResult("john") }
        assertEquals("John", lowerResult("john"))
        // the user restores the typed lower case word with a tap on it: an undone form counts as two lower case uses, so one restore is enough
        // (rule of the words typed both ways, docs/engine-decoder.md section 46)
        restoreByTap("john")
        assertNull(LearnedCapitals.formFor("john"))
        assertEquals("john", lowerResult("john"))
    }

    @Test fun `a restore with a tap on the typed word is a lower case use and is shown on the strip`() {
        learnTitle("john")
        setText("")
        type("so john")
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals(listOf("john", "John", "john"), strip.take(3)) // what was typed stays one tap away
        pick("john")
        assertTrue(text.startsWith("so john"), text)
        assertNull(LearnedCapitals.formFor("john")) // an undone form counts twice: the user types the word both ways now
    }

    private fun restoreByTap(word: String) {
        setText("")
        type("so $word")
        pick(word)
    }

    @Test fun `recent shifted uses weigh more than old lower case uses`() {
        learnTitle("john")
        restoreByTap("john"); restoreByTap("john")
        assertNull(LearnedCapitals.formFor("john"))
        learnTitle("john", 3)
        // John is the recent majority again, but the window holds lower case uses: typed both ways, so offered and not applied
        assertNull(LearnedCapitals.formFor("john"))
        assertEquals("John", LearnedCapitals.offeredFor("john"))
        assertEquals("john", lowerResult("john"))
        setText(""); type("so john")
        assertTrue("John" in strip, strip.toString())
    }

    @Test fun `a typed capital is never lowercased and a different form wins by majority`() {
        learnTitle("nasa")
        assertEquals("Nasa", LearnedCapitals.formFor("nasa"))
        repeat(4) { setText(""); type("so "); typeAllCaps("NASA") }
        assertEquals("NASA", LearnedCapitals.formFor("nasa"))
        assertEquals("NASA", lowerResult("nasa"))
        setText("")
        type("so "); typeShifted("nasa ")
        assertEquals("so Nasa ", text) // the user shifted a letter: kept as typed, not replaced by the learned form
    }

    @Test fun `all caps and mixed forms count anywhere, also at a sentence start`() {
        repeat(3) { type("ok. "); typeAllCaps("GPU") }
        assertEquals("GPU", LearnedCapitals.formFor("gpu"))
        assertEquals("GPU", lowerResult("gpu"))
        // iPhone: a capital inside the word
        repeat(3) { type("ok. "); FakeKeyboard.element = KeyboardElement.ALPHABET; type("i"); FakeKeyboard.element = KeyboardElement.ALPHABET_MANUAL_SHIFTED; type("P"); FakeKeyboard.element = KeyboardElement.ALPHABET; type("hone ") }
        assertEquals("iPhone", LearnedCapitals.formFor("iphone"))
    }

    // ---------- sentence starts ----------

    @Test fun `a title form at the start of a sentence is not evidence, shifted by the user or by the keyboard`() {
        repeat(3) { type("ok. "); typeShifted("thanks ") }       // Shift pressed by the user, after a period
        repeat(3) { setText(""); typeShifted("thanks ") }        // start of the field
        repeat(3) { setText("ok!\n"); typeShifted("thanks ") }  // start of a line
        assertNull(LearnedCapitals.formFor("thanks"))
        assertEquals("thanks", lowerResult("thanks"))
        assertEquals(0, LearnedCapitals.entryCount())
    }

    @Test fun `a capital that the keyboard put there is not evidence`() {
        latinIME.prefs().edit { putBoolean(helium314.keyboard.latin.settings.Settings.PREF_AUTO_CAP, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS) // every word starts with an automatic capital
        repeat(3) {
            type("so ")
            FakeKeyboard.element = KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED
            key('T'.code)
            FakeKeyboard.element = KeyboardElement.ALPHABET
            type("hanks ")
        }
        assertNull(LearnedCapitals.formFor("thanks"))
        assertEquals(0, LearnedCapitals.entryCount())
    }

    @Test fun `a name capitalised in the middle of a sentence is learned`() {
        learnTitle("john")
        assertEquals("John", LearnedCapitals.formFor("john"))
    }

    // ---------- caps lock and all caps fields ----------

    @Test fun `caps lock counts only all caps forms`() {
        repeat(3) { type("so "); FakeKeyboard.element = KeyboardElement.ALPHABET_SHIFT_LOCKED; type("Hello"); FakeKeyboard.element = KeyboardElement.ALPHABET; type(" ") }
        assertNull(LearnedCapitals.formFor("hello")) // mixed case under caps lock says nothing
        repeat(3) { type("so "); typeAllCaps("HELLO") }
        assertEquals("HELLO", LearnedCapitals.formFor("hello"))
    }

    @Test fun `a field that forces capitals is no evidence, Caps Lock of the user in a normal field is`() {
        latinIME.prefs().edit { putBoolean(helium314.keyboard.latin.settings.Settings.PREF_AUTO_CAP, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        assertTrue(inputLogic.getCurrentAutoCapsState(helium314.keyboard.latin.settings.Settings.getValues()) and android.text.TextUtils.CAP_MODE_CHARACTERS != 0)
        repeat(4) {
            type("so ")
            FakeKeyboard.element = KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED
            type("HELLO")
            FakeKeyboard.element = KeyboardElement.ALPHABET
            type(" ")
        }
        assertEquals(0, LearnedCapitals.entryCount())
        assertNull(LearnedCapitals.formFor("hello"))
        // the same word with Caps Lock switched on by the user, in a normal field
        setInputType(InputType.TYPE_CLASS_TEXT)
        repeat(3) { type("so "); typeAllCaps("HELLO") }
        assertEquals("HELLO", LearnedCapitals.formFor("hello"))
    }

    @Test fun `a single letter is never learned`() {
        repeat(5) { type("so "); typeShifted("a ") }
        assertEquals(0, LearnedCapitals.entryCount())
    }

    // ---------- what is shown and inserted ----------

    @Test fun `suggestions and predictions of a learned word come out in its form`() {
        learnTitle("john")
        setText("")
        FakeDictionary.typing["jo"] = listOf(word("john", 100), word("Joe", 90))
        type("jo")
        assertEquals(listOf("jo", "jo", "John", "joe"), strip)
        FakeDictionary.nextWord = listOf(word("john", 300), word("the", 280))
        type("e ")
        assertEquals(listOf("John", "the"), strip)
    }

    @Test fun `dictionary capitals are still not applied`() {
        learnTitle("john")
        FakeDictionary.defaultTyping = listOf(word("Paris", 1500000), word("Parish", 600000), word("Monday", 500000))
        setText("")
        type("paris monday ")
        assertEquals("paris monday ", text)
        assertEquals(1, LearnedCapitals.entryCount()) // john is the only word that was ever stored
    }

    @Test fun `autocorrection of a typo of a learned word is shown in the learned form`() {
        learnTitle("john")
        FakeDictionary.typing["jhon"] = listOf(word("john", 700000), word("joh", 100000))
        setText("")
        type("so jhon ")
        assertEquals("so John ", text)
    }

    // ---------- where nothing is learned ----------

    @Test fun `nothing is learned in a password field`() {
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        ).forEach {
            setInputType(it)
            learnTitle("john", 4)
        }
        assertEquals(0, LearnedCapitals.entryCount())
        setInputType(InputType.TYPE_CLASS_TEXT)
        assertEquals("john", lowerResult("john"))
    }

    @Test fun `nothing is learned in an incognito field or with the learning of the keyboard off`() {
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setText("")
        assertTrue(helium314.keyboard.latin.settings.Settings.getValues().mIncognitoModeEnabled)
        learnTitle("john", 4)
        assertEquals(0, LearnedCapitals.entryCount())

        ShadowInputMethodService.currentImeOptions = 0
        latinIME.prefs().edit { putBoolean(helium314.keyboard.latin.settings.Settings.PREF_KEY_USE_PERSONALIZED_DICTS, false) }
        setText("")
        learnTitle("john", 4)
        assertEquals(0, LearnedCapitals.entryCount())
    }

    @Test fun `a word that is left without being finished is no evidence`() {
        type("so "); typeShifted("john")
        setText(text) // the editor restarts: the word is committed as it is, nobody finished it
        repeat(2) { learnTitle("john", 1) }
        assertNull(LearnedCapitals.formFor("john"))
    }

    // ---------- switched off, and the rest of the typing ----------

    @Test fun `with the preference off nothing is learned and nothing is applied`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, false) }
        learnTitle("john", 4)
        assertEquals(0, LearnedCapitals.entryCount())
        assertEquals("john", lowerResult("john"))
        // what was learned before is not applied while it is off, and comes back when it is on again
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, true) }
        learnTitle("john")
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, false) }
        assertEquals("john", lowerResult("john"))
        FakeDictionary.typing["jo"] = listOf(word("john", 100))
        type("so jo")
        assertEquals(listOf("jo", "jo", "john"), strip)
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, true) }
        assertEquals("John", lowerResult("john"))
    }

    @Test fun `the standard line comes out as before, with learned capitals on and with some learned`() {
        FakeDictionary.typing["im"] = listOf(whitelisted("I'm"), word("in", 600000))
        FakeDictionary.typing["dont"] = listOf(whitelisted("don't"))
        val line = "i went to paris on monday.im sure its fine,dont worry "
        val expected = "I went to paris on monday. I'm sure its fine, don't worry "
        setText("")
        type(line)
        assertEquals(expected, text)
        learnTitle("john")
        setText("")
        type(line)
        assertEquals(expected, text)
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, false) }
        setText("")
        type(line)
        assertEquals(expected, text)
    }

    @Test fun `typed capitals and the automatic I are untouched`() {
        learnTitle("john")
        setText("")
        typeShifted("paris ")
        assertEquals("Paris ", text)
        type("i ")
        assertEquals("Paris I ", text)
        type("john ")
        assertEquals("Paris I John ", text)
    }
}
