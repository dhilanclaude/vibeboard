// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.view.View
import dev.vibeboard.typing.ForceAutocorrect
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestionStripView
import helium314.keyboard.latin.utils.ToolbarKey
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The "Force autocorrect" key in the real suggestion strip: a tap switches it and the settings of the field follow at once. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class VbForceAutocorrectKeyTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val strip: SuggestionStripView

    init {
        latinIME.updateSuggestionStripView(latinIME.onCreateInputView())
        strip = LatinIME::class.java.getDeclaredField("mSuggestionStripView").apply { isAccessible = true }.get(latinIME) as SuggestionStripView
    }

    @Test fun `a tap on the key switches it, and the field's settings follow`() {
        val key = View(latinIME).apply { tag = ToolbarKey.FORCE_AUTOCORRECT }
        assertFalse(ForceAutocorrect.isOn())
        strip.onClick(key)
        assertTrue(ForceAutocorrect.isOn()); assertTrue(Settings.getValues().mVbForcedAutocorrect)
        strip.onClick(key)
        assertFalse(ForceAutocorrect.isOn()); assertFalse(Settings.getValues().mVbForcedAutocorrect)
    }
}
