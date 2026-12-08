// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.collect.UnknownField
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.common.Constants
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/** The keyboard still types in the editor that stands in for a missing EditorInfo: the same letters, marks, spaces and Enter come out as in an ordinary text field. */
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
class UnknownFieldTypingTest : VbInputHarness() {
    private fun typedIn(inputType: Int, imeOptions: Int, input: String): String {
        ShadowInputMethodService.currentImeOptions = imeOptions
        setInputType(inputType)
        setText("")
        input.forEach { if (it == '\n') key(Constants.CODE_ENTER) else key(it.code) }
        return text
    }

    @Test fun theUnknownFieldTypesWhatTheOrdinaryFieldTypes() {
        val ei = UnknownField.make()
        val input = "hello world. next, one; two: (three) 4 5! ok"
        val ordinary = typedIn(android.text.InputType.TYPE_CLASS_TEXT, 0, input)
        val unknown = typedIn(ei.inputType, ei.imeOptions, input)
        assertEquals(ordinary, unknown, "the unknown field must type like an ordinary one")
    }
}
