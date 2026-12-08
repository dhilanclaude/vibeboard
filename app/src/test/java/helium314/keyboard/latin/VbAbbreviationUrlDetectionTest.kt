// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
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

/**
 * Abbreviations typed with "URL detection" on. With it on, a letter typed right after a period restarts the word from the start of the token,
 * so the word before the next period is "e.g", not "g": the exceptions to the automatic space after a period ("e.g.", "U.S.A.", "a.m.") and the
 * rule that "i.e." keeps its small i did not find the single letter and gave "e.g. ", "U.S. A." and "I.e.".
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
class VbAbbreviationUrlDetectionTest : VbInputHarness() {
    private fun typed(input: String, urlDetection: Boolean): String {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, urlDetection) }
        setText("")
        type(input)
        return text
    }

    private val abbreviations = listOf(
        "e.g." to "e.g.", "e.g. x" to "e.g. x", "J.R.R. Tolkien" to "J.R.R. Tolkien", "U.S.A." to "U.S.A.", "a.m. x" to "a.m. x",
        "i.e." to "i.e.", "i.e. the" to "i.e. the", "so do i." to "so do I.", "so i.e. the" to "so i.e. the",
    )

    @Test fun `abbreviations come out the same with URL detection on and off`() {
        for ((input, result) in abbreviations) {
            assertEquals(result, typed(input, false), "off: $input")
            assertEquals(result, typed(input, true), "on: $input")
        }
    }

    @Test fun `with URL detection on, a domain still keeps its ending and a sentence still gets its space`() {
        for (urlDetection in listOf(false, true)) {
            assertEquals("google.com ", typed("google.com ", urlDetection), "domain, url detection $urlDetection")
            assertEquals("hello. world", typed("hello.world", urlDetection), "sentence, url detection $urlDetection")
            assertEquals("see www.example.com now", typed("see www.example.com now", urlDetection), "address, url detection $urlDetection")
        }
    }
}
