// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/** The immediate automatic space after punctuation is skipped when a space or tab follows the cursor, but not for a line break. */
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
class VbAutospaceNextCharTest : VbInputHarness() {
    private fun typedBefore(after: String, input: String): String {
        setText(after); setCursorPosition(0); type(input); return text
    }

    @Test fun `end of a line followed by a newline and more text - the space comes at once`() {
        assertEquals("hi. \nBest regards", typedBefore("\nBest regards", "hi."))
        assertEquals("hi, \nBest", typedBefore("\nBest", "hi,"))
    }

    @Test fun `next character is a space - no second space`() {
        assertEquals("hi. next", typedBefore(" next", "hi."))
    }

    @Test fun `next character is a tab - no extra space`() {
        assertEquals("hi.\tnext", typedBefore("\tnext", "hi."))
    }
}
