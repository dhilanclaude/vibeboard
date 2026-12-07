// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.VbCollect
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Hunt 7B: input session lifecycle (what the start callbacks do with the editor they are given). Synthetic text only. */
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
class VbHunt7bLifecycleTest : VbInputHarness() {
    private val normal = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT

    private fun startFor(inputType: Int, imeOptions: Int, restarting: Boolean) {
        ShadowInputMethodService.currentImeOptions = imeOptions
        ShadowInputMethodService.currentInputType = inputType
        val ei = EditorInfo().apply { this.inputType = inputType; this.imeOptions = imeOptions }
        latinIME.onStartInput(ei, restarting)
        latinIME.onStartInputView(ei, restarting)
        handleMessages()
    }

    @Test fun anInputStartWithoutAnEditorInfoDoesNotCrashTheKeyboard() {
        latinIME.onStartInput(null, false) // the system may start input without an EditorInfo (the start of the view and the code below it handle it)
    }

    @Test fun aRestartThatOnlyAsksForNoPersonalizedLearningClosesTheGate() {
        startFor(normal, 0, false)
        assertFalse(Keep.isPrivate())
        startFor(normal, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, true) // same input type, the app now asks for no learning
        assertTrue(Keep.isPrivate(), "the view start opened the gate again from the settings values of the old field")
        assertFalse(VbCollect.collecting(), "the field is being collected from")
    }
}
