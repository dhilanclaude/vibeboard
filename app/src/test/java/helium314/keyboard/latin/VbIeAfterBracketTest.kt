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
 * Review of the abbreviation fix for URL detection: "i.e." keeps its small i, and the other abbreviations and sentence ends come out the same with URL
 * detection on and off, also right after an opening bracket or quote ("(i.e. this)", "\"i.e. ...\""), where the token holds more than "I.e".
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
class VbIeAfterBracketTest : VbInputHarness() {
    private fun typed(input: String, urlDetection: Boolean): String {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, urlDetection) }
        setText("")
        type(input)
        return text
    }

    @Test fun `i dot e dot keeps its small i after an opening bracket or quote, with URL detection on`() {
        for (input in listOf("(i.e. this)", "\"i.e. this\"", "[i.e. this]", "he (i.e. she) said", "(i.e. this) and (e.g. that)")) {
            assertEquals(typed(input, false), typed(input, true), "url detection on: $input")
        }
    }

    @Test fun `ordinary sentences and abbreviations come out the same with URL detection on and off`() {
        val inputs = listOf(
            "I live in the U.S. We like it", "Meet at 5 p.m. Then go", "Use fruit e.g apples", "I like plan B. Then we go", "ok.thanks", "It costs 3.5 dollars",
            "Email john@example.com now", "hi @john_smith how are you", "use #my_tag and more", "the https protocol is secure", "the http protocol", "i.e., this", "e.g., this",
            "U.S., Canada", "at 5:30 p.m., we", "x.y.z is", "the U.S.-based firm", "100 m.p.h. fast", "see i.e. this", "see https://a.b/c?d=e. Then", "a.k.a. Bob",
            "so do i. then", "#1 fan", "# heading", "@ home", "Hello @",
        )
        for (input in inputs) assertEquals(typed(input, false), typed(input, true), "url detection on: $input")
    }
}
