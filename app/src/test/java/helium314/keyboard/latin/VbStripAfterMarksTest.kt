// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The strip after punctuation: the mark and its automatic space are in, and nobody taps a Space after them, so the strip must be updated by the mark itself.
 * After a sentence end it shows the sentence starts, after a comma, colon, semicolon, closing bracket or quote the continuation; both must also hold when the mark
 * came with the swapped space of a picked suggestion.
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
class VbStripAfterMarksTest : VbInputHarness() {
    private fun predicts(input: String, expectedText: String) {
        setText("")
        FakeDictionary.nextWord = listOf(word("paris", 300), word("the", 280))
        type(input)
        assertEquals(expectedText, text, "text after '$input'")
        assertEquals(listOf("paris", "the"), strip, "strip after '$input'")
    }

    @Test fun `after a sentence end the strip shows predictions without a typed space`() {
        for (m in listOf(".", "!", "?")) predicts("we met at the station$m", "we met at the station$m ")
    }

    @Test fun `after a comma, colon or semicolon the strip shows predictions without a typed space`() {
        for (m in listOf(",", ":", ";")) predicts("we met at the station$m", "we met at the station$m ")
    }

    @Test fun `after a closing bracket the strip shows predictions`() {
        predicts("we met (at the station)", "we met (at the station) ")
    }

    @Test fun `after the typed space too`() {
        for (m in listOf(",", ".", ";")) {
            setText(""); FakeDictionary.nextWord = listOf(word("paris", 300), word("the", 280))
            type("we met at the station$m ")
            assertEquals(listOf("paris", "the"), strip, "strip after '$m '")
        }
    }

    @Test fun `after a picked suggestion and a mark that takes its space`() {
        for (m in listOf(",", ".", ";")) {
            setText("")
            FakeDictionary.defaultTyping = listOf(word("station", 900000), word("stations", 600000))
            FakeDictionary.nextWord = listOf(word("paris", 300), word("the", 280))
            type("stati")
            pick("station")
            type(m)
            assertTrue(text.startsWith("station$m"), "text '$text'")
            assertEquals(listOf("paris", "the"), strip, "strip after a pick and '$m'")
        }
    }

    @Test fun `after a double space turned into a period the strip shows sentence-start predictions`() {
        latinIME.prefs().edit().putBoolean(helium314.keyboard.latin.settings.Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true).commit()
        setText("")
        FakeDictionary.nextWord = listOf(word("paris", 300), word("the", 280))
        type("we met at the station  ")
        assertTrue(text.startsWith("we met at the station. "), "text '$text'")
        assertEquals(listOf("paris", "the"), strip)
    }
}
