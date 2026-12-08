// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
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

/** A URL scheme typed in full is not corrected to the nearest word: "https://" stayed "http://" in a message (the dictionary knows "http", not "https"). */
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
class VbTypedSchemeTest : VbInputHarness() {
    private fun typed(input: String): String {
        setText("")
        type(input)
        return text
    }

    @Test fun `a scheme typed in full is kept, with URL detection on and off`() {
        FakeDictionary.typing["https"] = listOf(word("http", 700000), word("hits", 500000))
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000))
        for (urlDetection in listOf(false, true)) {
            latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, urlDetection) }
            assertEquals("see https://example.com/a now ", typed("see https://example.com/a now "), "url detection $urlDetection")
            assertEquals("the https protocol ", typed("the https protocol "), "url detection $urlDetection, a word")
            assertEquals("monday ", typed("monady "), "control: a typo is still corrected, url detection $urlDetection")
        }
    }
}
