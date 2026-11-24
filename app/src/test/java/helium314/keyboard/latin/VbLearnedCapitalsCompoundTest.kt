// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.typing.LearnedCapitals
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The learned capitals apply to the sides of a hyphen compound, in both modes (HeliBoard acting, decoder acting). Made-up words. */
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
class VbLearnedCapitalsCompoundTest : VbInputHarness() {
    @BeforeTest fun forgetEverything() { LearnedCapitals.model.clear() }

    private fun learnAllCaps(word: String, times: Int = 3) = repeat(times) {
        setText(""); type("so ")
        FakeKeyboard.element = KeyboardElement.ALPHABET_SHIFT_LOCKED; type(word)
        FakeKeyboard.element = KeyboardElement.ALPHABET; type(" ")
    }

    private fun lowerResult(word: String): String { setText(""); type("so $word "); return text.removePrefix("so ").trimEnd() }

    @Test fun `a learned side comes out in capitals with HeliBoard acting`() {
        learnAllCaps("ZKQ")
        assertEquals("ZKQ-based", lowerResult("zkq-based"))
        assertEquals("non-ZKQ", lowerResult("non-zkq"))
        assertEquals("ZKQ-to-ZKQ", lowerResult("zkq-to-zkq"))
        assertEquals("plain-words", lowerResult("plain-words"))   // nothing learned there
    }

    @Test fun `and with the decoder acting`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true) }
        learnAllCaps("ZKQ")
        assertEquals("ZKQ-based", lowerResult("zkq-based"))
        assertEquals("non-ZKQ", lowerResult("non-zkq"))
    }

    @Test fun `a restore through the strip keeps the typed compound and counts as a lower case use`() {
        learnAllCaps("ZKQ")
        setText(""); type("so zkq-based")
        assertTrue(suggestedWords.willAutoCorrect)
        assertTrue("ZKQ-based" in strip && "zkq-based" in strip, strip.toString())   // the typed string stays one tap away
        pick("zkq-based")
        assertTrue(text.startsWith("so zkq-based"), text)
        assertEquals("zkq-based", lowerResult("zkq-based"), "typed both ways now: not applied again")
    }

    @Test fun `a compound typed with its own capitals is kept as typed`() {
        learnAllCaps("ZKQ")
        setText(""); type("so "); typeShifted("zkq-based ")
        assertEquals("so Zkq-based ", text)
    }
}
