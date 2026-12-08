// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.UnknownField
import dev.vibeboard.collect.VbCollect
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An input start without an EditorInfo is a private field: the gate closes, and an ordinary field before it leaves nothing open. */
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
class UnknownFieldTest : VbInputHarness() {
    @Test fun theUnknownEditorAsksForNoLearningAndNoSuggestions() {
        val ei = UnknownField.make()
        assertTrue(ei.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertTrue(ei.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
    }

    @Test fun anInputStartWithoutAnEditorClosesTheGateEvenAfterAnOrdinaryField() {
        setInputType(InputType.TYPE_CLASS_TEXT)
        Keep.setPrivate(false)
        latinIME.onStartInput(null, false)
        assertTrue(Keep.isPrivate(), "a start with no EditorInfo is private, not the state of the field before")
        Keep.setPrivate(false)
        VbCollect.fieldStarting(latinIME, UnknownField.make())
        assertTrue(Keep.isPrivate())
    }

    @Test fun bothStartsReplaceAMissingEditorByThePrivateOne() {
        val src = java.io.File("src/main/java/helium314/keyboard/latin/LatinIME.java").readText()
        assertEquals(2, Regex("if \\(editorInfo == null\\) editorInfo = dev\\.vibeboard\\.collect\\.UnknownField\\.make\\(\\);").findAll(src).count(), "onStartInput and onStartInputViewInternal")
    }
}
