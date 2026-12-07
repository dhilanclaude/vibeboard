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

/** One Backspace takes a whole emoji, whatever it is made of. */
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
class VbEmojiBackspaceTest : VbInputHarness() {
    private fun backspaceOver(tail: String) {
        setText("ab $tail")
        backspace()
        assertEquals("ab ", text, "one Backspace over ${tail.map { Integer.toHexString(it.code) }}")
    }

    @Test fun `text style emoji go with their variation selector`() {
        backspaceOver("☺︎") // smiley, text style
        backspaceOver("↔︎") // arrow, text style
        backspaceOver("©︎")
    }

    @Test fun `emoji of the panel go in one Backspace`() {
        backspaceOver("❤️") // red heart
        backspaceOver("1️⃣") // keycap
        backspaceOver("🇺🇸") // flag
        backspaceOver("👨‍👩‍👧‍👦") // family
        backspaceOver("👍🏽") // thumbs up, tone
        backspaceOver("🏴󠁧󠁢󠁥󠁮󠁧󠁿") // England
    }
}
